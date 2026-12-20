package com.ohassnmusa.ytdownload

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as ExtractorRequest
import org.schabi.newpipe.extractor.downloader.Response as ExtractorResponse
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * NewPipe-based YouTube extraction layer.
 *
 * This class intentionally owns extraction only. Media transfer is handled by the
 * dedicated download engine so expiring stream URLs can be refreshed before a retry.
 */
internal object ReferenceYoutubeEngine {
    data class SearchItem(
        val title: String,
        val url: String,
        val thumbnail: String?,
        val uploader: String,
        val durationSeconds: Int
    )

    private val lock = Any()
    @Volatile private var initialized = false
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun initialize() {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            NewPipe.init(OkHttpExtractorDownloader(client))
            initialized = true
        }
    }

    fun search(query: String, limit: Int = 6): List<SearchItem> {
        initialize()
        require(query.isNotBlank()) { "Search query is empty" }
        val service: StreamingService = NewPipe.getServiceByUrl("https://www.youtube.com")
        val extractor = service.getSearchExtractor(query)
        extractor.fetchPage()
        val info = SearchInfo.getInfo(extractor)
        return info.relatedItems
            .asSequence()
            .filterIsInstance<StreamInfoItem>()
            .take(limit.coerceIn(1, 20))
            .map { item ->
                SearchItem(
                    title = item.name.orEmpty(),
                    url = item.url,
                    thumbnail = item.thumbnails.firstOrNull()?.url,
                    uploader = item.uploaderName.orEmpty(),
                    durationSeconds = item.duration.coerceAtLeast(0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                )
            }
            .filter { it.url.isNotBlank() && it.title.isNotBlank() }
            .toList()
    }

    /** Full metadata and native stream lists from YoutubeStreamExtractor. */
    fun extractStreamInfo(url: String): StreamInfo {
        initialize()
        require(url.startsWith("https://") || url.startsWith("http://")) { "Invalid video URL" }
        return StreamInfo.getInfo(url)
    }
}

/** OkHttp adapter required by NewPipe Extractor's Downloader contract. */
private class OkHttpExtractorDownloader(
    private val client: OkHttpClient
) : Downloader() {
    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: ExtractorRequest): ExtractorResponse {
        val builder = okhttp3.Request.Builder().url(request.url())
        request.headers().forEach { (name, values) ->
            values.forEach { value -> builder.addHeader(name, value) }
        }

        val bodyBytes = request.dataToSend()
        val httpMethod = request.httpMethod().uppercase()
        when (httpMethod) {
            "GET" -> builder.get()
            "HEAD" -> builder.head()
            "POST" -> {
                val contentType = request.headers().entries
                    .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                    ?.value?.firstOrNull() ?: "application/octet-stream"
                builder.post((bodyBytes ?: ByteArray(0)).toRequestBody(contentType.toMediaType()))
            }
            else -> builder.method(
                httpMethod,
                bodyBytes?.toRequestBody() ?: if (httpMethod in setOf("PUT", "PATCH")) {
                    ByteArray(0).toRequestBody()
                } else null
            )
        }

        client.newCall(builder.build()).execute().use { response ->
            val headers = response.headers.toMultimap()
            val text = response.body?.string().orEmpty()
            return ExtractorResponse(
                response.code,
                response.message,
                headers,
                text,
                response.request.url.toString()
            )
        }
    }
}
