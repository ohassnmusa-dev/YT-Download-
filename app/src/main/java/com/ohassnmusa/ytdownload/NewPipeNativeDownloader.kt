package com.ohassnmusa.ytdownload

import android.media.MediaExtractor
import android.media.MediaMuxer
import android.media.MediaCodec
import android.media.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.extractor.stream.AudioStream
import java.io.File
import java.io.FileOutputStream
import java.io.InterruptedIOException
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.ConcurrentHashMap
import java.nio.ByteBuffer

/**
 * NewPipe-backed downloader. Media URLs are always freshly extracted and never persisted.
 * Supports progressive muxed streams and separate MP4 video + M4A/AAC audio streams.
 */
internal object NewPipeNativeDownloader {
    private val mediaClient by lazy {
        // Keep enough HTTP slots per CDN host for the ranged workers below.
        val dispatcher = okhttp3.Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 10
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(okhttp3.ConnectionPool(10, 5, TimeUnit.MINUTES))
            .connectTimeout(18, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .cookieJar(YouTubeCookieStore.cookieJar)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val activeCalls = ConcurrentHashMap<String, MutableSet<okhttp3.Call>>()

    /** Cancels all current media requests belonging to one download task. */
    fun cancel(outputBase: File) {
        activeCalls[outputBase.absolutePath]?.toList()?.forEach { call ->
            runCatching { call.cancel() }
        }
    }

    private fun <T> executeTracked(
        cancellationKey: String,
        request: Request,
        block: (okhttp3.Response) -> T
    ): T {
        val call = mediaClient.newCall(request)
        val calls = activeCalls.computeIfAbsent(cancellationKey) {
            ConcurrentHashMap.newKeySet<okhttp3.Call>()
        }
        calls.add(call)
        return try {
            call.execute().use { response -> block(response) }
        } finally {
            calls.remove(call)
            if (calls.isEmpty()) activeCalls.remove(cancellationKey, calls)
        }
    }

    private fun formatTransferBytes(bytes: Long): String {
        if (bytes < 1024L) return bytes.toString() + " B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(java.util.Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(java.util.Locale.US, "%.1f MB", mb)
        return String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
    }

    private fun transferSpeed(bytes: Long, startedAtNanos: Long, initialBytes: Long): Long {
        val seconds = ((System.nanoTime() - startedAtNanos).coerceAtLeast(1L)) / 1_000_000_000.0
        return ((bytes - initialBytes).coerceAtLeast(0L) / seconds).toLong()
    }

    private fun transferEta(total: Long, received: Long, speed: Long): Long {
        if (total <= 0L || speed <= 0L || received >= total) return 0L
        return ((total - received).toDouble() / speed.toDouble()).toLong().coerceAtLeast(1L)
    }

    private fun transferLine(received: Long, total: Long, speed: Long, threads: Int): String {
        val totalLabel = if (total > 0L) formatTransferBytes(total) else "unknown total"
        val speedLabel = if (speed > 0L) formatTransferBytes(speed) + "/s" else "calculating speed"
        return formatTransferBytes(received) + " / " + totalLabel + " • " + speedLabel +
            if (threads > 1) " • " + threads + " threads" else ""
    }

    fun download(
        videoUrl: String,
        formatSelector: String,
        targetHeight: Int,
        outputBase: File,
        shouldStop: () -> Boolean,
        onProgress: (Float, Long, String) -> Unit
    ): File {
        NewPipeExtractorEngine.initialize()
        if (formatSelector.startsWith("web:")) {
            return downloadWebEmbed(videoUrl, formatSelector, outputBase, shouldStop, onProgress)
        }
        val info = NewPipeExtractorEngine.takeCachedStreamInfo(videoUrl)
            ?: StreamInfo.getInfo(ServiceList.YouTube, videoUrl)
        val folder = outputBase.parentFile ?: outputBase.absoluteFile.parentFile
        requireNotNull(folder)
        if (!folder.exists() && !folder.mkdirs()) error("Cannot create download folder")

        // Translate legacy task selectors from previous app versions to current NewPipe stream IDs.
        val bestAudioId = info.audioStreams
            .filter { it.format?.suffix?.lowercase() in setOf("m4a", "mp4") }
            .minByOrNull { it.averageBitrate.takeIf { rate -> rate > 0 } ?: Int.MAX_VALUE }
            ?.let { it.itag.toString() }
        val selector = when {
            formatSelector.startsWith("m:") || formatSelector.startsWith("v:") || formatSelector.startsWith("a:") -> formatSelector
            Regex("^\\d+\\+\\d+$").matches(formatSelector) -> {
                val ids = formatSelector.split("+")
                "v:${ids[0]}+a:${ids[1]}"
            }
            Regex("^\\d+\\+bestaudio$").matches(formatSelector) && bestAudioId != null ->
                "v:${formatSelector.substringBefore("+")}+a:${bestAudioId}"
            Regex("^\\d+$").matches(formatSelector) -> {
                val stream = (info.videoStreams + info.videoOnlyStreams).firstOrNull { it.itag.toString() == formatSelector }
                when {
                    stream == null -> formatSelector
                    !stream.isVideoOnly -> "m:${formatSelector}"
                    bestAudioId != null -> "v:${formatSelector}+a:${bestAudioId}"
                    else -> formatSelector
                }
            }
            targetHeight > 0 -> {
                val stream = (info.videoStreams + info.videoOnlyStreams)
                    .filter { it.height == targetHeight && it.format?.suffix?.lowercase() in setOf("mp4", "m4v", "webm") }
                    .minByOrNull { it.bitrate.takeIf { rate -> rate > 0 } ?: Int.MAX_VALUE }
                when {
                    stream == null -> formatSelector
                    !stream.isVideoOnly -> "m:${stream.itag}"
                    bestAudioId != null -> "v:${stream.itag}+a:${bestAudioId}"
                    else -> formatSelector
                }
            }
            else -> formatSelector
        }

        val muxedId = selector.takeIf { it.startsWith("m:") }?.removePrefix("m:")
        if (muxedId != null) {
            val stream = info.videoStreams.firstOrNull {
                !it.isVideoOnly && (it.itag.toString() == muxedId || it.id == muxedId)
            } ?: throw IllegalStateException("Selected progressive format is no longer available")
            val suffix = stream.format?.suffix?.takeIf { it.matches(Regex("[A-Za-z0-9]{2,5}")) } ?: "mp4"
            val output = File(folder, outputBase.name + "." + suffix)
            downloadUrl(stream.content, output, shouldStop, outputBase.absolutePath) { pct, eta, line -> onProgress(pct, eta, line) }
            onProgress(100f, 0L, "NewPipe • complete")
            return output
        }

        val audioOnlyId = selector.takeIf { it.startsWith("a:") }?.removePrefix("a:")
        if (audioOnlyId != null) {
            val stream = info.audioStreams.firstOrNull {
                it.itag.toString() == audioOnlyId || it.id == audioOnlyId
            } ?: throw IllegalStateException("Selected audio stream is no longer available")
            val suffix = stream.format?.suffix?.takeIf { it.matches(Regex("[A-Za-z0-9]{2,5}")) } ?: "m4a"
            val output = File(folder, outputBase.name + "." + suffix)
            downloadUrl(stream.content, output, shouldStop, outputBase.absolutePath) { pct, eta, line -> onProgress(pct, eta, line) }
            onProgress(100f, 0L, "NewPipe • complete")
            return output
        }

        val parts = selector.split("+")
        require(parts.size == 2 && parts[0].startsWith("v:") && parts[1].startsWith("a:")) {
            "Unsupported NewPipe format selection"
        }
        val videoId = parts[0].removePrefix("v:")
        val audioId = parts[1].removePrefix("a:")
        val video = (info.videoStreams + info.videoOnlyStreams).firstOrNull {
            it.isVideoOnly && (it.itag.toString() == videoId || it.id == videoId)
        } ?: throw IllegalStateException("Selected video stream is no longer available")
        val audio = info.audioStreams.firstOrNull {
            it.itag.toString() == audioId || it.id == audioId
        } ?: throw IllegalStateException("Selected audio stream is no longer available")

        val videoSuffix = video.format?.suffix.orEmpty().lowercase()
        val audioSuffix = audio.format?.suffix.orEmpty().lowercase()
        val mp4Pair = videoSuffix in setOf("mp4", "m4v") && audioSuffix in setOf("m4a", "mp4")
        val webmVideoCodec = video.codec.orEmpty().lowercase()
        val webmAudioCodec = audio.codec.orEmpty().lowercase()
        val webmPair = videoSuffix == "webm" && audioSuffix == "webm" &&
            (webmVideoCodec.contains("vp8") || webmVideoCodec.contains("vp9")) &&
            (webmAudioCodec.contains("vorbis") ||
                (android.os.Build.VERSION.SDK_INT >= 29 && webmAudioCodec.contains("opus")))
        require(mp4Pair || webmPair) {
            "This video/audio codec and container combination cannot be muxed on this Android version"
        }
        val outputSuffix = if (webmPair) "webm" else "mp4"
        val videoFile = File(folder, outputBase.name + ".video." + videoSuffix)
        val audioFile = File(folder, outputBase.name + ".audio." + audioSuffix)
        val output = File(folder, outputBase.name + "." + outputSuffix)
        downloadUrl(video.content, videoFile, shouldStop, outputBase.absolutePath) { pct, eta, line ->
            onProgress(pct * 0.48f, eta, "Video • $line")
        }
        downloadUrl(audio.content, audioFile, shouldStop, outputBase.absolutePath) { pct, eta, line ->
            onProgress(48f + pct * 0.48f, eta, "Audio • $line")
        }
        if (shouldStop()) throw InterruptedIOException("Download paused or cancelled")
        muxMp4(
            videoFile,
            audioFile,
            output,
            shouldStop,
            if (webmPair) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
            else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
        )
        videoFile.delete()
        audioFile.delete()
        onProgress(100f, 0L, "NewPipe • complete")
        return output
    }

    private fun downloadWebEmbed(
        videoUrl: String,
        selector: String,
        outputBase: File,
        shouldStop: () -> Boolean,
        onProgress: (Float, Long, String) -> Unit
    ): File {
        if (shouldStop()) throw InterruptedIOException("Download paused or cancelled")
        val folder = outputBase.parentFile ?: outputBase.absoluteFile.parentFile
        requireNotNull(folder)
        if (!folder.exists() && !folder.mkdirs()) error("Cannot create download folder")

        val media = YoutubeWebEmbedExtractor.resolveStreams(videoUrl, selector)
        require(media.isNotEmpty()) { "Embedded player returned no selected media" }

        if (media.size == 1) {
            val selected = media.single()
            val extension = selected.suffix.takeIf { it.matches(Regex("[A-Za-z0-9]{2,5}")) }
                ?: if (selected.isAudio) "m4a" else "mp4"
            val output = File(folder, outputBase.name + "." + extension)
            downloadUrl(selected.url, output, shouldStop, outputBase.absolutePath) { pct, eta, line ->
                onProgress(pct, eta, "Embedded • $line")
            }
            onProgress(100f, 0L, "Embedded player • complete")
            return output
        }

        require(media.size == 2) { "Unsupported embedded stream combination" }
        val video = media.firstOrNull { !it.isAudio }
            ?: throw IllegalStateException("Embedded video stream is missing")
        val audio = media.firstOrNull { it.isAudio }
            ?: throw IllegalStateException("Embedded audio stream is missing")
        val videoSuffix = video.suffix.lowercase()
        val audioSuffix = audio.suffix.lowercase()
        require(videoSuffix in setOf("mp4", "m4v") && audioSuffix in setOf("m4a", "mp4")) {
            "Embedded video/audio container cannot be safely muxed on this device"
        }

        val videoFile = File(folder, outputBase.name + ".video.mp4")
        val audioFile = File(folder, outputBase.name + ".audio.m4a")
        val output = File(folder, outputBase.name + ".mp4")
        try {
            downloadUrl(video.url, videoFile, shouldStop, outputBase.absolutePath) { pct, eta, line ->
                onProgress(pct * 0.48f, eta, "Video • Embedded • $line")
            }
            downloadUrl(audio.url, audioFile, shouldStop, outputBase.absolutePath) { pct, eta, line ->
                onProgress(48f + pct * 0.48f, eta, "Audio • Embedded • $line")
            }
            if (shouldStop()) throw InterruptedIOException("Download paused or cancelled")
            muxMp4(videoFile, audioFile, output, shouldStop)
        } finally {
            videoFile.delete()
            audioFile.delete()
        }
        onProgress(100f, 0L, "Embedded player • complete")
        return output
    }

    private fun downloadUrl(
        mediaUrl: String,
        output: File,
        shouldStop: () -> Boolean,
        cancellationKey: String,
        onProgress: (Float, Long, String) -> Unit
    ) {
        if (shouldStop()) throw InterruptedIOException("Download paused or cancelled")
        require(mediaUrl.startsWith("http")) { "NewPipe returned a non-HTTP stream" }
        val partial = if (output.name.endsWith(".part")) output else File(output.absolutePath + ".part")
        if (output.isFile && output.length() > 0L) return

        // Probe byte-range support before starting parallel transfers. YouTube may return
        // a normal 200 response for some signed URLs; those always use the safe serial path.
        val probe = Request.Builder()
            .url(mediaUrl)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0")
            .header("Range", "bytes=0-0")
            .header("Accept-Encoding", "identity")
            .build()
        var totalBytes = -1L
        var supportsRanges = false
        executeTracked(cancellationKey, probe) { response ->
            if (response.code == 206) {
                val range = response.header("Content-Range").orEmpty()
                totalBytes = range.substringAfterLast('/', "").toLongOrNull() ?: -1L
                supportsRanges = totalBytes > 0L
            } else if (response.isSuccessful) {
                totalBytes = response.header("Content-Length")?.toLongOrNull()
                    ?: response.body?.contentLength()
                    ?: -1L
            } else {
                throw IllegalStateException("NewPipe HTTP ${response.code}")
            }
        }

        // Use adaptive multi-connection transfer for medium and large files.
        // Eight ranges can overcome per-connection CDN throttling while keeping
        // a conservative fallback for servers that reject or mishandle Range.
        if (supportsRanges && totalBytes >= 8L * 1024L * 1024L) {
            val workerCount = 8
            val chunkSize = (totalBytes + workerCount - 1) / workerCount
            val chunks = (0 until workerCount).mapNotNull { index ->
                val from = index * chunkSize
                if (from >= totalBytes) null else Triple(index, from, minOf(totalBytes - 1L, from + chunkSize - 1L))
            }
            val chunkFiles = chunks.map { (index, _, _) -> File(output.parentFile, output.name + ".range" + index) }

            // A serial partial belongs to the older one-connection strategy. Keep it intact
            // and resume it serially unless there is already saved range progress to resume.
            val hasRangeProgress = chunkFiles.any { it.isFile && it.length() > 0L }
            if (!partial.isFile || hasRangeProgress) {
                var initialBytes = 0L
                chunkFiles.forEachIndexed { position, chunkFile ->
                    val (_, from, to) = chunks[position]
                    val expected = to - from + 1L
                    if (chunkFile.length() > expected) chunkFile.delete()
                    initialBytes += chunkFile.length().coerceAtMost(expected)
                }

                val received = AtomicLong(initialBytes)
                val progressLock = Any()
                var lastProgress = 0f
                val transferStartedAt = System.nanoTime()
                val executor = Executors.newFixedThreadPool(chunks.size)
                val completion = ExecutorCompletionService<Unit>(executor)
                try {
                    val tasks = chunks.mapIndexed { position, (_, from, to) ->
                        Callable {
                            if (shouldStop()) throw InterruptedIOException("Download paused or cancelled")
                            val chunkFile = chunkFiles[position]
                            val expected = to - from + 1L
                            val existing = chunkFile.length().coerceAtMost(expected)

                            if (existing < expected) {
                                val requestFrom = from + existing
                                val request = Request.Builder()
                                    .url(mediaUrl)
                                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0")
                                    .header("Range", "bytes=$requestFrom-$to")
                                    .header("Accept-Encoding", "identity")
                                    .build()

                                executeTracked(cancellationKey, request) { response ->
                                    if (response.code != 206) throw IllegalStateException("Range request rejected: HTTP ${response.code}")
                                    val contentRange = response.header("Content-Range").orEmpty()
                                    val rangePart = contentRange.removePrefix("bytes ").substringBefore("/")
                                    val rangeTotal = contentRange.substringAfterLast("/", "").toLongOrNull()
                                    if (rangePart != "$requestFrom-$to" || rangeTotal != totalBytes) {
                                        throw IllegalStateException("Invalid Content-Range for chunk")
                                    }

                                    val body = response.body ?: throw IllegalStateException("Empty range response")
                                    body.byteStream().buffered().use { input ->
                                        FileOutputStream(chunkFile, existing > 0L).buffered().use { sink ->
                                            val buffer = ByteArray(256 * 1024)
                                            var chunkReceived = existing
                                            while (true) {
                                                if (shouldStop()) throw InterruptedIOException("Download paused or cancelled")
                                                val count = input.read(buffer)
                                                if (count < 0) break
                                                chunkReceived += count.toLong()
                                                if (chunkReceived > expected) throw IllegalStateException("Range response exceeded expected size")
                                                sink.write(buffer, 0, count)
                                                val now = received.addAndGet(count.toLong())
                                                synchronized(progressLock) {
                                                    val pct = (now.toDouble() * 100.0 / totalBytes).toFloat().coerceIn(0f, 99.5f)
                                                    if (pct > lastProgress) {
                                                        lastProgress = pct
                                                        val speed = transferSpeed(now, transferStartedAt, initialBytes)
                                                        val eta = transferEta(totalBytes, now, speed)
                                                        onProgress(pct, eta, transferLine(now, totalBytes, speed, workerCount))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (chunkFile.length() != expected) throw IllegalStateException("Incomplete range chunk")
                        }
                    }

                    tasks.forEach { completion.submit(it) }
                    repeat(tasks.size) { completion.take().get() }
                    if (shouldStop()) throw InterruptedIOException("Download paused or cancelled")

                    val merged = File(output.absolutePath + ".merge")
                    merged.delete()
                    FileOutputStream(merged).buffered().use { sink ->
                        chunkFiles.forEach { chunk ->
                            chunk.inputStream().buffered().use { input ->
                                input.copyTo(sink, 256 * 1024)
                            }
                        }
                    }
                    if (merged.length() != totalBytes) throw IllegalStateException("Merged download size mismatch")
                    if (output.exists()) output.delete()
                    if (!merged.renameTo(output)) merged.copyTo(output, overwrite = true).also { merged.delete() }
                    chunkFiles.forEach { it.delete() }
                    partial.delete()
                    onProgress(99.5f, 0L, "${totalBytes / 1024} KB • verifying")
                    return
                } catch (e: InterruptedIOException) {
                    throw e
                } catch (e: Exception) {
                    if (shouldStop()) {
                        throw InterruptedIOException("Download paused or cancelled").apply { initCause(e) }
                    }
                    // A CDN may reject one of the ranges. Stop the remaining requests,
                    // discard inconsistent chunks, then use the reliable serial path.
                    cancel(File(cancellationKey))
                    chunkFiles.forEach { it.delete() }
                    File(output.absolutePath + ".merge").delete()
                } finally {
                    executor.shutdownNow()
                }
            }
        }

        val resumeAt = partial.takeIf { it.isFile }?.length() ?: 0L
        val requestBuilder = Request.Builder()
            .url(mediaUrl)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0")
            .header("Accept-Encoding", "identity")
        if (resumeAt > 0L) requestBuilder.header("Range", "bytes=$resumeAt-")
        executeTracked(cancellationKey, requestBuilder.build()) { response ->
            val status = response.code
            if (status !in 200..299) throw IllegalStateException("NewPipe HTTP $status")
            val append = resumeAt > 0L && status == 206
            if (resumeAt > 0L && !append) partial.delete()
            val initial = if (append) resumeAt else 0L
            val length = response.body?.contentLength()?.coerceAtLeast(0L) ?: 0L
            val responseRangeTotal = response.header("Content-Range")
                ?.substringAfterLast('/', "")
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
            val total = responseRangeTotal ?: totalBytes.takeIf { it > 0L }
                ?: if (length > 0L) initial + length else 0L
            var received = initial
            val transferStartedAt = System.nanoTime()
            val input = response.body?.byteStream()
                ?: throw IllegalStateException("Empty media response")
            input.buffered().use { source ->
                FileOutputStream(partial, append).buffered().use { sink ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        if (shouldStop()) throw InterruptedIOException("Download paused or cancelled")
                        val count = source.read(buffer)
                        if (count < 0) break
                        sink.write(buffer, 0, count)
                        received += count
                        if (total > 0L) {
                            val pct = (received.toDouble() * 100.0 / total).toFloat().coerceIn(0f, 99.5f)
                            val speed = transferSpeed(received, transferStartedAt, initial)
                            val eta = transferEta(total, received, speed)
                            onProgress(pct, eta, transferLine(received, total, speed, 1))
                        } else {
                            val speed = transferSpeed(received, transferStartedAt, initial)
                            onProgress(0f, 0L, transferLine(received, 0L, speed, 1))
                        }
                    }
                    sink.flush()
                }
            }
            if (shouldStop()) throw InterruptedIOException("Download paused or cancelled")
            if (output != partial) {
                if (output.exists()) output.delete()
                if (!partial.renameTo(output)) partial.copyTo(output, overwrite = true).also { partial.delete() }
            }
        }
    }

    private fun muxMp4(
        videoFile: File,
        audioFile: File,
        output: File,
        shouldStop: () -> Boolean,
        outputFormat: Int = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
    ) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)
            val target = File(output.absolutePath + ".muxing")
            if (target.exists()) target.delete()
            muxer = MediaMuxer(target.absolutePath, outputFormat)
            val videoTrack = findTrack(videoExtractor, "video/")
                ?: throw IllegalStateException("Downloaded video has no supported video track")
            val audioTrack = findTrack(audioExtractor, "audio/")
                ?: throw IllegalStateException("Downloaded audio has no supported audio track")
            val outVideoTrack = muxer.addTrack(videoExtractor.getTrackFormat(videoTrack))
            val outAudioTrack = muxer.addTrack(audioExtractor.getTrackFormat(audioTrack))
            muxer.start()
            copyTrack(videoExtractor, muxer, videoTrack, outVideoTrack, shouldStop)
            copyTrack(audioExtractor, muxer, audioTrack, outAudioTrack, shouldStop)
            muxer.stop()
            muxer.release()
            muxer = null
            if (output.exists()) output.delete()
            if (!target.renameTo(output)) target.copyTo(output, overwrite = true).also { target.delete() }
        } finally {
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            videoExtractor.release()
            audioExtractor.release()
        }
    }

    private fun findTrack(extractor: MediaExtractor, prefix: String): Int? {
        for (index in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(prefix)) return index
        }
        return null
    }

    private fun copyTrack(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        sourceTrack: Int,
        targetTrack: Int,
        shouldStop: () -> Boolean
    ) {
        extractor.selectTrack(sourceTrack)
        val format = extractor.getTrackFormat(sourceTrack)
        val maxSize = runCatching { format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(1024 * 1024).coerceAtLeast(256 * 1024)
        val buffer = ByteBuffer.allocate(maxSize)
        val info = MediaCodec.BufferInfo()
        while (true) {
            if (shouldStop()) throw InterruptedIOException("Download paused or cancelled")
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            info.set(0, size, extractor.sampleTime, extractor.sampleFlags)
            muxer.writeSampleData(targetTrack, buffer, info)
            extractor.advance()
        }
        extractor.unselectTrack(sourceTrack)
    }
}
