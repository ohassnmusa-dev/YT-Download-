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
import okhttp3.RequestBody.Companion.toRequestBody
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
 * Metadata cache entry. Expiring stream URLs are never persisted; stream IDs are resolved again before download.
 */
internal data class VideoResCacheInfo(
    val url: String,
    val title: String,
    val uploader: String,
    val thumbnailUrl: String?,
    val durationSeconds: Int,
    val fetchedAtMillis: Long
)


/** App-owned metadata and format models. They intentionally contain no expiring media URLs. */
internal data class NativeVideoInfo(
    val title: String,
    val thumbnail: String?,
    val uploader: String,
    val duration: Int,
    val webpageUrl: String,
    val formats: List<NativeVideoFormat>
)

internal data class NativeVideoFormat(
    val formatId: String,
    val height: Int,
    val vcodec: String?,
    val acodec: String?,
    val fileSize: Long = 0L,
    val fileSizeApproximate: Long = 0L,
    val tbr: Double = 0.0,
    val abr: Double = 0.0,
    val suffix: String = ""
)

/**
 * A small HTTP adapter required by NewPipe Extractor. Requests are executed with redirects
 * enabled, UTF-8 response handling, and the headers supplied by the extractor.
 */
private class NewPipeHttpDownloader : Downloader() {
    private val client = okhttp3.OkHttpClient.Builder()
        .connectTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(45, java.util.concurrent.TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    @Volatile
    private var youtubeCookies: String = ""

    fun setYouTubeCookies(value: String) {
        youtubeCookies = value.trim()
    }

    override fun execute(request: Request): Response {
        val url = request.url()
        val host = runCatching { java.net.URI(url).host.orEmpty().lowercase() }.getOrDefault("")
        val isYouTubeHost = host == "youtube.com" || host.endsWith(".youtube.com") ||
            host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com")

        val body = request.dataToSend()?.toRequestBody(null)
        val builder = okhttp3.Request.Builder()
            .url(url)
            .method(request.httpMethod(), body)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0"
            )

        if (isYouTubeHost && youtubeCookies.isNotBlank()) {
            builder.header("Cookie", youtubeCookies)
        }
        request.headers().forEach { (name, values) ->
            builder.removeHeader(name)
            values.forEach { value -> builder.addHeader(name, value) }
        }

        client.newCall(builder.build()).execute().use { response ->
            val responseBody = if (request.httpMethod().equals("HEAD", ignoreCase = true)) {
                ""
            } else {
                response.body?.string().orEmpty()
            }
            return Response(
                response.code,
                response.message,
                response.headers.toMultimap(),
                responseBody,
                response.request.url.toString()
            )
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
    private const val STREAM_INFO_CACHE_TTL_MILLIS = 120_000L
    private val streamInfoCache = ConcurrentHashMap<String, Pair<Long, StreamInfo>>()

    @Volatile
    private var initialized = false
    @Volatile
    private var httpDownloader: NewPipeHttpDownloader? = null

    internal fun takeCachedStreamInfo(videoUrl: String): StreamInfo? {
        val cached = streamInfoCache[videoUrl] ?: return null
        val age = System.currentTimeMillis() - cached.first
        if (age !in 0..STREAM_INFO_CACHE_TTL_MILLIS) {
            streamInfoCache.remove(videoUrl, cached)
            return null
        }
        return cached.second
    }

    @Synchronized
    fun initialize() {
        if (initialized) return
        val downloader = NewPipeHttpDownloader()
        httpDownloader = downloader
        NewPipe.init(downloader)
        initialized = true
    }

    internal fun setYouTubeCookies(cookieHeader: String) {
        initialize()
        httpDownloader?.setYouTubeCookies(cookieHeader)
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

    internal fun extractVideoInfo(videoUrl: String): NativeVideoInfo {
        initialize()
        val info = StreamInfo.getInfo(ServiceList.YouTube, videoUrl)
        streamInfoCache[videoUrl] = System.currentTimeMillis() to info
        val duration = info.duration.coerceAtLeast(0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val videoFormats = (info.videoStreams + info.videoOnlyStreams).mapNotNull { stream ->
            val id = stream.itag.takeIf { it >= 0 }?.toString() ?: stream.id.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val muxed = !stream.isVideoOnly
            NativeVideoFormat(
                formatId = (if (muxed) "m:" else "v:") + id,
                height = stream.height.coerceAtLeast(0),
                vcodec = stream.codec ?: "video",
                acodec = if (muxed) "audio" else "none",
                tbr = stream.bitrate.coerceAtLeast(0) / 1000.0,
                suffix = stream.format?.suffix.orEmpty()
            )
        }
        val audioFormats = info.audioStreams.mapNotNull { stream ->
            val id = stream.itag.takeIf { it >= 0 }?.toString() ?: stream.id.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            NativeVideoFormat(
                formatId = "a:" + id,
                height = 0,
                vcodec = "none",
                acodec = stream.codec ?: "audio",
                abr = (stream.averageBitrate.takeIf { it > 0 } ?: stream.bitrate).coerceAtLeast(0) / 1000.0,
                suffix = stream.format?.suffix.orEmpty()
            )
        }
        return NativeVideoInfo(
            title = info.name.orEmpty().ifBlank { "YouTube video" },
            thumbnail = info.thumbnails.firstOrNull()?.url,
            uploader = info.uploaderName.orEmpty(),
            duration = duration,
            webpageUrl = videoUrl,
            formats = videoFormats + audioFormats
        )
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
 * never expiring media URLs or a replacement for the app's format choices.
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

    fun remove(url: String) {
        records.remove(url)
    }

    fun clearExpired() {
        val now = System.currentTimeMillis()
        records.entries.removeIf { now - it.value.fetchedAtMillis > CACHE_TTL_MILLIS }
    }
}

/**
 * Refreshes YouTube metadata through NewPipe's player extractor and caches the result.
 * The app does not persist media URLs; the downloader resolves current URLs at start/resume.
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
        VideoResInfoCache.remove(videoUrl)
    }
}
