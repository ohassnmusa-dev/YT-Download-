package com.ohassnmusa.ytdownload

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores imported Netscape-format YouTube cookies encrypted with an Android Keystore AES key.
 *
 * The clear-text cookie file is read only for the duration of import. It is never written to
 * disk, logs, backups, or the APK. Cookies are returned only to matching YouTube hosts/paths.
 */
internal object YouTubeCookieStore {
    private const val PREFS = "youtube_cookie_vault"
    private const val PREF_IV = "iv"
    private const val PREF_CIPHER = "ciphertext"
    private const val KEY_ALIAS = "yt_download_youtube_cookie_key_v1"
    private const val MAX_IMPORT_BYTES = 2 * 1024 * 1024

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cachedNetscapeText: String? = null

    @Volatile
    private var cacheLoaded = false

    data class ImportResult(val cookieCount: Int)

    val cookieJar: CookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            // Keep the user's imported session as the single source of truth. Do not persist
            // response cookies separately or silently mutate the encrypted import.
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> = cookiesFor(url)
    }

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    fun hasCookies(context: Context? = appContext): Boolean {
        val safeContext = context?.applicationContext ?: return false
        val prefs = safeContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.contains(PREF_CIPHER) && prefs.contains(PREF_IV)
    }

    fun cookieCount(): Int {
        val raw = getDecryptedText() ?: return 0
        return parseNetscapeCookies(raw).size
    }

    @Synchronized
    fun importNetscapeFile(context: Context, contents: String): ImportResult {
        require(contents.toByteArray(StandardCharsets.UTF_8).size <= MAX_IMPORT_BYTES) {
            "Cookie file is too large (maximum 2 MB)"
        }
        val canonical = canonicalize(contents)
        val count = parseNetscapeCookies(canonical).size
        require(count > 0) {
            "No valid YouTube cookies found. Choose a Netscape cookies.txt file exported for youtube.com."
        }

        val bytes = canonical.toByteArray(StandardCharsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(bytes)

        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.edit()
            .putString(PREF_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString(PREF_CIPHER, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .commit()
        require(saved) { "Could not save the encrypted cookie session" }

        appContext = context.applicationContext
        cachedNetscapeText = canonical
        cacheLoaded = true
        return ImportResult(count)
    }

    @Synchronized
    fun clear(context: Context? = appContext) {
        val safeContext = context?.applicationContext ?: return
        safeContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().clear().commit()
        cachedNetscapeText = null
        cacheLoaded = true
        runCatching {
            val keyStore = KeyStore.getInstance("AndroidKeyStore")
            keyStore.load(null)
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
        }
    }

    fun cookieHeaderFor(rawUrl: String): String? {
        val url = rawUrl.toHttpUrlOrNull() ?: return null
        return cookiesFor(url).takeIf { it.isNotEmpty() }
            ?.joinToString("; ") { "${it.name}=${it.value}" }
    }

    private fun cookiesFor(url: HttpUrl): List<Cookie> {
        if (!isYouTubeHost(url.host)) return emptyList()
        val raw = getDecryptedText() ?: return emptyList()
        return parseNetscapeCookies(raw).filter { it.matches(url) }
    }

    private fun isYouTubeHost(host: String): Boolean =
        host == "youtube.com" || host.endsWith(".youtube.com") ||
            host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com")

    private fun getDecryptedText(): String? {
        if (cacheLoaded) return cachedNetscapeText
        synchronized(this) {
            if (cacheLoaded) return cachedNetscapeText
            val context = appContext ?: return null
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val ivText = prefs.getString(PREF_IV, null)
            val cipherText = prefs.getString(PREF_CIPHER, null)
            if (ivText.isNullOrBlank() || cipherText.isNullOrBlank()) {
                cachedNetscapeText = null
                cacheLoaded = true
                return null
            }
            val decrypted = runCatching {
                val iv = Base64.decode(ivText, Base64.NO_WRAP)
                val encrypted = Base64.decode(cipherText, Base64.NO_WRAP)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
                String(cipher.doFinal(encrypted), StandardCharsets.UTF_8)
            }.getOrNull()
            cachedNetscapeText = decrypted
            cacheLoaded = true
            return decrypted
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore")
        keyStore.load(null)
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    /**
     * Accept only YouTube-domain entries. Browser exports often contain cookies for many unrelated
     * sites; those entries are deliberately discarded rather than stored in this app.
     */
    private fun canonicalize(contents: String): String {
        val lines = contents.replace("\r", "").lineSequence().map { it.trimEnd() }
        val accepted = mutableListOf<String>()
        for (line in lines) {
            if (line.isBlank()) continue
            if (line.startsWith("#") && !line.startsWith("#HttpOnly_")) continue
            val httpOnly = line.startsWith("#HttpOnly_")
            val body = if (httpOnly) line.removePrefix("#HttpOnly_") else line
            val fields = body.split('\t')
            if (fields.size < 7) continue
            val domain = fields[0].trim().lowercase()
            if (!isAllowedCookieDomain(domain)) continue
            val name = fields[5].trim()
            if (name.isBlank()) continue
            val value = fields.drop(6).joinToString("\t")
            val safeFields = listOf(
                domain,
                if (fields[1].equals("TRUE", true)) "TRUE" else "FALSE",
                fields[2].ifBlank { "/" },
                if (fields[3].equals("TRUE", true)) "TRUE" else "FALSE",
                fields[4].toLongOrNull()?.coerceAtLeast(0L)?.toString() ?: "0",
                name,
                value
            )
            accepted += (if (httpOnly) "#HttpOnly_" else "") + safeFields.joinToString("\t")
        }

        // Also accept a single Cookie request-header value, while still restricting it to YouTube.
        if (accepted.isEmpty()) {
            val rawHeader = contents.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.contains('=') && it.contains(';') && !it.startsWith("#") }
            if (rawHeader != null) {
                rawHeader.split(';').map { it.trim() }.filter { it.contains('=') }.forEach { pair ->
                    val name = pair.substringBefore('=').trim()
                    val value = pair.substringAfter('=', "").trim()
                    if (name.isNotBlank()) {
                        accepted += listOf(".youtube.com", "TRUE", "/", "TRUE", "0", name, value)
                            .joinToString("\t")
                    }
                }
            }
        }
        return accepted.joinToString("\n")
    }

    private fun isAllowedCookieDomain(domain: String): Boolean {
        val clean = domain.removePrefix(".")
        return clean == "youtube.com" || clean.endsWith(".youtube.com") ||
            clean == "youtube-nocookie.com" || clean.endsWith(".youtube-nocookie.com")
    }

    private fun parseNetscapeCookies(contents: String): List<Cookie> {
        val nowSeconds = System.currentTimeMillis() / 1000L
        val cookies = mutableListOf<Cookie>()
        for (line in contents.lineSequence()) {
            if (line.isBlank()) continue
            val httpOnly = line.startsWith("#HttpOnly_")
            val body = if (httpOnly) line.removePrefix("#HttpOnly_") else line
            val fields = body.split('\t')
            if (fields.size < 7) continue

            val domainField = fields[0].trim().lowercase()
            if (!isAllowedCookieDomain(domainField)) continue
            val domain = domainField.removePrefix(".")
            val includeSubdomains = fields[1].equals("TRUE", true) || domainField.startsWith(".")
            val path = fields[2].ifBlank { "/" }
            val secure = fields[3].equals("TRUE", true)
            val expiry = fields[4].toLongOrNull() ?: 0L
            if (expiry > 0L && expiry <= nowSeconds) continue
            val name = fields[5].trim()
            if (name.isBlank()) continue
            val value = fields.drop(6).joinToString("\t")

            val cookie = runCatching {
                Cookie.Builder()
                    .name(name)
                    .value(value)
                    .apply {
                        if (includeSubdomains) domain(domain) else hostOnlyDomain(domain)
                    }
                    .path(path)
                    .apply {
                        if (secure) secure()
                        if (httpOnly) httpOnly()
                        if (expiry > 0L) expiresAt(expiry.coerceAtMost(253402300799L) * 1000L)
                    }
                    .build()
            }.getOrNull()
            if (cookie != null) cookies += cookie
        }
        return cookies.distinctBy { "${it.name}|${it.domain}|${it.path}" }
    }
}
