package com.ohassnmusa.ytdownload

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object CookieVault {
    private const val ALIAS = "YTDownloadCookieKey"
    private const val PREF_KEY = "encrypted_cookies"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }

    fun save(prefs: SharedPreferences, text: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val packed = cipher.iv + cipher.doFinal(text.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(PREF_KEY, Base64.encodeToString(packed, Base64.NO_WRAP)).apply()
    }

    private fun read(prefs: SharedPreferences): String? {
        val packedText = prefs.getString(PREF_KEY, null) ?: return null
        val packed = Base64.decode(packedText, Base64.NO_WRAP)
        require(packed.size > 12) { "Invalid encrypted cookies" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, packed.copyOfRange(0, 12)))
        return String(cipher.doFinal(packed.copyOfRange(12, packed.size)), Charsets.UTF_8)
    }

    fun readForExtractor(prefs: SharedPreferences): String? = read(prefs)

    fun hasCookies(prefs: SharedPreferences) = prefs.contains(PREF_KEY)
    fun clear(prefs: SharedPreferences) { prefs.edit().remove(PREF_KEY).apply() }

    fun temporaryFile(context: Context, prefs: SharedPreferences): File? {
        val value = read(prefs) ?: return null
        return File(context.cacheDir, "yt-cookies-${System.currentTimeMillis()}.txt").apply {
            writeText(value, Charsets.UTF_8)
        }
    }
}
