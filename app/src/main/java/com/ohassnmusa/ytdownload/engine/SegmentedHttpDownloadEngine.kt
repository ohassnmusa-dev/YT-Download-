package com.ohassnmusa.ytdownload.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject

/**
 * Resumable HTTP downloader patterned after the reference application's resource/segment worker:
 * probe byte-range support, split when reliable, persist finished ranges, and fall back to a
 * sequential transfer if the server does not honor Range.
 *
 * Each completed range is durable. An interrupted range is retried from its beginning on resume.
 */
internal class SegmentedHttpDownloadEngine {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    suspend fun download(
        url: String,
        destination: File,
        headers: Map<String, String> = emptyMap(),
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): File = withContext(Dispatchers.IO) {
        require(url.startsWith("https://") || url.startsWith("http://")) { "رابط التنزيل غير صالح" }
        destination.parentFile?.let { if (!it.exists() && !it.mkdirs()) error("تعذر إنشاء مجلد التنزيل") }

        val partFile = File(destination.parentFile, destination.name + ".part")
        val stateFile = File(destination.parentFile, destination.name + ".segments.json")
        val probe = probe(url, headers)
        val urlKey = stableUrlKey(url)

        if (!canResume(partFile, stateFile, urlKey, probe)) {
            partFile.delete()
            stateFile.delete()
        }

        if (probe.supportsRanges && probe.totalBytes > 0L) {
            try {
                downloadSegmented(url, partFile, stateFile, urlKey, probe, headers, onProgress)
            } catch (e: RangeNotSupportedException) {
                partFile.delete()
                stateFile.delete()
                downloadSequential(url, partFile, stateFile, urlKey, probe, headers, onProgress)
            }
        } else {
            downloadSequential(url, partFile, stateFile, urlKey, probe, headers, onProgress)
        }

        if (!partFile.exists() || partFile.length() <= 0L) error("لم يتم استلام بيانات التنزيل")
        if (probe.totalBytes > 0L && partFile.length() != probe.totalBytes) {
            error("حجم الملف بعد التنزيل لا يطابق الحجم المتوقع")
        }
        if (destination.exists() && !destination.delete()) error("تعذر استبدال الملف السابق")
        if (!partFile.renameTo(destination)) {
            partFile.copyTo(destination, overwrite = true)
            partFile.delete()
        }
        stateFile.delete()
        destination
    }

    fun cancel(destination: File, deletePartialData: Boolean) {
        if (!deletePartialData) return
        File(destination.parentFile, destination.name + ".part").delete()
        File(destination.parentFile, destination.name + ".segments.json").delete()
    }

    private data class Probe(
        val totalBytes: Long,
        val supportsRanges: Boolean,
        val etag: String?,
        val lastModified: String?
    )

    private class RangeNotSupportedException(message: String) : IOException(message)

    private fun probe(url: String, headers: Map<String, String>): Probe {
        var total = -1L
        var etag: String? = null
        var modified: String? = null

        val headRequest = request(url, headers).head().build()
        runCatching {
            client.newCall(headRequest).execute().use { response ->
                if (response.isSuccessful) {
                    total = response.header("Content-Length")?.toLongOrNull() ?: total
                    etag = response.header("ETag")
                    modified = response.header("Last-Modified")
                }
            }
        }

        val rangeRequest = request(url, headers)
            .header("Range", "bytes=0-0")
            .build()
        client.newCall(rangeRequest).execute().use { response ->
            val contentRange = response.header("Content-Range")
            val parsedTotal = contentRange?.substringAfterLast('/')?.toLongOrNull()
            if (parsedTotal != null && parsedTotal > 0L) total = parsedTotal
            if (etag == null) etag = response.header("ETag")
            if (modified == null) modified = response.header("Last-Modified")
            return Probe(
                totalBytes = total.coerceAtLeast(-1L),
                supportsRanges = response.code == 206 && contentRange?.startsWith("bytes ", ignoreCase = true) == true,
                etag = etag,
                lastModified = modified
            )
        }
    }

    private fun canResume(part: File, state: File, urlKey: String, probe: Probe): Boolean {
        if (!part.exists() || !state.exists()) return false
        return runCatching {
            val json = JSONObject(state.readText())
            val sameUrl = json.optString("urlKey") == urlKey
            val oldLength = json.optLong("totalBytes", -1L)
            val sameLength = oldLength <= 0L || probe.totalBytes <= 0L || oldLength == probe.totalBytes
            val oldEtag = json.optString("etag").takeIf { it.isNotBlank() }
            val sameEntity = oldEtag == null || probe.etag == null || oldEtag == probe.etag
            sameUrl && sameLength && sameEntity
        }.getOrDefault(false)
    }

    private suspend fun downloadSegmented(
        url: String,
        part: File,
        state: File,
        urlKey: String,
        probe: Probe,
        headers: Map<String, String>,
        onProgress: (Long, Long) -> Unit
    ) = coroutineScope {
        val total = probe.totalBytes
        val count = minOf(MAX_SEGMENTS, ((total + MIN_SEGMENT_SIZE - 1L) / MIN_SEGMENT_SIZE).toInt().coerceAtLeast(1))
        val ranges = (0 until count).map { index ->
            val start = total * index / count
            val endExclusive = total * (index + 1) / count
            start until endExclusive
        }

        val completed = loadCompletedSegments(state, urlKey, probe, count)
        RandomAccessFile(part, "rw").use { it.setLength(total) }
        val completedBytes = ranges.indices.filter { completed[it] }.sumOf { ranges[it].last - ranges[it].first + 1L }
        val currentBytes = AtomicLong(completedBytes)
        onProgress(currentBytes.get(), total)
        persistState(state, urlKey, probe, completed)

        try {
            ranges.mapIndexed { index, range ->
                async(Dispatchers.IO) {
                    if (completed[index]) return@async
                    val start = range.first
                    val end = range.last
                    var lastError: Exception? = null
                    for (attempt in 1..MAX_ATTEMPTS) {
                        currentCoroutineContext().ensureActive()
                        try {
                            val segmentRequest = request(url, headers)
                                .header("Range", "bytes=$start-$end")
                                .apply {
                                    probe.etag?.let { header("If-Range", it) }
                                }
                                .build()

                            client.newCall(segmentRequest).execute().use { response ->
                                if (response.code == 403 || response.code == 410) {
                                    throw IOException("فشل طلب التنزيل: HTTP ${response.code}")
                                }
                                if (response.code != 206) {
                                    throw RangeNotSupportedException("الخادم لا يحترم طلبات Range")
                                }
                                val contentRange = response.header("Content-Range").orEmpty()
                                if (!contentRange.startsWith("bytes $start-$end/")) {
                                    throw RangeNotSupportedException("استجابة Range غير متطابقة")
                                }
                                val body = response.body ?: throw IOException("استجابة تنزيل فارغة")
                                RandomAccessFile(part, "rw").use { output ->
                                    output.seek(start)
                                    body.byteStream().use { input ->
                                        val buffer = ByteArray(BUFFER_SIZE)
                                        var written = 0L
                                        while (true) {
                                            currentCoroutineContext().ensureActive()
                                            val read = input.read(buffer)
                                            if (read < 0) break
                                            if (read == 0) continue
                                            if (written + read > (end - start + 1L)) {
                                                throw IOException("وصلت بيانات أكثر من حجم الجزء المطلوب")
                                            }
                                            output.write(buffer, 0, read)
                                            written += read
                                            currentBytes.addAndGet(read.toLong())
                                            onProgress(currentBytes.get(), total)
                                        }
                                        if (written != end - start + 1L) {
                                            throw IOException("اكتمل الجزء بحجم غير متوقع")
                                        }
                                    }
                                }
                            }

                            synchronized(completed) {
                                completed[index] = true
                                persistState(state, urlKey, probe, completed)
                            }
                            lastError = null
                            break
                        } catch (e: RangeNotSupportedException) {
                            throw e
                        } catch (e: Exception) {
                            lastError = e
                            if (attempt < MAX_ATTEMPTS) delay(250L * attempt)
                        }
                    }
                    lastError?.let { throw it }
                }
            }.awaitAll()
        } catch (e: RangeNotSupportedException) {
            throw e
        }
    }

    private suspend fun downloadSequential(
        url: String,
        part: File,
        state: File,
        urlKey: String,
        probe: Probe,
        headers: Map<String, String>,
        onProgress: (Long, Long) -> Unit
    ) {
        val knownTotal = probe.totalBytes
        var existing = if (part.exists()) part.length() else 0L
        if (knownTotal > 0L && existing >= knownTotal) {
            onProgress(knownTotal, knownTotal)
            return
        }

        val builder = request(url, headers)
        if (existing > 0L && knownTotal > 0L) {
            builder.header("Range", "bytes=$existing-")
            probe.etag?.let { builder.header("If-Range", it) }
        }

        client.newCall(builder.build()).execute().use { response ->
            val append = existing > 0L && response.code == 206
            if (!response.isSuccessful) throw IOException("فشل طلب التنزيل: HTTP ${response.code}")
            if (existing > 0L && !append && response.code != 200) {
                throw IOException("تعذر استئناف الملف من نقطة التوقف")
            }
            if (!append) {
                existing = 0L
                part.delete()
            }
            persistState(state, urlKey, probe, BooleanArray(0))
            val body = response.body ?: throw IOException("استجابة تنزيل فارغة")
            val total = response.header("Content-Length")?.toLongOrNull()?.let { it + existing }
                ?: knownTotal
            var downloaded = existing
            RandomAccessFile(part, "rw").use { output ->
                output.seek(existing)
                body.byteStream().use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        downloaded += read.toLong()
                        onProgress(downloaded, total)
                    }
                }
            }
            if (total > 0L && downloaded != total) {
                throw IOException("اكتمل التنزيل بحجم غير متوقع")
            }
        }
    }

    private fun loadCompletedSegments(
        state: File,
        urlKey: String,
        probe: Probe,
        count: Int
    ): BooleanArray {
        val result = BooleanArray(count)
        if (!state.exists()) return result
        runCatching {
            val json = JSONObject(state.readText())
            if (json.optString("urlKey") != urlKey) return result
            if (json.optLong("totalBytes", -1L) != probe.totalBytes) return result
            val saved = json.optJSONArray("completed") ?: return result
            for (i in 0 until minOf(count, saved.length())) result[i] = saved.optBoolean(i)
        }
        return result
    }

    private fun persistState(state: File, urlKey: String, probe: Probe, completed: BooleanArray) {
        val json = JSONObject()
            .put("urlKey", urlKey)
            .put("totalBytes", probe.totalBytes)
            .put("etag", probe.etag.orEmpty())
            .put("lastModified", probe.lastModified.orEmpty())
            .put("completed", JSONArray().also { array -> completed.forEach(array::put) })
        val temporary = File(state.parentFile, state.name + ".tmp")
        temporary.writeText(json.toString())
        if (state.exists()) state.delete()
        temporary.renameTo(state)
    }

    private fun request(url: String, headers: Map<String, String>): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("Accept-Encoding", "identity")
            .header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 Chrome/124.0.0.0 Mobile Safari/537.36"
            )
            .header("Referer", "https://www.youtube.com/")
        headers.forEach { (name, value) -> builder.header(name, value) }
        return builder
    }

    private fun stableUrlKey(url: String): String = runCatching {
        val uri = java.net.URI(url)
        "${uri.scheme}://${uri.host}${uri.path}"
    }.getOrDefault(url.substringBefore('?'))

    companion object {
        private const val MAX_SEGMENTS = 4
        private const val MIN_SEGMENT_SIZE = 2L * 1024L * 1024L
        private const val MAX_ATTEMPTS = 3
        private const val BUFFER_SIZE = 64 * 1024
    }
}
