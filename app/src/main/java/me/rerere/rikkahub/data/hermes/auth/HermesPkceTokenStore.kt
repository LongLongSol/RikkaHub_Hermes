package me.rerere.rikkahub.data.hermes.auth

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hermes PKCE 令牌的本地加密存储（Android Keystore AES-256-GCM + MODE_PRIVATE SharedPreferences）。
 * 与旧账密仓库隔离，仅保存 `access_token` / `refresh_token` / `expires_at` 元信息，绝不保存密码。
 */
class HermesPkceTokenStore private constructor(
    private val prefs: SharedPreferences,
    private val keyProvider: () -> SecretKey,
    private val random: SecureRandom = SecureRandom(),
) {
    private val lock = Any()

    fun save(providerId: String, token: HermesPkceToken) {
        synchronized(lock) {
            val encoded = encryptJson(token)
            prefs.edit().putString(tokenKey(providerId), encoded).commit()
        }
        _version.update { it + 1L }
    }

    fun load(providerId: String): HermesPkceToken? = synchronized(lock) {
        val raw = prefs.getString(tokenKey(providerId), null) ?: return null
        decryptJson(raw)
            .onFailure {
                runCatching {
                    Log.w(TAG, "Failed to decrypt PKCE token for $providerId, clearing entry", it)
                }
                prefs.edit().remove(tokenKey(providerId)).commit()
            }
            .getOrNull()
            ?.takeIf { it.isUsable }
    }

    fun hasToken(providerId: String): Boolean = load(providerId) != null

    fun clear(providerId: String) {
        synchronized(lock) {
            prefs.edit().remove(tokenKey(providerId)).commit()
        }
        _version.update { it + 1L }
    }

    fun clearAll() {
        synchronized(lock) {
            prefs.edit().clear().commit()
        }
        _version.update { it + 1L }
    }

    private fun encryptJson(token: HermesPkceToken): String {
        val plaintext = json.encodeToString(HermesPkceToken.serializer(), token).toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val key = keyProvider()
        val isAndroidKeyStore = key.encoded == null
        if (isAndroidKeyStore) {
            cipher.init(Cipher.ENCRYPT_MODE, key)
        } else {
            val iv = ByteArray(IV_LENGTH_BYTES).also(random::nextBytes)
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        }
        val iv = cipher.iv
        require(iv.size in 1..255) { "Unexpected GCM IV size: ${iv.size}" }
        val encrypted = cipher.doFinal(plaintext)
        val payload = ByteArray(2 + iv.size + encrypted.size).apply {
            this[0] = FORMAT_VERSION
            this[1] = iv.size.toByte()
            iv.copyInto(this, destinationOffset = 2)
            encrypted.copyInto(this, destinationOffset = 2 + iv.size)
        }
        return Base64.getEncoder().encodeToString(payload)
    }

    private fun decryptJson(encoded: String): Result<HermesPkceToken> = runCatching {
        val ciphertext = Base64.getDecoder().decode(encoded)
        require(ciphertext.size > 2 && ciphertext[0] == FORMAT_VERSION) { "Invalid encrypted payload header" }
        val ivLen = ciphertext[1].toInt() and 0xFF
        require(ivLen in 8..32 && ciphertext.size > 2 + ivLen + 16) { "Invalid encrypted payload length" }
        val iv = ciphertext.copyOfRange(2, 2 + ivLen)
        val encrypted = ciphertext.copyOfRange(2 + ivLen, ciphertext.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(GCM_TAG_BITS, iv))
        val plaintext = cipher.doFinal(encrypted).toString(Charsets.UTF_8)
        json.decodeFromString(HermesPkceToken.serializer(), plaintext)
    }

    companion object {
        private const val TAG = "HermesPkceTokenStore"
        private const val PREFS_NAME = "hermes_pkce_tokens_v1"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "rikkahub_hermes_pkce_aes_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT_VERSION: Byte = 1
        private const val IV_LENGTH_BYTES = 12
        private const val GCM_TAG_BITS = 128

        private val json = Json { ignoreUnknownKeys = true }
        private val _version = MutableStateFlow(0L)
        val version: StateFlow<Long> = _version.asStateFlow()

        @Volatile
        private var instance: HermesPkceTokenStore? = null

        private fun tokenKey(providerId: String): String = "pkce:$providerId"

        fun forContext(context: Context): HermesPkceTokenStore =
            instance ?: synchronized(this) {
                instance ?: HermesPkceTokenStore(
                    prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
                    keyProvider = ::getOrCreateKeyStoreKey,
                ).also { instance = it }
            }

        private fun getOrCreateKeyStoreKey(): SecretKey {
            val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            generator.init(spec)
            return generator.generateKey()
        }
    }
}
