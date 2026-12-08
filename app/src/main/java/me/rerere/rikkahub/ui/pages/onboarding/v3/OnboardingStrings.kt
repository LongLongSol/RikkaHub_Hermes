package me.rerere.rikkahub.ui.pages.onboarding.v3

import me.rerere.rikkahub.data.hermes.HermesConnectResult

internal object OnboardingStrings {
    const val BRAND_CODE = "HERMES // GATEWAY"
    const val BRAND_SUBTITLE = "客户端接入引导"

    const val SKIP_INTRO = "跳过"

    const val STEP_ONE_INDEX = "01"
    const val STEP_ONE_TAG = "网关定位"
    const val STEP_ONE_TITLE = "连接 Hermes 网关"
    const val STEP_ONE_SUBTITLE = "输入你部署的 Hermes 服务器地址，建立客户端接入通道。"
    const val SERVER_URL_LABEL = "服务器地址"
    const val SERVER_URL_PLACEHOLDER = "https://hermes.example.com"
    const val SERVER_URL_HINT = "支持 http:// 或 https://，可附带端口号"
    const val SERVER_URL_READY = "地址格式有效"
    const val ACTION_NEXT = "下一步"

    const val STEP_TWO_INDEX = "02"
    const val STEP_TWO_TAG = "身份核验"
    const val STEP_TWO_TITLE = "验证接入凭证"
    const val STEP_TWO_SUBTITLE = "输入该 Hermes 实例的账户信息，凭证仅在本地加密保存。"
    const val TARGET_GATEWAY_LABEL = "目标网关"
    const val USERNAME_LABEL = "用户名"
    const val USERNAME_PLACEHOLDER = "输入账户名"
    const val PASSWORD_LABEL = "密码"
    const val PASSWORD_PLACEHOLDER = "输入账户密码"
    const val ACTION_BACK = "返回上一屏"
    const val ACTION_CONNECT = "连接"
    const val ACTION_RETRY = "重试连接"
    const val ACTION_CONNECTING = "正在连接"
    const val ACTION_EDIT_URL = "修改地址"

    const val TOGGLE_PASSWORD_SHOW = "显示密码"
    const val TOGGLE_PASSWORD_HIDE = "隐藏密码"
    const val CLEAR_INPUT = "清空输入"

    const val VALIDATION_URL_EMPTY = "请输入服务器地址"
    const val VALIDATION_URL_WHITESPACE = "地址中不能包含空格或换行"
    const val VALIDATION_URL_BRACKETS = "地址中包含多余的括号字符"
    const val VALIDATION_URL_MISSING_SCHEME = "请以 http:// 或 https:// 开头"
    const val VALIDATION_URL_UNSUPPORTED_SCHEME = "仅支持 http:// 或 https:// 协议"
    const val VALIDATION_URL_INVALID = "无法解析该地址，请检查主机名与端口"

    const val VALIDATION_USERNAME_EMPTY = "请输入用户名"
    const val VALIDATION_PASSWORD_EMPTY = "请输入密码"

    val CONNECTING_PHASES = listOf(
        "建立网关连接",
        "校验账户凭证",
        "同步模型目录",
    )

    const val SUCCESS_TITLE = "网关已接入"
    const val SUCCESS_ENTERING = "正在进入工作台"

    const val STAGE_STATUS_IDLE = "等待配置"
    const val STAGE_STATUS_CREDENTIALS = "等待核验"
    const val STAGE_STATUS_CONNECTING = "握手中"
    const val STAGE_STATUS_ERROR = "接入中止"
    const val STAGE_STATUS_READY = "通道就绪"

    fun successSubtitle(username: String): String {
        val clean = username.trim()
        return if (clean.isNotEmpty()) {
            "当前身份：$clean"
        } else {
            SUCCESS_ENTERING
        }
    }

    fun failureTitle(reason: HermesConnectResult.Reason): String = when (reason) {
        HermesConnectResult.Reason.INVALID_URL -> "服务器地址不合法"
        HermesConnectResult.Reason.UNREACHABLE -> "无法连接到服务器"
        HermesConnectResult.Reason.BAD_CREDENTIALS -> "用户名或密码错误"
        HermesConnectResult.Reason.SERVER_ERROR -> "服务端返回异常"
        HermesConnectResult.Reason.UNKNOWN -> "连接失败"
    }

    fun failureGuidance(reason: HermesConnectResult.Reason): String = when (reason) {
        HermesConnectResult.Reason.INVALID_URL -> "请返回上一屏检查协议头、主机名或端口格式。"
        HermesConnectResult.Reason.UNREACHABLE -> "请确认地址无误、Hermes 服务在线且当前网络可达。"
        HermesConnectResult.Reason.BAD_CREDENTIALS -> "请核对用户名与密码，注意大小写后再试。"
        HermesConnectResult.Reason.SERVER_ERROR -> "网关已响应但未能完成登录，请稍后重试或查看服务日志。"
        HermesConnectResult.Reason.UNKNOWN -> "发生未预期的连接错误，请检查网络环境后重试。"
    }
}
