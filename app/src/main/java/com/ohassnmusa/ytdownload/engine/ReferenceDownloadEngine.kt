package com.ohassnmusa.ytdownload.engine

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Resolves a fresh NewPipe stream URL immediately before every transfer (YouTube stream URLs
 * expire), downloads through the resumable segmented worker, and muxes separate audio/video
 * tracks with the FFmpeg executable already unpacked by the app's FFmpeg package.
 */
internal class ReferenceDownloadEngine(private val context: Context) {
    private val http = SegmentedHttpDownloadEngine()

    suspend fun download(
        videoPageUrl: String,
        streamToken: String,
        destinationBase: File,
        cookies: SharedPreferences,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        var lastExpiredLinkError: Exception? = null
        for (attempt in 0..1) {
            try {
                val info = ReferenceYoutubeEngine.getVideoInfo(videoPageUrl, cookies)
                val token = streamToken.split('|')
                return@withContext when (token.firstOrNull()) {
                    "npa" -> {
                        val audioId = token.getOrNull(1).orEmpty()
                        val audio = info.formats.firstOrNull { it.audioOnly && it.formatId == audioId }
                            ?: error("تعذر تحديث رابط الصوت. أعد فحص الفيديو")
                        val output = outputFile(destinationBase, audio.extension)
                        http.download(
                            audio.directUrl,
                            output,
                            ReferenceYoutubeEngine.streamHeaders(cookies, audio.directUrl),
                            onProgress
                        )
                    }
                    "npv" -> {
                        val videoId = token.getOrNull(1).orEmpty()
                        val audioId = token.getOrNull(2).orEmpty()
                        val video = info.formats.firstOrNull {
                            !it.audioOnly && it.height > 0 && it.formatId == videoId
                        } ?: error("تعذر تحديث رابط الفيديو. أعد فحص الفيديو")

                        if (audioId.isBlank() || video.acodec != "none") {
                            val output = outputFile(destinationBase, video.extension)
                            http.download(
                                video.directUrl,
                                output,
                                ReferenceYoutubeEngine.streamHeaders(cookies, video.directUrl),
                                onProgress
                            )
                        } else {
                            val audio = info.formats.firstOrNull {
                                it.audioOnly && it.formatId == audioId
                            } ?: error("تعذر تحديث رابط الصوت المنفصل. أعد فحص الفيديو")

                            val videoTemp = File(destinationBase.parentFile, destinationBase.name + ".video." + safeExtension(video.extension))
                            val audioTemp = File(destinationBase.parentFile, destinationBase.name + ".audio." + safeExtension(audio.extension))
                            var videoDone = 0L
                            var videoTotal = video.sizeBytes
                            var audioDone = 0L
                            var audioTotal = audio.sizeBytes
                            val report = {
                                val total = videoTotal.coerceAtLeast(0L) + audioTotal.coerceAtLeast(0L)
                                onProgress(videoDone + audioDone, total)
                            }

                            try {
                                http.download(
                                    video.directUrl,
                                    videoTemp,
                                    ReferenceYoutubeEngine.streamHeaders(cookies, video.directUrl)
                                ) { done, total ->
                                    videoDone = done
                                    if (total > 0L) videoTotal = total
                                    report()
                                }

                                http.download(
                                    audio.directUrl,
                                    audioTemp,
                                    ReferenceYoutubeEngine.streamHeaders(cookies, audio.directUrl)
                                ) { done, total ->
                                    audioDone = done
                                    if (total > 0L) audioTotal = total
                                    report()
                                }

                                mergeTracks(videoTemp, audioTemp, destinationBase, video, audio)
                            } finally {
                                videoTemp.delete()
                                audioTemp.delete()
                            }
                        }
                    }
                    else -> throw IllegalArgumentException("تنسيق NewPipe غير معروف")
                }
            } catch (e: Exception) {
                val message = e.message.orEmpty()
                val expired = message.contains("HTTP 403", ignoreCase = true) ||
                    message.contains("HTTP 410", ignoreCase = true) ||
                    message.contains("signature expired", ignoreCase = true) ||
                    message.contains("URL expired", ignoreCase = true)
                if (attempt == 0 && expired) {
                    lastExpiredLinkError = e
                    continue
                }
                throw e
            }
        }
        throw lastExpiredLinkError ?: IOException("تعذر تحديث رابط الوسائط")
    }

    fun cancel(destinationBase: File, deletePartialData: Boolean) {
        if (!deletePartialData) return
        val parent = destinationBase.parentFile ?: return
        parent.listFiles()?.filter {
            it.name.startsWith(destinationBase.name) &&
                (it.name.endsWith(".part") || it.name.endsWith(".segments.json") ||
                    it.name.contains(".video.") || it.name.contains(".audio."))
        }?.forEach(File::delete)
    }

    private fun mergeTracks(
        videoFile: File,
        audioFile: File,
        destinationBase: File,
        video: EngineVideoFormat,
        audio: EngineVideoFormat
    ): File {
        val ffmpeg = findFfmpegExecutable()
            ?: throw IOException("ملف FFmpeg التنفيذي غير موجود داخل الحزمة المثبتة")
        ffmpeg.setExecutable(true, false)

        val mp4Compatible = (video.vcodec.orEmpty().contains("avc", true) ||
            video.vcodec.orEmpty().contains("h264", true)) &&
            (audio.acodec.orEmpty().contains("mp4a", true) ||
                audio.acodec.orEmpty().contains("aac", true))
        val preferredExtension = if (mp4Compatible) "mp4" else "mkv"
        val preferred = File(destinationBase.parentFile, destinationBase.name + "." + preferredExtension)
        val alternate = File(destinationBase.parentFile, destinationBase.name + if (preferredExtension == "mp4") ".mkv" else ".mp4")

        val firstLog = runMux(ffmpeg, videoFile, audioFile, preferred, preferredExtension)
        if (firstLog == null) {
            alternate.delete()
            return preferred
        }

        val alternateExtension = if (preferredExtension == "mp4") "mkv" else "mp4"
        val secondLog = runMux(ffmpeg, videoFile, audioFile, alternate, alternateExtension)
        if (secondLog == null) {
            preferred.delete()
            return alternate
        }
        preferred.delete()
        alternate.delete()
        throw IOException("تعذر دمج مساري الفيديو والصوت: ${secondLog.takeLast(320)}")
    }

    private fun runMux(
        ffmpeg: File,
        video: File,
        audio: File,
        output: File,
        muxer: String
    ): String? {
        output.delete()
        val command = mutableListOf(
            ffmpeg.absolutePath,
            "-hide_banner", "-loglevel", "error", "-y",
            "-i", video.absolutePath,
            "-i", audio.absolutePath,
            "-map", "0:v:0",
            "-map", "1:a:0",
            "-c", "copy"
        )
        if (muxer == "mp4") command += listOf("-movflags", "+faststart")
        command += output.absolutePath

        return try {
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val log = process.inputStream.bufferedReader().use { it.readText() }
            val exitCode = process.waitFor()
            if (exitCode == 0 && output.exists() && output.length() > 0L) null
            else log.ifBlank { "FFmpeg exit code $exitCode" }
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
    }

    private fun findFfmpegExecutable(): File? {
        val root = File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg")
        if (!root.exists()) return null
        return root.walkTopDown().maxDepth(4)
            .firstOrNull { it.isFile && it.name == "ffmpeg" && it.length() > 0L }
    }

    private fun outputFile(base: File, extension: String): File =
        File(base.parentFile, base.name + "." + safeExtension(extension))

    private fun safeExtension(value: String): String =
        value.lowercase().filter { it.isLetterOrDigit() }.take(8).ifBlank { "mp4" }
}
