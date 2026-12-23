package com.ohassnmusa.ytdownload

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Lightweight YouTube search through the public InnerTube WEB client.
 * Returns display metadata only; NewPipe Extractor resolves formats and media URLs.
 */
internal object YouTubeFastSearch {
    internal data class Result(
        val videoId: String,
        val title: String,
        val thumbnail: String?,
        val uploader: String,
        val durationSeconds: Int
    ) {
        val url: String get() = "https://www.youtube.com/watch?v=$videoId"
    }

    private const val ENDPOINT = "https://www.youtube.com/youtubei/v1/search"
    private const val FALLBACK_CLIENT_VERSION = "2.20241212.01.00"
    @Volatile private var cachedApiKey: String? = null
    @Volatile private var cachedClientVersion: String? = null

    fun search(query: String, limit: Int = 20): List<Result> {
        require(query.isNotBlank()) { "Search query is empty" }
        val (apiKey, clientVersion) = resolveApiConfig()
        val connection = (URL("$ENDPOINT?key=$apiKey&prettyPrint=false").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8_000
            readTimeout = 10_000
            doOutput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Origin", "https://www.youtube.com")
            setRequestProperty("Referer", "https://www.youtube.com/")
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36")
            setRequestProperty("X-YouTube-Client-Name", "1")
            setRequestProperty("X-YouTube-Client-Version", clientVersion)
            YouTubeCookieStore.cookieHeaderFor(ENDPOINT)?.let {
                setRequestProperty("Cookie", it)
            }
        }

        try {
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB")
                        put("clientVersion", clientVersion)
                        put("hl", "en")
                        put("gl", "US")
                    })
                })
                put("query", query)
            }.toString()
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("YouTube search returned HTTP $code")
            val root = JSONObject(response)
            val found = LinkedHashMap<String, Result>()
            collectVideoRenderers(root, found, limit.coerceIn(1, 50), 0)
            return found.values.toList()
        } finally {
            connection.disconnect()
        }
    }

    private fun resolveApiConfig(): Pair<String, String> {
        val existingKey = cachedApiKey
        val existingVersion = cachedClientVersion
        if (!existingKey.isNullOrBlank() && !existingVersion.isNullOrBlank()) {
            return existingKey to existingVersion
        }
        val homepage = (URL("https://www.youtube.com/").openConnection() as HttpURLConnection).apply {
            connectTimeout = 7_000
            readTimeout = 8_000
            useCaches = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36")
            YouTubeCookieStore.cookieHeaderFor("https://www.youtube.com/")?.let {
                setRequestProperty("Cookie", it)
            }
        }
        val html = try {
            homepage.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            homepage.disconnect()
        }
        val key = Regex("\"INNERTUBE_API_KEY\"\\s*:\\s*\"([^\"]+)\"")
            .find(html)?.groupValues?.getOrNull(1)
            ?.takeIf { it.isNotBlank() }
            ?: error("Could not obtain YouTube search API configuration")
        val clientVersion = Regex("\"INNERTUBE_CLIENT_VERSION\"\\s*:\\s*\"([^\"]+)\"")
            .find(html)?.groupValues?.getOrNull(1)
            ?.takeIf { it.isNotBlank() }
            ?: FALLBACK_CLIENT_VERSION
        cachedApiKey = key
        cachedClientVersion = clientVersion
        return key to clientVersion
    }

    private fun collectVideoRenderers(
        value: Any?,
        output: LinkedHashMap<String, Result>,
        limit: Int,
        depth: Int
    ) {
        if (depth > 48 || output.size >= limit) return
        when (value) {
            is JSONObject -> {
                val keys = value.keys()
                while (keys.hasNext() && output.size < limit) {
                    val key = keys.next()
                    val child = value.opt(key)
                    if (key == "videoRenderer" && child is JSONObject) {
                        parseVideo(child)?.let { output.putIfAbsent(it.videoId, it) }
                    }
                    if (child is JSONObject || child is JSONArray) {
                        collectVideoRenderers(child, output, limit, depth + 1)
                    }
                }
            }
            is JSONArray -> {
                for (index in 0 until value.length()) {
                    if (output.size >= limit) break
                    val child = value.opt(index)
                    if (child is JSONObject || child is JSONArray) {
                        collectVideoRenderers(child, output, limit, depth + 1)
                    }
                }
            }
        }
    }

    private fun parseVideo(renderer: JSONObject): Result? {
        val id = renderer.optString("videoId").trim()
        if (id.isBlank()) return null
        val title = textValue(renderer.optJSONObject("title")).ifBlank { "YouTube video" }
        val uploader = textValue(renderer.optJSONObject("ownerText"))
            .ifBlank { textValue(renderer.optJSONObject("shortBylineText")) }
        val thumbnailItems = renderer.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val thumbnail = thumbnailItems?.let { items ->
            (0 until items.length()).mapNotNull { index ->
                items.optJSONObject(index)?.optString("url")?.takeIf { it.startsWith("http") }
            }.lastOrNull()
        }
        val durationText = textValue(renderer.optJSONObject("lengthText"))
            .ifBlank {
                renderer.optJSONObject("lengthText")
                    ?.optJSONObject("accessibility")?.optJSONObject("accessibilityData")
                    ?.optString("label").orEmpty()
            }
        return Result(id, title, thumbnail, uploader, parseDuration(durationText))
    }

    private fun textValue(value: JSONObject?): String {
        if (value == null) return ""
        value.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it }
        val runs = value.optJSONArray("runs") ?: return ""
        return buildString {
            for (index in 0 until runs.length()) {
                append(runs.optJSONObject(index)?.optString("text").orEmpty())
            }
        }.trim()
    }

    private fun parseDuration(raw: String): Int {
        val match = Regex("(?:\\d{1,3}:)?\\d{1,2}:\\d{2}").find(raw) ?: return 0
        val parts = match.value.split(":").mapNotNull { it.toLongOrNull() }
        if (parts.size !in 2..3) return 0
        val seconds = parts.fold(0L) { total, part -> total * 60L + part }
        return seconds.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }
}
