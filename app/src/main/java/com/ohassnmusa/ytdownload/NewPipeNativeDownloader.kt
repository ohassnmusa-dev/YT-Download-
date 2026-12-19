package com.ohassnmusa.ytdownload

import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File
import java.io.FileOutputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL

/** Direct path for progressive muxed streams; yt-dlp remains the DASH/HLS and muxing fallback. */
internal object NewPipeNativeDownloader {
    fun downloadProgressiveMuxed(
        videoUrl: String,
        targetHeight: Int,
        requestedFormatSelector: String,
        outputBase: File,
        shouldStop: () -> Boolean,
        onProgress: (Float, Long, String) -> Unit
    ): File? {
        NewPipeExtractorEngine.initialize()
        val info = StreamInfo.getInfo(ServiceList.YouTube, videoUrl)
        val stream = info.videoStreams
            .asSequence()
            .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && !it.isVideoOnly }
            .filter { parseHeight(it.resolution) == targetHeight }
            // Only use NewPipe when it resolves the exact muxed format chosen by the UI.
            .filter { requestedFormatSelector.matches(Regex("\\d+")) && it.itag.toString() == requestedFormatSelector }
            .firstOrNull()
            ?: return null

        val suffix = stream.format?.suffix?.takeIf { it.matches(Regex("[A-Za-z0-9]{2,5}")) } ?: "mp4"
        val output = File(outputBase.parentFile ?: outputBase.absoluteFile.parentFile, outputBase.name + "." + suffix)
        val partial = File(output.absolutePath + ".part")
        val resumeAt = partial.takeIf { it.isFile }?.length() ?: 0L
        val connection = (URL(stream.content).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36")
            if (resumeAt > 0L) setRequestProperty("Range", "bytes=$resumeAt-")
        }

        try {
            connection.connect()
            val status = connection.responseCode
            if (status !in 200..299) throw IllegalStateException("NewPipe HTTP $status")
            val append = resumeAt > 0L && status == HttpURLConnection.HTTP_PARTIAL
            if (resumeAt > 0L && !append) partial.delete()
            val initial = if (append) resumeAt else 0L
            val responseLength = connection.contentLengthLong.coerceAtLeast(0L)
            val total = if (append && responseLength > 0L) initial + responseLength else responseLength
            var received = initial

            connection.inputStream.buffered().use { input ->
                FileOutputStream(partial, append).buffered().use { sink ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        if (shouldStop()) throw InterruptedIOException("Download paused or cancelled")
                        val count = input.read(buffer)
                        if (count < 0) break
                        sink.write(buffer, 0, count)
                        received += count
                        if (total > 0L) {
                            val percent = (received.toDouble() * 100.0 / total).toFloat().coerceIn(0f, 99.5f)
                            onProgress(percent, 0L, "NewPipe • ${received / 1024} KB")
                        }
                    }
                    sink.flush()
                }
            }
            if (shouldStop()) throw InterruptedIOException("Download paused or cancelled")
            if (!partial.renameTo(output)) {
                partial.copyTo(output, overwrite = true)
                partial.delete()
            }
            onProgress(100f, 0L, "NewPipe • complete")
            return output
        } finally {
            connection.disconnect()
        }
    }

    private fun parseHeight(resolution: String): Int =
        Regex("(\\d{3,4})p").find(resolution)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1
}
