package com.ohassnmusa.ytdownload

import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Search-result model returned by NewPipe's YoutubeSearchExtractor.
 */
internal data class NewPipeSearchItem(
    val title: String,
    val url: String,
    val thumbnailUrl: String?,
    val uploader: String,
    val durationSeconds: Int
)

/**
 * Metadata-only cache entry. It deliberately does not hold stream URLs or format choices:
 * yt-dlp continues to resolve the actual download formats and URLs.
 */
internal data class VideoResCacheInfo(
    val url: String,
    val title: String,
    val uploader: String,
    val thumbnailUrl: String?,
    val durationSeconds: Int,
    val fetchedAtMillis: Long
)

/**
 * A small HTTP adapter required by NewPipe Extractor. Requests are executed with redirects
 * enabled, UTF-8 response handling, and the headers supplied by the extractor.
 */
private class NewPipeHttpDownloader : Downloader() {
    override fun execute(request: Request): Response {
        val connection = (URL(request.url()).openConnection() as HttpURLConnection).apply {
            requestMethod = request.httpMethod()
            connectTimeout = 12_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36"
            )
            setRequestProperty("Accept", "*/*")
        }

        try {
            request.headers().forEach { (name, values) ->
                if (values.isNotEmpty()) {
                    connection.setRequestProperty(name, values.joinToString(", "))
                }
            }

            val body = request.dataToSend()
            if (body != null && body.isNotEmpty()) {
                connection.doOutput = true
                connection.outputStream.use { it.write(body) }
            }

            val statusCode = connection.responseCode
            val stream = if (statusCode >= 400) connection.errorStream else connection.inputStream
            val responseBody = if (request.httpMethod().equals("HEAD", ignoreCase = true)) {
                ""
            } else {
                stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            }

            val responseHeaders = linkedMapOf<String, List<String>>()
            connection.headerFields.forEach { (name, values) ->
                if (name != null) responseHeaders[name] = values.orEmpty()
            }

            return Response(
                statusCode,
                connection.responseMessage.orEmpty(),
                responseHeaders,
                responseBody,
                connection.url.toString()
            )
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * NewPipe Extractor bridge for YouTube search and stream metadata.
 *
 * YoutubeSearchExtractor, YoutubeStreamExtractor, the InnerTube search/player endpoints,
 * YoutubeJavaScriptExtractor, YoutubeJavaScriptPlayerManager and Rhino are provided/used
 * internally by NewPipe Extractor. The JavaScript extractor is package-private upstream,
 * so this app intentionally uses the supported public NewPipe API instead of reflection.
 */
internal object NewPipeExtractorEngine {
    @Volatile
    private var initialized = false

    @Synchronized
    fun initialize() {
        if (initialized) return
        NewPipe.init(NewPipeHttpDownloader())
        initialized = true
    }

    fun search(query: String, limit: Int = 20): List<NewPipeSearchItem> {
        initialize()
        require(query.isNotBlank()) { "Search query is empty" }

        val service = ServiceList.YouTube
        val queryHandler = service.searchQHFactory.fromQuery(query)
        val info = SearchInfo.getInfo(service, queryHandler)

        return info.relatedItems
            .asSequence()
            .filterIsInstance<StreamInfoItem>()
            .mapNotNull { item ->
                val videoUrl = item.url?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
                NewPipeSearchItem(
                    title = item.name.orEmpty().ifBlank { "YouTube video" },
                    url = videoUrl,
                    thumbnailUrl = item.thumbnails.firstOrNull()?.url,
                    uploader = item.uploaderName.orEmpty(),
                    durationSeconds = item.duration.coerceAtLeast(0L)
                        .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                )
            }
            .distinctBy { it.url }
            .take(limit.coerceIn(1, 50))
            .toList()
    }

    internal fun extractVideoMetadata(videoUrl: String): VideoResCacheInfo {
        initialize()
        val info = StreamInfo.getInfo(ServiceList.YouTube, videoUrl)
        return VideoResCacheInfo(
            url = videoUrl,
            title = info.name.orEmpty().ifBlank { "YouTube video" },
            uploader = info.uploaderName.orEmpty(),
            thumbnailUrl = info.thumbnails.firstOrNull()?.url,
            durationSeconds = info.duration.coerceAtLeast(0L)
                .coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            fetchedAtMillis = System.currentTimeMillis()
        )
    }
}

/**
 * Process-local metadata cache. A refreshed record contains descriptive metadata only,
 * never expiring media URLs or a replacement for the app's existing yt-dlp format choices.
 */
internal object VideoResInfoCache {
    private const val CACHE_TTL_MILLIS = 5 * 60 * 1000L
    private val records = ConcurrentHashMap<String, VideoResCacheInfo>()

    fun get(url: String): VideoResCacheInfo? = records[url]

    fun getFresh(url: String): VideoResCacheInfo? {
        val record = records[url] ?: return null
        return record.takeIf {
            System.currentTimeMillis() - it.fetchedAtMillis in 0..CACHE_TTL_MILLIS
        }
    }

    fun put(info: VideoResCacheInfo) {
        records[info.url] = info
    }

    fun clearExpired() {
        val now = System.currentTimeMillis()
        records.entries.removeIf { now - it.value.fetchedAtMillis > CACHE_TTL_MILLIS }
    }
}

/**
 * Refreshes YouTube metadata through NewPipe's player extractor and caches the result.
 * The app does not pass NewPipe stream URLs to the downloader; yt-dlp always resolves
 * its own current URLs when a download is started or resumed.
 */
internal object YoutubeLinkRefresher {
    fun cached(videoUrl: String): VideoResCacheInfo? =
        VideoResInfoCache.getFresh(videoUrl)

    fun refresh(videoUrl: String): VideoResCacheInfo {
        VideoResInfoCache.getFresh(videoUrl)?.let { return it }
        val refreshed = NewPipeExtractorEngine.extractVideoMetadata(videoUrl)
        VideoResInfoCache.put(refreshed)
        VideoResInfoCache.clearExpired()
        return refreshed
    }

    fun invalidate(videoUrl: String) {
        // No persisted media URL is retained; removing this entry forces fresh extraction.
        VideoResInfoCache.put(
            VideoResCacheInfo(
                url = videoUrl,
                title = "",
                uploader = "",
                thumbnailUrl = null,
                durationSeconds = 0,
                fetchedAtMillis = 0L
            )
        )
    }
}
