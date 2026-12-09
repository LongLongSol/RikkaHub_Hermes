package me.rerere.rikkahub.data.hermes.auth

import kotlinx.serialization.Serializable

/**
 * RFC 8252 浏览器 PKCE 授权拿到的 Hermes 令牌凭据（不含任何用户名/密码明文）。
 */
@Serializable
data class HermesPkceToken(
    val baseUrl: String,
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresAtEpochMs: Long? = null,
    val username: String? = null,
    val tokenType: String = "Bearer",
    val provider: String? = null,
    val userId: String? = null,
) {
    val isUsable: Boolean
        get() = baseUrl.isNotBlank() && accessToken.isNotBlank()

    fun isExpired(nowMs: Long = System.currentTimeMillis(), skewMs: Long = 30_000L): Boolean {
        val exp = expiresAtEpochMs ?: return false
        return nowMs + skewMs >= exp
    }

    override fun toString(): String =
        "HermesPkceToken(baseUrl=$baseUrl, provider=$provider, userId=$userId, username=$username, " +
            "hasRefresh=${!refreshToken.isNullOrBlank()}, expiresAtEpochMs=$expiresAtEpochMs, " +
            "accessToken=${accessToken.masked()})"

    private fun String.masked(): String = when {
        isEmpty() -> "<empty>"
        length <= 8 -> "***"
        else -> "${take(4)}***${takeLast(4)}"
    }
}

enum class HermesPkceErrorReason {
    INVALID_URL,
    BROWSER_UNAVAILABLE,
    USER_CANCELLED,
    CALLBACK_ERROR,
    STATE_MISMATCH,
    TIMEOUT,
    TOKEN_EXCHANGE_FAILED,
    REFRESH_FAILED,
    NETWORK_ERROR,
}

sealed interface HermesPkceAuthResult {
    data class Success(val token: HermesPkceToken) : HermesPkceAuthResult

    data class Failure(
        val reason: HermesPkceErrorReason,
        val message: String,
        val detail: String? = null,
    ) : HermesPkceAuthResult
}

/**
 * 单一真相源的响应式认证快照：由 [HermesPkceTokenStore] 维护并在进程启动时从加密磁盘恢复。
 * 引导页、网络设置页与会话同步统一订阅或读取该快照。
 */
data class HermesAuthSessionSnapshot(
    val activeProviderId: String? = null,
    val tokensByProviderId: Map<String, HermesPkceToken> = emptyMap(),
    val version: Long = 0L,
) {
    fun tokenFor(providerId: String?): HermesPkceToken? =
        providerId?.let(tokensByProviderId::get)
            ?: activeProviderId?.let(tokensByProviderId::get)
            ?: tokensByProviderId.values.firstOrNull()
}

/**
 * 归一化后的 Hermes 网关登录态（供网络设置页状态卡与引导判定统一读取）。
 */
data class HermesResolvedAuthStatus(
    val isLoggedIn: Boolean,
    val isLegacyFallback: Boolean,
    val providerId: String?,
    val baseUrl: String,
    val displayIdentity: String?,
    val expiresAtEpochMs: Long?,
    val isExpired: Boolean,
    val hasRefreshToken: Boolean,
)

/**
 * 引导页登录按钮内嵌分段进度条的阶段枚举。
 */
enum class HermesOnboardingProgress(val fraction: Float, val statusLabel: String) {
    HANDSHAKING(0.32f, "握手中"),
    SYNCING_MODELS(0.64f, "同步模型"),
    SYNCING_SESSIONS(0.88f, "同步会话"),
    READY(1.00f, "就绪"),
}
