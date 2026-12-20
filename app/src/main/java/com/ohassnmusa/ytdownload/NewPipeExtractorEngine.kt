package com.ohassnmusa.ytdownload

import android.content.Context

import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
import com.ohassnmusa.ytdownload.potoken.YoutubePoTokenProvider
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.OkHttpClient
import okhttp3.Request as HttpRequest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.Locale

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

    override fun execute(request: Request): Response {
        val url = request.url()
        val host = runCatching { java.net.URI(url).host.orEmpty().lowercase() }.getOrDefault("")
        val body = request.dataToSend()?.toRequestBody(null)
        val builder = okhttp3.Request.Builder()
            .url(url)
            .method(request.httpMethod(), body)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0"
            )

        request.headers().forEach { (name, values) ->
            builder.removeHeader(name)
            values.forEach { value -> builder.addHeader(name, value) }
        }
        val storedCookies = YoutubeCookieStore.cookieHeaderFor(url)
        if (storedCookies.isNotBlank()) {
            val suppliedCookie = request.headers().entries
                .firstOrNull { it.key.equals("Cookie", ignoreCase = true) }
                ?.value.orEmpty().joinToString("; ")
            val combined = listOf(suppliedCookie, storedCookies)
                .filter { it.isNotBlank() }
                .joinToString("; ")
            builder.header("Cookie", combined)
        }

        client.newCall(builder.build()).execute().use { response ->
            if (response.code == 429) {
                throw ReCaptchaException("YouTube requested a reCAPTCHA challenge", url)
            }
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
    private var applicationContext: Context? = null

    @Volatile
    private var poTokenProvider: YoutubePoTokenProvider? = null

    private val sizeProbeClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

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
    fun initialize(context: Context? = null) {
        context?.applicationContext?.let {
            applicationContext = it
            YoutubeCookieStore.initialize(it)
        }
        if (initialized) return
        val downloader = NewPipeHttpDownloader()
        NewPipe.init(downloader)
        applicationContext?.let { appContext ->
            val provider = YoutubePoTokenProvider(appContext)
            poTokenProvider = provider
            YoutubeStreamExtractor.setPoTokenProvider(provider)
        }
        initialized = true
    }

    /**
     * Probe the size of a YouTube stream without downloading its body.
     * CDN responses normally expose the total in Content-Range for a one-byte request.
     */
    internal fun webEmbeddedPlayerPoToken(videoId: String) =
        poTokenProvider?.getWebEmbeddedPlayerPoToken(videoId)

    private fun probeContentLength(url: String): Long {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return 0L
        val requestBuilder = HttpRequest.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0")
            .header("Range", "bytes=0-0")
            .header("Accept-Encoding", "identity")
            .get()
        YoutubeCookieStore.cookieHeaderFor(url).takeIf { it.isNotBlank() }?.let {
            requestBuilder.header("Cookie", it)
        }
        val request = requestBuilder.build()
        return runCatching {
            sizeProbeClient.newCall(request).execute().use { response ->
                response.header("Content-Range")
                    ?.substringAfterLast('/', "")
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
                    ?: response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }
                    ?: response.body?.contentLength()?.takeIf { it > 0L }
                    ?: 0L
            }
        }.getOrDefault(0L)
    }

    private fun probeStreamSizes(streams: List<Stream>): Map<String, Long> {
        val targets = streams.mapNotNull { stream ->
            if (!stream.isUrl || !stream.content.startsWith("http")) return@mapNotNull null
            val key = when (stream) {
                is VideoStream -> {
                    val id = stream.itag.takeIf { it >= 0 }?.toString()
                        ?: stream.id.trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    (if (stream.isVideoOnly) "v:" else "m:") + id
                }
                is AudioStream -> {
                    val id = stream.itag.takeIf { it >= 0 }?.toString()
                        ?: stream.id.trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    "a:" + id
                }
                else -> return@mapNotNull null
            }
            key to stream.content
        }.distinctBy { it.first }.take(32)

        if (targets.isEmpty()) return emptyMap()
        val executor = Executors.newFixedThreadPool(4)
        return try {
            val futures = executor.invokeAll(
                targets.map { target -> Callable { target.first to probeContentLength(target.second) } },
                8,
                TimeUnit.SECONDS
            )
            futures.mapNotNull { future ->
                if (future.isCancelled) null else runCatching { future.get() }.getOrNull()
            }.filter { it.second > 0L }.toMap()
        } finally {
            executor.shutdownNow()
        }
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

    /**
     * Resolve a short-lived progressive MP4 stream for in-app preview. The URL is returned
     * only to the caller's in-memory player state and is never written to preferences/history.
     */
    internal fun resolvePreviewStreamUrl(videoUrl: String): String {
        initialize()
        val streamInfo = takeCachedStreamInfo(videoUrl) ?: runCatching {
            StreamInfo.getInfo(ServiceList.YouTube, videoUrl).also {
                streamInfoCache[videoUrl] = System.currentTimeMillis() to it
            }
        }.getOrNull()

        val progressive = streamInfo?.videoStreams
            ?.asSequence()
            ?.filter {
                !it.isVideoOnly && it.isUrl && it.content.startsWith("http") &&
                    it.format?.suffix?.lowercase(Locale.ROOT) in setOf("mp4", "m4v")
            }
            ?.maxByOrNull { it.height }
        if (progressive != null) return progressive.content

        // If the Android extractor was rejected, try the anonymous embedded player.
        val fallback = extractVideoInfo(videoUrl)
        val compatible = { formats: List<NativeVideoFormat> ->
            formats.filter {
                it.height > 0 && it.vcodec != null && it.vcodec != "none" &&
                    it.acodec != null && it.acodec != "none" &&
                    it.suffix.lowercase(Locale.ROOT) in setOf("mp4", "m4v")
            }
        }
        // The regular player may expose only adaptive video/audio pairs. Ask the embedded
        // player separately for a progressive preview before declaring preview unsupported.
        val embedded = compatible(fallback.formats).maxByOrNull { it.height }
            ?: runCatching {
                compatible(YoutubeWebEmbedExtractor.extractVideoInfo(videoUrl).formats)
                    .maxByOrNull { it.height }
            }.getOrNull()
            ?: throw IllegalStateException(
                "No progressive MP4 preview is available. The video may still have downloadable adaptive formats."
            )

        if (embedded.formatId.startsWith("web:m:")) {
            return YoutubeWebEmbedExtractor.resolveStreams(videoUrl, embedded.formatId).single().url
        }

        val refreshed = takeCachedStreamInfo(videoUrl)
            ?: throw IllegalStateException("Preview stream is not available")
        val itag = embedded.formatId.removePrefix("m:")
        return refreshed.videoStreams.firstOrNull {
            !it.isVideoOnly && (it.itag.toString() == itag || it.id == itag)
        }?.content?.takeIf { it.startsWith("http") }
            ?: throw IllegalStateException("Preview stream expired; retry the preview")
    }

    internal fun extractVideoInfo(videoUrl: String): NativeVideoInfo {
        initialize()

        // Keep the NewPipe result when available, but do not treat an audio-only result
        // as proof that YouTube has no video formats. Some player clients expose different
        // subsets of formats, so query the embedded player as a complementary source.
        val infoResult = runCatching {
            StreamInfo.getInfo(ServiceList.YouTube, videoUrl)
        }
        val info = infoResult.getOrNull()

        if (info != null) {
            streamInfoCache[videoUrl] = System.currentTimeMillis() to info
        }

        val duration = info?.duration?.coerceAtLeast(0L)
            ?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: 0

        val allStreams = info?.let {
            buildList<Stream> {
                addAll(it.videoStreams)
                addAll(it.videoOnlyStreams)
                addAll(it.audioStreams)
            }
        }.orEmpty()
        val exactSizes = if (allStreams.isNotEmpty()) probeStreamSizes(allStreams) else emptyMap()

        val videoFormats = info?.let { streamInfo ->
            (streamInfo.videoStreams + streamInfo.videoOnlyStreams).mapNotNull { stream ->
                val id = stream.itag.takeIf { it >= 0 }?.toString()
                    ?: stream.id.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val muxed = !stream.isVideoOnly
                val formatId = (if (muxed) "m:" else "v:") + id
                NativeVideoFormat(
                    formatId = formatId,
                    height = stream.height.coerceAtLeast(0),
                    vcodec = stream.codec ?: "video",
                    acodec = if (muxed) "audio" else "none",
                    fileSize = exactSizes[formatId] ?: 0L,
                    tbr = stream.bitrate.coerceAtLeast(0) / 1000.0,
                    suffix = stream.format?.suffix.orEmpty()
                )
            }
        }.orEmpty()

        val audioFormats = info?.audioStreams?.mapNotNull { stream ->
            val id = stream.itag.takeIf { it >= 0 }?.toString()
                ?: stream.id.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val formatId = "a:" + id
            NativeVideoFormat(
                formatId = formatId,
                height = 0,
                vcodec = "none",
                acodec = stream.codec ?: "audio",
                fileSize = exactSizes[formatId] ?: 0L,
                abr = (stream.averageBitrate.takeIf { it > 0 } ?: stream.bitrate)
                    .coerceAtLeast(0) / 1000.0,
                suffix = stream.format?.suffix.orEmpty()
            )
        }.orEmpty()

        // Request the complementary player response when NewPipe omitted video formats,
        // or exposed only video-only streams without a usable audio companion.
        val needsComplementaryFormats = videoFormats.isEmpty() ||
            (videoFormats.none { it.acodec != null && it.acodec != "none" } && audioFormats.isEmpty())
        val embedded = if (needsComplementaryFormats) {
            runCatching { YoutubeWebEmbedExtractor.extractVideoInfo(videoUrl) }.getOrNull()
        } else {
            null
        }

        val mergedFormats = (videoFormats + audioFormats + embedded?.formats.orEmpty())
            .distinctBy { it.formatId }

        if (mergedFormats.isEmpty()) {
            val cause = infoResult.exceptionOrNull()
            throw IllegalStateException(
                "YouTube did not return usable video or audio formats. " +
                    (embedded?.let { "The embedded player returned no compatible formats." }
                        ?: cause?.message
                        ?: "The available player clients returned no formats."),
                cause
            )
        }

        return NativeVideoInfo(
            title = info?.name.orEmpty().ifBlank { embedded?.title ?: "YouTube video" },
            thumbnail = info?.thumbnails?.firstOrNull()?.url ?: embedded?.thumbnail,
            uploader = info?.uploaderName.orEmpty().ifBlank { embedded?.uploader.orEmpty() },
            duration = duration.takeIf { it > 0 } ?: embedded?.duration ?: 0,
            webpageUrl = videoUrl,
            formats = mergedFormats
        )
    }

    internal fun extractVideoMetadata(videoUrl: String): VideoResCacheInfo {
        initialize()
        val info = runCatching { StreamInfo.getInfo(ServiceList.YouTube, videoUrl) }.getOrNull()
        if (info == null) {
            val embedded = YoutubeWebEmbedExtractor.extractVideoInfo(videoUrl)
            return VideoResCacheInfo(
                url = videoUrl,
                title = embedded.title,
                uploader = embedded.uploader,
                thumbnailUrl = embedded.thumbnail,
                durationSeconds = embedded.duration,
                fetchedAtMillis = System.currentTimeMillis()
            )
        }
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
