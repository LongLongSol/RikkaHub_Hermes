package me.rerere.rikkahub.ui.pages.hermes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.ai.provider.providers.hermes.HermesSessionSummary
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AlertCircle
import me.rerere.hugeicons.stroke.Cancel01

internal enum class HermesErrorAction {
    RETRY,
    OPEN_SETTINGS,
    NONE,
}

internal data class HermesErrorInfo(
    val title: String,
    val detail: String,
    val raw: String?,
    val action: HermesErrorAction,
)

internal fun classifyHermesError(rawMessage: String?): HermesErrorInfo {
    val raw = rawMessage?.trim().orEmpty()
    val lower = raw.lowercase()
    return when {
        raw.isEmpty() -> HermesErrorInfo(
            title = "Hermes 请求失败",
            detail = "发生未知错误，请稍后重试。",
            raw = null,
            action = HermesErrorAction.RETRY,
        )
        "登录凭据已失效" in raw || "invalid_grant" in lower || "session_expired" in lower ||
            "需要重新登录" in raw || "请重新点击「连接 / 登录」" in raw -> HermesErrorInfo(
            title = "需要重新登录",
            detail = "登录凭据已失效或已被服务端撤销，请前往提供商设置重新点击「连接 / 登录」完成网页登录。",
            raw = raw,
            action = HermesErrorAction.OPEN_SETTINGS,
        )
        "http 401" in lower || "unauthorized" in lower || "invalid_or_expired_session" in lower || "认证" in raw -> {
            if ("代理" in raw || "407" in lower) {
                HermesErrorInfo(
                    title = "代理认证失败",
                    detail = "HTTP/SOCKS 代理拒绝了当前凭据，请前往设置检查代理用户名与密码。",
                    raw = raw,
                    action = HermesErrorAction.OPEN_SETTINGS,
                )
            } else {
                HermesErrorInfo(
                    title = "认证已失效",
                    detail = "登录凭据无效或已被撤销，请前往提供商设置重新点击「连接 / 登录」。",
                    raw = raw,
                    action = HermesErrorAction.OPEN_SETTINGS,
                )
            }
        }
        "http 403" in lower || "forbidden" in lower -> HermesErrorInfo(
            title = "无访问权限",
            detail = "当前凭证没有访问此 Hermes 网关的权限，请检查账号或 Token 配置。",
            raw = raw,
            action = HermesErrorAction.OPEN_SETTINGS,
        )
        "http 407" in lower || "proxy" in lower || "代理认证" in raw || "代理不可达" in raw || "代理连接" in raw -> HermesErrorInfo(
            title = "代理连接失败",
            detail = "无法通过当前网络代理访问 Hermes 网关，请检查代理地址与凭据。",
            raw = raw,
            action = HermesErrorAction.OPEN_SETTINGS,
        )
        "ssl" in lower || "handshake" in lower || "cert" in lower || "tls" in lower || "x509" in lower -> HermesErrorInfo(
            title = "HTTPS 证书校验失败",
            detail = "系统无法信任此 Hermes 网关的证书，请核对地址或系统证书配置。",
            raw = raw,
            action = HermesErrorAction.OPEN_SETTINGS,
        )
        "4023" in lower || "活动会话" in raw -> HermesErrorInfo(
            title = "无法删除活动会话",
            detail = "该会话正在运行中，请先停止或等待本轮完成后再删除。",
            raw = raw,
            action = HermesErrorAction.NONE,
        )
        "25 mb" in lower || "格式不受支持" in raw || "附件" in raw || "图片" in raw -> HermesErrorInfo(
            title = "附件处理失败",
            detail = raw,
            raw = null,
            action = HermesErrorAction.NONE,
        )
        "failed to connect" in lower || "connection refused" in lower || "unable to resolve host" in lower ||
            "unknownhost" in lower || "econnrefused" in lower || "enetunreach" in lower ||
            "timeout" in lower || "timed out" in lower || "超时" in raw || "连接失败" in raw ||
            "连接 Hermes 网关失败" in raw || "连接已断开" in raw -> HermesErrorInfo(
            title = "无法连接 Hermes 网关",
            detail = "请确认网关正在运行、服务器地址正确且当前网络与代理可达。",
            raw = raw,
            action = HermesErrorAction.RETRY,
        )
        else -> HermesErrorInfo(
            title = "Hermes 请求出错",
            detail = raw,
            raw = null,
            action = HermesErrorAction.RETRY,
        )
    }
}

internal fun filterHermesSessions(
    rows: List<HermesSessionSummary>,
    query: String,
): List<HermesSessionSummary> {
    val needle = query.trim()
    if (needle.isEmpty()) return rows
    return rows.filter { row ->
        row.title.contains(needle, ignoreCase = true) ||
            row.preview.contains(needle, ignoreCase = true) ||
            row.id.contains(needle, ignoreCase = true)
    }
}

@Composable
internal fun HermesErrorBanner(
    rawMessage: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val info = remember(rawMessage) { classifyHermesError(rawMessage) }
    var showRaw by remember(rawMessage) { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = HugeIcons.AlertCircle,
                    contentDescription = null,
                    modifier = Modifier.padding(top = 2.dp).size(18.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = info.title,
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = info.detail,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (onDismiss != null) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Cancel01,
                            contentDescription = "关闭错误提示",
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            if (showRaw && !info.raw.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = info.raw,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }

            val hasPrimaryAction = (info.action == HermesErrorAction.RETRY && onRetry != null) ||
                (info.action == HermesErrorAction.OPEN_SETTINGS && onOpenSettings != null)
            val hasSecondaryRetry = info.action == HermesErrorAction.OPEN_SETTINGS && onRetry != null
            val hasRawDetail = !info.raw.isNullOrBlank() && info.raw != info.detail

            if (hasPrimaryAction || hasSecondaryRetry || hasRawDetail) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (info.action == HermesErrorAction.OPEN_SETTINGS && onOpenSettings != null) {
                        val settingsLabel = if (info.title == "认证已失效" || info.title == "无访问权限" || info.title == "需要重新登录") "去登录" else "去设置"
                        FilledTonalButton(onClick = onOpenSettings) {
                            Text(settingsLabel)
                        }
                    } else if (info.action == HermesErrorAction.RETRY && onRetry != null) {
                        FilledTonalButton(onClick = onRetry) {
                            Text("重试")
                        }
                    }
                    if (hasSecondaryRetry && onRetry != null) {
                        TextButton(onClick = onRetry) {
                            Text("重试")
                        }
                    }
                    if (hasRawDetail) {
                        TextButton(onClick = { showRaw = !showRaw }) {
                            Text(if (showRaw) "收起详情" else "技术详情")
                        }
                    }
                }
            }
        }
    }
}
