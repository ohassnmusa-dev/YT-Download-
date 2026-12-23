package com.ohassnmusa.ytdownload

import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.YoutubeStreamHelper
import com.grack.nanojson.JsonWriter
import org.schabi.newpipe.extractor.utils.Parser
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Anonymous WEB_EMBEDDED_PLAYER fallback. YouTube allows some age-restricted videos to be
 * watched through embeds; this path does not bypass account-only age checks.
 *
 * Media URLs are resolved again at download time and are never persisted.
 */
internal object YoutubeWebEmbedExtractor {
    internal data class ResolvedMedia(
        val url: String,
        val suffix: String,
        val isAudio: Boolean,
        val sizeBytes: Long
    )

    private data class WebResponse(
        val videoId: String,
        val cpn: String,
        val root: JSONObject,
        val streamingData: JSONObject
    )

    fun resolvePreviewStream(videoUrl: String): String? {
        val page = fetch(videoUrl)
        val formats = page.streamingData.optJSONArray("formats") ?: return null
        val candidates = (0 until formats.length()).mapNotNull { index ->
            val item = formats.optJSONObject(index) ?: return@mapNotNull null
            val mime = item.optString("mimeType")
            if (!mime.startsWith("video/") || !mime.contains("codecs=") ||
                !mime.contains("mp4a", ignoreCase = true)) return@mapNotNull null
            val url = runCatching { resolveUrl(page.videoId, page.cpn, item) }.getOrNull()
                ?: return@mapNotNull null
            Triple(item.optInt("height", 0), item.optLong("bitrate", 0L), url)
        }
        return candidates.maxWithOrNull(compareBy<Triple<Int, Long, String>> { it.first }.thenBy { it.second })?.third
    }

    fun extractVideoInfo(videoUrl: String): NativeVideoInfo {
        val page = fetch(videoUrl)
        val details = page.root.optJSONObject("videoDetails") ?: JSONObject()
        val formats = collectFormats(page.streamingData)

        val thumbnailArray = details.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val thumbnail = thumbnailArray?.lastHttpUrl()

        return NativeVideoInfo(
            title = details.optString("title").takeIf { it.isNotBlank() } ?: "YouTube video",
            thumbnail = thumbnail,
            uploader = details.optString("author"),
            duration = details.optString("lengthSeconds").toIntOrNull()?.coerceAtLeast(0) ?: 0,
            webpageUrl = videoUrl,
            formats = formats
        )
    }

    fun resolveStreams(videoUrl: String, selector: String): List<ResolvedMedia> {
        val page = fetch(videoUrl)
        val selected = selector.split("+")
        require(selected.isNotEmpty() && selected.all { it.startsWith("web:") }) {
            "Invalid embedded-player format selection"
        }

        return selected.map { part ->
            val components = part.split(":")
            require(components.size == 3 && components[1] in setOf("m", "v", "a")) {
                "Invalid embedded-player format ID"
            }
            val kind = components[1]
            val itag = components[2].toIntOrNull()
                ?: throw IllegalArgumentException("Invalid embedded-player itag")
            val arrayName = if (kind == "m") "formats" else "adaptiveFormats"
            val array = page.streamingData.optJSONArray(arrayName)
                ?: throw IllegalStateException("Embedded player did not return $arrayName")
            val data = array.findByItag(itag)
                ?: throw IllegalStateException("Selected embedded format is no longer available")
            val url = resolveUrl(page.videoId, page.cpn, data)
            val mime = data.optString("mimeType")
            val suffix = mime.substringAfter("/", "mp4").substringBefore(";")
                .lowercase().takeIf { it.matches(Regex("[a-z0-9]{2,5}")) } ?: "mp4"
            ResolvedMedia(
                url = url,
                suffix = suffix,
                isAudio = kind == "a",
                sizeBytes = data.optString("contentLength").toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            )
        }
    }

    private fun fetch(videoUrl: String): WebResponse {
        val videoId = parseVideoId(videoUrl)
        val cpn = YoutubeParsingHelper.generateContentPlaybackNonce()
        val signatureTimestamp = runCatching {
            YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId)
        }.getOrDefault(0)

        val response = YoutubeStreamHelper.getWebEmbeddedPlayerResponse(
            NewPipe.getPreferredLocalization(),
            NewPipe.getPreferredContentCountry(),
            videoId,
            cpn,
            NewPipeExtractorEngine.webEmbeddedPlayerPoToken(videoId),
            signatureTimestamp
        )
        val root = JSONObject(JsonWriter.string(response))
        val playability = root.optJSONObject("playabilityStatus")
        val status = playability?.optString("status").orEmpty()
        if (status.isNotBlank() && !status.equals("OK", ignoreCase = true)) {
            val reason = playability?.optString("reason").orEmpty()
            throw IllegalStateException("WEB_EMBEDDED $status: $reason")
        }
        val streaming = root.optJSONObject("streamingData")
            ?: throw IllegalStateException("WEB_EMBEDDED player returned no streaming formats")
        return WebResponse(videoId, cpn, root, streaming)
    }

    private fun collectFormats(streaming: JSONObject): List<NativeVideoFormat> {
        val result = mutableListOf<NativeVideoFormat>()
        addFormats(result, streaming.optJSONArray("formats"), muxed = true)
        addFormats(result, streaming.optJSONArray("adaptiveFormats"), muxed = false)
        return result.distinctBy { it.formatId }
    }

    private fun addFormats(
        output: MutableList<NativeVideoFormat>,
        formats: JSONArray?,
        muxed: Boolean
    ) {
        if (formats == null) return
        for (index in 0 until formats.length()) {
            val item = formats.optJSONObject(index) ?: continue
            val itag = item.optInt("itag", -1)
            if (itag < 0) continue

            val mimeType = item.optString("mimeType")
            val mime = mimeType.substringBefore(";").lowercase()
            val suffix = mime.substringAfter("/", "").takeIf { it.isNotBlank() } ?: continue
            val codecs = Regex("codecs=\"([^\"]+)\"")
                .find(mimeType)?.groupValues?.getOrNull(1)
                ?.split(",")?.map { it.trim() }.orEmpty()
            val audioCodec = codecs.firstOrNull { isAudioCodec(it) }
                ?: if (mime.startsWith("audio/")) codecs.firstOrNull() ?: "audio" else null
            val videoCodec = codecs.firstOrNull { !isAudioCodec(it) }
                ?: if (mime.startsWith("video/")) "video" else null

            val kind = when {
                mime.startsWith("audio/") -> "a"
                !videoCodec.isNullOrBlank() && muxed && !audioCodec.isNullOrBlank() -> "m"
                !videoCodec.isNullOrBlank() -> "v"
                else -> continue
            }

            val formatId = "web:$kind:$itag"
            output += NativeVideoFormat(
                formatId = formatId,
                height = if (kind == "a") 0 else item.optInt("height", 0).coerceAtLeast(0),
                vcodec = videoCodec ?: "none",
                acodec = audioCodec ?: "none",
                fileSize = item.optString("contentLength").toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                tbr = item.optDouble("bitrate", 0.0).coerceAtLeast(0.0) / 1000.0,
                abr = item.optDouble("averageBitrate", 0.0).coerceAtLeast(0.0) / 1000.0,
                suffix = suffix
            )
        }
    }

    private fun resolveUrl(videoId: String, cpn: String, format: JSONObject): String {
        var streamUrl = format.optString("url").takeIf { it.startsWith("http") }.orEmpty()
        if (streamUrl.isBlank()) {
            val cipherText = format.optString("signatureCipher")
                .ifBlank { format.optString("cipher") }
            require(cipherText.isNotBlank()) { "Embedded format has no downloadable URL" }
            val cipher = Parser.compatParseMap(cipherText)
            val baseUrl = cipher["url"].orEmpty()
            require(baseUrl.startsWith("http")) { "Embedded format cipher has no URL" }
            val encryptedSignature = cipher["s"].orEmpty()
            val signature = if (encryptedSignature.isNotBlank()) {
                YoutubeJavaScriptPlayerManager.deobfuscateSignature(videoId, encryptedSignature)
            } else {
                cipher["sig"] ?: cipher["signature"].orEmpty()
            }
            val signatureName = cipher["sp"].takeIf { !it.isNullOrBlank() } ?: "signature"
            streamUrl = if (signature.isNotBlank()) {
                baseUrl + (if (baseUrl.contains("?")) "&" else "?") +
                    signatureName + "=" + encodeQuery(signature)
            } else {
                baseUrl
            }
        }

        streamUrl = YoutubeJavaScriptPlayerManager
            .getUrlWithThrottlingParameterDeobfuscated(videoId, streamUrl)
        if (!Regex("[?&]cpn=").containsMatchIn(streamUrl)) {
            streamUrl += (if (streamUrl.contains("?")) "&" else "?") + "cpn=" + encodeQuery(cpn)
        }
        return streamUrl
    }

    private fun parseVideoId(url: String): String {
        val id = when {
            url.contains("youtu.be/") -> url.substringAfter("youtu.be/").substringBefore('?').substringBefore('/')
            url.contains("youtube.com/shorts/") -> url.substringAfter("youtube.com/shorts/").substringBefore('?').substringBefore('/')
            url.contains("youtube.com/embed/") -> url.substringAfter("youtube.com/embed/").substringBefore('?').substringBefore('/')
            else -> Regex("[?&]v=([A-Za-z0-9_-]{11})").find(url)?.groupValues?.getOrNull(1).orEmpty()
        }
        require(id.matches(Regex("[A-Za-z0-9_-]{11}"))) { "Invalid YouTube video URL" }
        return id
    }

    private fun isAudioCodec(codec: String): Boolean {
        val lower = codec.lowercase()
        return lower.startsWith("mp4a") || lower.startsWith("opus") ||
            lower.startsWith("vorbis") || lower.startsWith("ac-3") ||
            lower.startsWith("ec-3") || lower.startsWith("alac") ||
            lower.startsWith("dts") || lower.startsWith("flac")
    }

    private fun JSONArray.lastHttpUrl(): String? {
        for (index in length() - 1 downTo 0) {
            val url = optJSONObject(index)?.optString("url")
            if (!url.isNullOrBlank() && url.startsWith("http")) return url
        }
        return null
    }

    private fun JSONArray.findByItag(itag: Int): JSONObject? {
        for (index in 0 until length()) {
            val item = optJSONObject(index) ?: continue
            if (item.optInt("itag", -1) == itag) return item
        }
        return null
    }

    private fun encodeQuery(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())
}
