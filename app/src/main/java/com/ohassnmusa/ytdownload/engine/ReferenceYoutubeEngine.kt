package com.ohassnmusa.ytdownload.engine

import android.content.SharedPreferences
import android.net.Uri
import com.ohassnmusa.ytdownload.CookieVault
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as ExtractorRequest
import org.schabi.newpipe.extractor.downloader.Response as ExtractorResponse
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.IOException
import java.util.concurrent.TimeUnit

internal data class EngineSearchResult(
    val title: String,
    val url: String,
    val thumbnail: String?,
    val uploader: String,
    val durationSeconds: Int
)

internal data class EngineVideoFormat(
    val formatId: String,
    val height: Int,
    val vcodec: String?,
    val acodec: String?,
    val sizeBytes: Long,
    val bitrateBitsPerSecond: Long,
    val extension: String,
    val directUrl: String,
    val audioOnly: Boolean = false
)

internal data class EngineVideoInfo(
    val title: String,
    val webpageUrl: String,
    val thumbnail: String?,
    val uploader: String,
    val durationSeconds: Int,
    val formats: List<EngineVideoFormat>
)

/**
 * NewPipe-based YouTube metadata/search layer.
 *
 * It deliberately does not contain server credentials or private API endpoints from the
 * reference application. Requests are made by NewPipe Extractor through this OkHttp adapter.
 */
internal object ReferenceYoutubeEngine {
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    @Volatile
    private var initialized = false

    @Synchronized
    fun initialize(cookies: SharedPreferences) {
        if (initialized) return

        val client = OkHttpClient.Builder()
            .connectTimeout(18, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()

        NewPipe.init(object : Downloader() {
            override fun execute(request: ExtractorRequest): ExtractorResponse {
                val builder = okhttp3.Request.Builder()
                    .url(request.url())
                    .header("User-Agent", USER_AGENT)

                request.headers().forEach { (name, values) ->
                    values.forEach { value -> builder.addHeader(name, value) }
                }

                CookieVaultBridge.headerFor(cookies, request.url())?.let {
                    builder.header("Cookie", it)
                }

                when (request.httpMethod().uppercase()) {
                    "GET" -> builder.get()
                    "HEAD" -> builder.head()
                    "POST" -> {
                        val body = request.dataToSend()
                            ?: ByteArray(0)
                        builder.post(body.toRequestBody("application/octet-stream".toMediaType()))
                    }
                    else -> {
                        val body = request.dataToSend()?.toRequestBody()
                        builder.method(request.httpMethod().uppercase(), body)
                    }
                }

                client.newCall(builder.build()).execute().use { response ->
                    val bodyText = response.body?.string().orEmpty()
                    return ExtractorResponse(
                        response.code,
                        response.message,
                        response.headers.toMultimap(),
                        bodyText,
                        response.request.url.toString()
                    )
                }
            }
        })

        initialized = true
    }

    fun search(query: String, cookies: SharedPreferences): List<EngineSearchResult> {
        ensureInitialized(cookies)
        val service = ServiceList.YouTube
        val searchHandler = service.searchQHFactory.fromQuery(query)
        val searchInfo = SearchInfo.getInfo(service, searchHandler)

        return searchInfo.relatedItems
            .filterIsInstance<StreamInfoItem>()
            .mapNotNull { item ->
                val videoUrl = item.url?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
                val image = item.thumbnails
                    .maxByOrNull { (it.width.coerceAtLeast(0) * it.height.coerceAtLeast(0)).toLong() }
                    ?.url
                EngineSearchResult(
                    title = item.name.orEmpty(),
                    url = videoUrl,
                    thumbnail = image,
                    uploader = item.uploaderName.orEmpty(),
                    durationSeconds = item.duration.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                )
            }
    }

    fun streamHeaders(cookies: SharedPreferences, url: String): Map<String, String> = buildMap {
        put("User-Agent", USER_AGENT)
        put("Referer", "https://www.youtube.com/")
        CookieVaultBridge.headerFor(cookies, url)?.let { put("Cookie", it) }
    }

    fun getVideoInfo(videoUrl: String, cookies: SharedPreferences): EngineVideoInfo {
        ensureInitialized(cookies)
        val info = StreamInfo.getInfo(ServiceList.YouTube, videoUrl)

        val formats = buildList {
            info.videoStreams.orEmpty().forEach { stream ->
                toFormat(stream, audioOnly = false)?.let(::add)
            }
            info.videoOnlyStreams.orEmpty().forEach { stream ->
                toFormat(stream, audioOnly = false)?.let(::add)
            }
            info.audioStreams.orEmpty().forEach { stream ->
                toFormat(stream, audioOnly = true)?.let(::add)
            }
        }.distinctBy { it.formatId to it.directUrl }

        val thumbnail = info.thumbnails
            .maxByOrNull { (it.width.coerceAtLeast(0) * it.height.coerceAtLeast(0)).toLong() }
            ?.url

        return EngineVideoInfo(
            title = info.name.orEmpty(),
            webpageUrl = info.url?.takeIf { it.startsWith("http") } ?: videoUrl,
            thumbnail = thumbnail,
            uploader = info.uploaderName.orEmpty(),
            durationSeconds = info.duration.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
            formats = formats
        )
    }

    private fun toFormat(stream: VideoStream, audioOnly: Boolean): EngineVideoFormat? {
        if (!stream.isUrl) return null
        val directUrl = stream.content.takeIf { it.startsWith("http") } ?: return null
        val itag = stream.itagItem
        val mediaFormat = stream.format
        val height = stream.height.takeIf { it > 0 }
            ?: Regex("(\\d{3,4})p").find(stream.resolution.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
            ?: 0
        return EngineVideoFormat(
            formatId = stream.id,
            height = height,
            vcodec = stream.codec.takeIf { it.isNotBlank() },
            acodec = if (stream.isVideoOnly) "none" else "present",
            sizeBytes = itag?.contentLength?.takeIf { it > 0 } ?: 0L,
            bitrateBitsPerSecond = stream.bitrate.toLong().coerceAtLeast(0L),
            extension = mediaFormat?.suffix?.takeIf { it.isNotBlank() } ?: "mp4",
            directUrl = directUrl,
            audioOnly = audioOnly
        )
    }

    private fun toFormat(stream: AudioStream, audioOnly: Boolean): EngineVideoFormat? {
        if (!stream.isUrl) return null
        val directUrl = stream.content.takeIf { it.startsWith("http") } ?: return null
        val itag = stream.itagItem
        val mediaFormat = stream.format
        return EngineVideoFormat(
            formatId = stream.id,
            height = 0,
            vcodec = "none",
            acodec = stream.codec.takeIf { it.isNotBlank() } ?: "audio",
            sizeBytes = itag?.contentLength?.takeIf { it > 0 } ?: 0L,
            bitrateBitsPerSecond = stream.averageBitrate.toLong().coerceAtLeast(0L),
            extension = mediaFormat?.suffix?.takeIf { it.isNotBlank() } ?: "m4a",
            directUrl = directUrl,
            audioOnly = true
        )
    }

    private fun ensureInitialized(cookies: SharedPreferences) {
        if (!initialized) initialize(cookies)
    }
}

/**
 * Keeps cookie parsing separate from NewPipe's extractor adapter while reusing the app's
 * Android-Keystore encrypted cookie vault.
 */
internal object CookieVaultBridge {
    fun headerFor(prefs: SharedPreferences, url: String): String? {
        val raw = CookieVault.readForExtractor(prefs) ?: return null
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val path = uri.path.orEmpty().ifBlank { "/" }
        val secureRequest = uri.scheme.equals("https", ignoreCase = true)
        val nowSeconds = System.currentTimeMillis() / 1000L

        val values = raw.lineSequence()
            .map(String::trim)
            .filter { it.isNotEmpty() && (!it.startsWith("#") || it.startsWith("#HttpOnly_", ignoreCase = true)) }
            .map { line ->
                if (line.startsWith("#HttpOnly_", ignoreCase = true)) line.removePrefix("#HttpOnly_") else line
            }
            .mapNotNull { line ->
                val fields = line.split('\t')
                if (fields.size < 7) return@mapNotNull null
                val domainField = fields[0].lowercase()
                val includeSubdomains = fields[1].equals("TRUE", ignoreCase = true) || domainField.startsWith(".")
                val domain = domainField.removePrefix(".")
                val domainMatches = host == domain || (includeSubdomains && host.endsWith(".$domain"))
                val cookiePath = fields[2].ifBlank { "/" }
                val pathMatches = path.startsWith(cookiePath)
                val secure = fields[3].equals("TRUE", ignoreCase = true)
                val expires = fields[4].toLongOrNull() ?: 0L
                val notExpired = expires == 0L || expires > nowSeconds
                if (!domainMatches || !pathMatches || (secure && !secureRequest) || !notExpired) {
                    return@mapNotNull null
                }
                val name = fields[5]
                val value = fields[6]
                if (name.isBlank()) null else "$name=$value"
            }
            .toList()

        return values.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }
}
