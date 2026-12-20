package com.ohassnmusa.ytdownload

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties

/**
 * Local YouTube cookie vault.
 *
 * Plain cookie values exist only in memory while requests are being built. Persisted data is
 * AES-GCM encrypted with a non-exportable key generated in Android Keystore. No cookie contents
 * are written to logs, external storage, APK assets, or the repository.
 */
internal object YoutubeCookieStore {
    private const val PREFS = "youtube_cookie_vault"
    private const val ENCRYPTED_VALUE = "encrypted_cookie_records"
    private const val KEY_ALIAS = "yt_download_youtube_cookies_aes_gcm_v1"
    private const val MAX_IMPORT_BYTES = 1_500_000

    private data class CookieRecord(
        val domain: String,
        val path: String,
        val name: String,
        val value: String,
        val expiresAtSeconds: Long,
        val secure: Boolean
    )

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cachedRecords: List<CookieRecord>? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    @Synchronized
    fun importCookieFile(context: Context, uri: Uri): Int {
        initialize(context)
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("تعذر فتح ملف Cookies")
        val raw = input.use { stream ->
            val output = StringBuilder()
            BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                val buffer = CharArray(8192)
                var total = 0
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_IMPORT_BYTES) { "ملف Cookies أكبر من الحد المسموح" }
                    output.append(buffer, 0, count)
                }
            }
            output.toString()
        }
        val records = parseCookieFile(raw)
        require(records.isNotEmpty()) {
            "لم أجد Cookies صالحة لـ YouTube. استخدم Netscape cookies.txt أو JSON cookie export."
        }
        persist(records)
        cachedRecords = records
        return records.size
    }

    fun hasCookies(): Boolean = loadRecords().isNotEmpty()

    fun cookieCount(): Int = loadRecords().size

    /** Returns only cookies whose domain/path/scheme match the request URL. */
    fun cookieHeaderFor(url: String): String {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return ""
        val path = runCatching { URI(url).rawPath.orEmpty().ifBlank { "/" } }.getOrDefault("/")
        val isHttps = url.startsWith("https://", ignoreCase = true)
        val now = System.currentTimeMillis() / 1000L
        return loadRecords()
            .asSequence()
            .filter { cookie ->
                val domain = cookie.domain.trimStart('.').lowercase()
                (host == domain || host.endsWith(".$domain")) &&
                    (!cookie.secure || isHttps) &&
                    (cookie.expiresAtSeconds <= 0L || cookie.expiresAtSeconds > now) &&
                    pathMatches(path, cookie.path)
            }
            .sortedByDescending { it.path.length }
            .distinctBy { it.name }
            .joinToString("; ") { "${it.name}=${it.value}" }
    }

    @Synchronized
    fun clear() {
        val context = appContext ?: return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(ENCRYPTED_VALUE).commit()
        cachedRecords = emptyList()
        runCatching {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            keyStore.deleteEntry(KEY_ALIAS)
        }
    }

    private fun pathMatches(requestPath: String, cookiePath: String): Boolean {
        if (requestPath == cookiePath) return true
        if (!requestPath.startsWith(cookiePath)) return false
        return cookiePath.endsWith("/") || requestPath.getOrNull(cookiePath.length) == '/'
    }

    private fun parseCookieFile(raw: String): List<CookieRecord> {
        val trimmed = raw.trim()
        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            return parseJsonCookies(trimmed)
        }

        val records = mutableListOf<CookieRecord>()
        for (lineRaw in raw.lineSequence()) {
            val line = lineRaw.trim()
            if (line.isBlank()) continue
            if (line.startsWith("Cookie:", ignoreCase = true)) {
                parseCookieHeader(line.substringAfter(':').trim()).forEach(records::add)
                continue
            }
            val netscapeLine = line.startsWith("#HttpOnly_", ignoreCase = true)
            if (line.startsWith("#") && !netscapeLine) continue
            val normalized = if (netscapeLine) line.removePrefix("#HttpOnly_") else line
            val fields = normalized.split('\t')
            if (fields.size < 7) continue
            val domain = normalizeDomain(fields[0]) ?: continue
            val path = fields[2].ifBlank { "/" }
            val secure = fields[3].equals("TRUE", ignoreCase = true)
            val expires = fields[4].toLongOrNull() ?: 0L
            val name = fields[5].trim()
            val value = fields.drop(6).joinToString("\t").trim()
            if (name.isBlank()) continue
            records += CookieRecord(domain, path, name, value, expires, secure)
        }

        // Some cookie exporters save a raw "name=value; name2=value2" header, not Netscape format.
        if (records.isEmpty() && !trimmed.contains('\n') && trimmed.contains('=')) {
            records += parseCookieHeader(trimmed)
        }
        val now = System.currentTimeMillis() / 1000L
        return records.filter { it.expiresAtSeconds <= 0L || it.expiresAtSeconds > now }
            .distinctBy { "${it.domain}|${it.path}|${it.name}" }
    }

    private fun parseJsonCookies(raw: String): List<CookieRecord> {
        val root = runCatching { JSONObject(raw) }.getOrNull()
        val array = when {
            root != null -> root.optJSONArray("cookies")
                ?: root.optJSONArray("data")
                ?: JSONArray()
            else -> runCatching { JSONArray(raw) }.getOrNull() ?: JSONArray()
        }
        val result = mutableListOf<CookieRecord>()
        val now = System.currentTimeMillis() / 1000L
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val domain = normalizeDomain(item.optString("domain")) ?: continue
            val name = item.optString("name").trim()
            if (name.isBlank()) continue
            val value = item.optString("value")
            val path = item.optString("path", "/").ifBlank { "/" }
            val expires = when {
                item.has("expirationDate") -> item.optDouble("expirationDate", 0.0).toLong()
                item.has("expires") -> item.optLong("expires", 0L)
                else -> 0L
            }
            if (expires > 0L && expires <= now) continue
            result += CookieRecord(
                domain = domain,
                path = path,
                name = name,
                value = value,
                expiresAtSeconds = expires,
                secure = item.optBoolean("secure", false)
            )
        }
        return result.distinctBy { "${it.domain}|${it.path}|${it.name}" }
    }

    private fun parseCookieHeader(raw: String): List<CookieRecord> {
        val supported = listOf("youtube.com", "google.com")
        return raw.split(';').mapNotNull { token ->
            val separator = token.indexOf('=')
            if (separator <= 0) return@mapNotNull null
            val name = token.substring(0, separator).trim()
            val value = token.substring(separator + 1).trim()
            if (name.isBlank()) return@mapNotNull null
            CookieRecord(".youtube.com", "/", name, value, 0L, true)
        }.filter { record -> supported.any { record.domain.endsWith(it) } }
    }

    private fun normalizeDomain(raw: String): String? {
        val domain = raw.trim().lowercase().removePrefix("#HttpOnly_").trimStart('.')
        if (domain.isBlank()) return null
        val allowed = domain == "youtube.com" || domain.endsWith(".youtube.com") ||
            domain == "google.com" || domain.endsWith(".google.com") ||
            domain == "googlevideo.com" || domain.endsWith(".googlevideo.com")
        return if (allowed) ".$domain" else null
    }

    private fun persist(records: List<CookieRecord>) {
        val context = appContext ?: throw IllegalStateException("Cookie vault is not initialized")
        val json = JSONArray()
        records.forEach { cookie ->
            json.put(JSONObject().apply {
                put("domain", cookie.domain)
                put("path", cookie.path)
                put("name", cookie.name)
                put("value", cookie.value)
                put("expires", cookie.expiresAtSeconds)
                put("secure", cookie.secure)
            })
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(json.toString().toByteArray(StandardCharsets.UTF_8))
        val packed = ByteBuffer.allocate(4 + cipher.iv.size + encrypted.size)
            .putInt(cipher.iv.size)
            .put(cipher.iv)
            .put(encrypted)
            .array()
        val stored = Base64.encodeToString(packed, Base64.NO_WRAP)
        check(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(ENCRYPTED_VALUE, stored).commit()
        ) { "تعذر حفظ Cookies المشفرة" }
    }

    @Synchronized
    private fun loadRecords(): List<CookieRecord> {
        cachedRecords?.let { return it }
        val context = appContext ?: return emptyList()
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(ENCRYPTED_VALUE, null) ?: return emptyList()
        val loaded = runCatching {
            val packed = Base64.decode(stored, Base64.NO_WRAP)
            val buffer = ByteBuffer.wrap(packed)
            val ivLength = buffer.int
            require(ivLength in 12..16 && buffer.remaining() > ivLength)
            val iv = ByteArray(ivLength).also(buffer::get)
            val encrypted = ByteArray(buffer.remaining()).also(buffer::get)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            val json = JSONArray(String(cipher.doFinal(encrypted), StandardCharsets.UTF_8))
            val result = mutableListOf<CookieRecord>()
            for (index in 0 until json.length()) {
                val item = json.optJSONObject(index) ?: continue
                val domain = normalizeDomain(item.optString("domain")) ?: continue
                val name = item.optString("name").trim()
                if (name.isBlank()) continue
                result += CookieRecord(
                    domain, item.optString("path", "/"), name, item.optString("value"),
                    item.optLong("expires", 0L), item.optBoolean("secure", false)
                )
            }
            val now = System.currentTimeMillis() / 1000L
            result.filter { it.expiresAtSeconds <= 0L || it.expiresAtSeconds > now }
        }.getOrDefault(emptyList())
        cachedRecords = loaded
        return loaded
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }
}
