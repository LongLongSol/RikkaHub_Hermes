package me.rerere.rikkahub.data.hermes.auth

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hermes PKCE 登录态与令牌的**单一真相源**（Android Keystore AES-256-GCM + MODE_PRIVATE SharedPreferences）：
 * - 存储文件：`hermes_pkce_tokens_v1`（`Context.MODE_PRIVATE`）
 * - Key 约定：活跃网关 ID 存于 `active_provider_id`，各网关加密令牌存于 `pkce:<providerId>`
 * - 密钥：Android Keystore 对称密钥 `rikkahub_hermes_pkce_aes_v1`（AES-256-GCM，12B IV + 128-bit Tag）
 * - 进程重启恢复：构造单例时立即执行 [hydrateFromDisk] 从加密磁盘恢复全部有效令牌到 [sessionState]
 * - 实时通知：任意写入/刷新/登出都会同步更新 [sessionState] 与 [version]，UI 通过 `collectAsStateWithLifecycle` 即时感知
 */
class HermesPkceTokenStore private constructor(
    private val prefs: SharedPreferences,
    private val keyProvider: () -> SecretKey,
    private val random: SecureRandom = SecureRandom(),
) {
    private val lock = Any()
    private val _sessionState = MutableStateFlow(HermesAuthSessionSnapshot())
    val sessionState: StateFlow<HermesAuthSessionSnapshot> = _sessionState.asStateFlow()

    init {
        hydrateFromDisk()
    }

    private fun hydrateFromDisk() {
        synchronized(lock) {
            val allEntries = prefs.all
            val restored = LinkedHashMap<String, HermesPkceToken>()
            val invalidKeys = ArrayList<String>()

            for ((key, value) in allEntries) {
                if (!key.startsWith(TOKEN_KEY_PREFIX)) continue
                val providerId = key.removePrefix(TOKEN_KEY_PREFIX)
                val encoded = value as? String
                if (providerId.isBlank() || encoded.isNullOrBlank()) {
                    invalidKeys.add(key)
                    continue
                }
                val parsed = decryptJson(encoded)
                    .onFailure {
                        runCatching {
                            Log.w(TAG, "Failed to decrypt PKCE token for $providerId during hydrate, clearing", it)
                        }
                    }
                    .getOrNull()
                    ?.takeIf { it.isUsable }
                if (parsed != null) {
                    restored[providerId] = parsed
                } else {
                    invalidKeys.add(key)
                }
            }

            if (invalidKeys.isNotEmpty()) {
                val editor = prefs.edit()
                invalidKeys.forEach(editor::remove)
                editor.commit()
            }

            val savedActive = prefs.getString(KEY_ACTIVE_PROVIDER_ID, null)
                ?.takeIf { it in restored }
                ?: restored.keys.firstOrNull()

            _sessionState.value = HermesAuthSessionSnapshot(
                activeProviderId = savedActive,
                tokensByProviderId = restored.toMap(),
                version = _version.value,
            )
        }
    }

    fun save(providerId: String, token: HermesPkceToken) {
        val nextVersion: Long
        synchronized(lock) {
            val encoded = encryptJson(token)
            prefs.edit()
                .putString(tokenKey(providerId), encoded)
                .putString(KEY_ACTIVE_PROVIDER_ID, providerId)
                .commit()

            nextVersion = _version.value + 1L
            val updatedMap = _sessionState.value.tokensByProviderId.toMutableMap().apply {
                put(providerId, token)
            }
            _sessionState.value = HermesAuthSessionSnapshot(
                activeProviderId = providerId,
                tokensByProviderId = updatedMap.toMap(),
                version = nextVersion,
            )
        }
        _version.value = nextVersion
    }

    fun load(providerId: String): HermesPkceToken? = synchronized(lock) {
        _sessionState.value.tokensByProviderId[providerId]?.takeIf { it.isUsable }
    }

    fun loadActive(): Pair<String, HermesPkceToken>? = synchronized(lock) {
        val snap = _sessionState.value
        val activeId = snap.activeProviderId ?: snap.tokensByProviderId.keys.firstOrNull() ?: return null
        val token = snap.tokensByProviderId[activeId]?.takeIf { it.isUsable } ?: return null
        activeId to token
    }

    fun hasToken(providerId: String): Boolean = load(providerId) != null

    fun hasAnyToken(): Boolean = synchronized(lock) {
        _sessionState.value.tokensByProviderId.isNotEmpty()
    }

    fun clear(providerId: String) {
        val nextVersion: Long
        synchronized(lock) {
            val updatedMap = _sessionState.value.tokensByProviderId.toMutableMap().apply {
                remove(providerId)
            }
            val nextActive = _sessionState.value.activeProviderId
                ?.takeIf { it != providerId && it in updatedMap }
                ?: updatedMap.keys.firstOrNull()

            val editor = prefs.edit().remove(tokenKey(providerId))
            if (nextActive != null) {
                editor.putString(KEY_ACTIVE_PROVIDER_ID, nextActive)
            } else {
                editor.remove(KEY_ACTIVE_PROVIDER_ID)
            }
            editor.commit()

            nextVersion = _version.value + 1L
            _sessionState.value = HermesAuthSessionSnapshot(
                activeProviderId = nextActive,
                tokensByProviderId = updatedMap.toMap(),
                version = nextVersion,
            )
        }
        _version.value = nextVersion
    }

    fun clearAll() {
        val nextVersion: Long
        synchronized(lock) {
            prefs.edit().clear().commit()
            nextVersion = _version.value + 1L
            _sessionState.value = HermesAuthSessionSnapshot(
                activeProviderId = null,
                tokensByProviderId = emptyMap(),
                version = nextVersion,
            )
        }
        _version.value = nextVersion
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
        internal const val PREFS_NAME = "hermes_pkce_tokens_v1"
        internal const val KEY_ACTIVE_PROVIDER_ID = "active_provider_id"
        internal const val TOKEN_KEY_PREFIX = "pkce:"
        internal const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        internal const val KEY_ALIAS = "rikkahub_hermes_pkce_aes_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT_VERSION: Byte = 1
        private const val IV_LENGTH_BYTES = 12
        private const val GCM_TAG_BITS = 128

        private val json = Json { ignoreUnknownKeys = true }
        private val _version = MutableStateFlow(0L)
        val version: StateFlow<Long> = _version.asStateFlow()

        @Volatile
        private var instance: HermesPkceTokenStore? = null

        private fun tokenKey(providerId: String): String = "$TOKEN_KEY_PREFIX$providerId"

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
