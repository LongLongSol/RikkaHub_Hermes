package me.rerere.rikkahub.ui.pages.onboarding.v3

import me.rerere.rikkahub.data.hermes.HermesConnectResult
import me.rerere.rikkahub.data.hermes.auth.HermesOnboardingProgress
import me.rerere.rikkahub.data.hermes.auth.HermesPkceErrorReason

internal object OnboardingStrings {
    const val BRAND_CODE = "HERMES // GATEWAY"
    const val BRAND_SUBTITLE = "客户端接入引导"

    const val PAGE_TITLE = "接入 Hermes 网关"
    const val PAGE_SUBTITLE = "输入网关地址并授权凭据，即可接入工作台。"

    const val GATEWAY_URL_LABEL = "目标网关"
    const val GATEWAY_URL_PLACEHOLDER = "https://hermes.example.com"
    const val CLEAR_INPUT = "清空输入"

    const val CREDENTIAL_LABEL = "登录凭据"
    const val STAGE_STATUS_CONNECTING = "握手中"
    const val CREDENTIAL_FETCH = "点击获取登录凭据"
    const val CREDENTIAL_WAITING = "等待登录授权…"
    const val CREDENTIAL_CANCEL = "取消"
    const val CREDENTIAL_VERIFIED = "登录凭据已验证"
    const val CREDENTIAL_OPEN_IN_BROWSER = "用系统浏览器打开"

    const val WEBVIEW_AUTH_TITLE = "网关登录"
    const val WEBVIEW_AUTH_EXCHANGING = "正在验证登录凭据…"
    const val WEBVIEW_AUTH_CLOSE = "关闭"
    const val WEBVIEW_AUTH_RELOAD = "刷新"
    const val WEBVIEW_AUTH_RETRY = "重试"
    const val WEBVIEW_AUTH_CONNECTIONS_PREFIX = "连接"
    const val WEBVIEW_AUTH_LOOPBACK_PREFIX = "回环监听"

    const val ACTION_LOGIN = "登录"
    const val ACTION_RETRY_LOGIN = "重试登录"

    const val VALIDATION_URL_EMPTY = "请填网关地址"
    const val VALIDATION_URL_WHITESPACE = "不能含空格"
    const val VALIDATION_URL_BRACKETS = "含非法括号"
    const val VALIDATION_URL_MISSING_SCHEME = "需 http:// 或 https://"
    const val VALIDATION_URL_UNSUPPORTED_SCHEME = "仅支持 http:// 或 https://"
    const val VALIDATION_URL_INVALID = "地址格式无效"

    const val ERROR_NO_BROWSER_CALLBACK_TITLE = "未收到浏览器授权回调"
    const val ERROR_NO_BROWSER_CALLBACK_GUIDANCE =
        "浏览器未跳转回应用（服务端可能未配置交互式登录提供方，或你已主动取消授权），请检查服务端配置后重试。"

    fun handshakeStageLabel(stage: HermesOnboardingProgress): String = when (stage) {
        HermesOnboardingProgress.HANDSHAKING -> "连接网关"
        HermesOnboardingProgress.SYNCING_MODELS -> "加载模型"
        HermesOnboardingProgress.SYNCING_SESSIONS -> "准备会话"
        HermesOnboardingProgress.READY -> "连接就绪"
    }

    fun pkceFailureTitle(reason: HermesPkceErrorReason): String = when (reason) {
        HermesPkceErrorReason.INVALID_URL -> "目标网关地址不合法"
        HermesPkceErrorReason.BROWSER_UNAVAILABLE -> "无法打开系统浏览器"
        HermesPkceErrorReason.USER_CANCELLED -> ERROR_NO_BROWSER_CALLBACK_TITLE
        HermesPkceErrorReason.CALLBACK_ERROR -> "浏览器授权未完成"
        HermesPkceErrorReason.STATE_MISMATCH -> "授权状态校验失败"
        HermesPkceErrorReason.TIMEOUT -> "浏览器授权超时"
        HermesPkceErrorReason.TOKEN_EXCHANGE_FAILED -> "获取登录凭据失败"
        HermesPkceErrorReason.REFRESH_FAILED -> "登录凭据已失效"
        HermesPkceErrorReason.NETWORK_ERROR -> "无法连接到目标网关"
    }

    fun connectFailureTitle(reason: HermesConnectResult.Reason): String = when (reason) {
        HermesConnectResult.Reason.INVALID_URL -> "目标网关地址不合法"
        HermesConnectResult.Reason.UNREACHABLE -> "无法连接到目标网关"
        HermesConnectResult.Reason.BAD_CREDENTIALS -> "登录凭据无效或已过期"
        HermesConnectResult.Reason.SERVER_ERROR -> "服务端返回异常"
        HermesConnectResult.Reason.UNKNOWN -> "连接失败"
    }

    fun connectFailureGuidance(reason: HermesConnectResult.Reason): String = when (reason) {
        HermesConnectResult.Reason.INVALID_URL -> "请检查协议头、主机名或端口格式。"
        HermesConnectResult.Reason.UNREACHABLE -> "请确认网关地址无误、Hermes 服务在线且当前网络可达。"
        HermesConnectResult.Reason.BAD_CREDENTIALS -> "服务端拒绝了当前访问令牌，请重新获取登录凭据后再登录。"
        HermesConnectResult.Reason.SERVER_ERROR -> "网关已响应但未能完成初始化，请稍后重试或查看服务日志。"
        HermesConnectResult.Reason.UNKNOWN -> "发生未预期的连接错误，请检查网络环境后重试。"
    }
}
