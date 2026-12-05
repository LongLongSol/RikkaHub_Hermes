package me.rerere.rikkahub.ui.pages.hermes

import me.rerere.ai.provider.providers.hermes.HermesAuthClient
import me.rerere.ai.provider.providers.hermes.HermesAuthCredential
import me.rerere.ai.provider.providers.hermes.HermesAuthMethod
import me.rerere.ai.provider.providers.hermes.HermesProfileSummary
import me.rerere.ai.provider.providers.hermes.HermesSessionMetrics
import me.rerere.ai.provider.providers.hermes.HermesSessionSummary
import me.rerere.rikkahub.data.hermes.HermesAuthManager
import me.rerere.rikkahub.ui.components.message.foldLongToolText
import me.rerere.rikkahub.utils.CrashHandler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesUxHelpersTest {

    @Test
    fun `classifyHermesError maps 401, 407, TLS, network, and 4023 into actionable Chinese messages`() {
        val auth = classifyHermesError("取票失败：HTTP 401")
        assertEquals("认证已失效", auth.title)
        assertEquals(HermesErrorAction.OPEN_SETTINGS, auth.action)
        assertEquals("取票失败：HTTP 401", auth.raw)

        val proxy = classifyHermesError("Hermes 代理认证失败，请检查用户名和密码")
        assertEquals("代理认证失败", proxy.title)
        assertEquals(HermesErrorAction.OPEN_SETTINGS, proxy.action)

        val tls = classifyHermesError("javax.net.ssl.SSLHandshakeException: CertPathValidatorException")
        assertEquals("HTTPS 证书校验失败", tls.title)
        assertEquals(HermesErrorAction.OPEN_SETTINGS, tls.action)

        val net = classifyHermesError("Failed to connect to /127.0.0.1:9119")
        assertEquals("无法连接 Hermes 网关", net.title)
        assertEquals(HermesErrorAction.RETRY, net.action)

        val netWithProxyHint = classifyHermesError("连接 Hermes 网关失败，请检查网络和代理设置")
        assertEquals("无法连接 Hermes 网关", netWithProxyHint.title)
        assertEquals(HermesErrorAction.RETRY, netWithProxyHint.action)

        val active = classifyHermesError("无法删除活动会话（4023）")
        assertEquals("无法删除活动会话", active.title)
        assertEquals(HermesErrorAction.NONE, active.action)
    }

    @Test
    fun `filterHermesSessions matches title, preview, and id case-insensitively`() {
        val rows = listOf(
            HermesSessionSummary("sess-1", "Android 打包脚本", "已修完 gradle 缓存", 100.0, 4),
            HermesSessionSummary("sess-2", "Weekly Plan", "Review Hermes gateway auth", 200.0, 2),
            HermesSessionSummary("sess-3", "", "部署 nginx 反向代理", 300.0, 1),
        )
        assertEquals(3, filterHermesSessions(rows, "").size)
        assertEquals(3, filterHermesSessions(rows, "   ").size)
        assertEquals(listOf("sess-1"), filterHermesSessions(rows, "gradle").map { it.id })
        assertEquals(listOf("sess-2"), filterHermesSessions(rows, "HERMES").map { it.id })
        assertEquals(listOf("sess-3"), filterHermesSessions(rows, "nginx").map { it.id })
        assertEquals(listOf("sess-2"), filterHermesSessions(rows, "sess-2").map { it.id })
        assertTrue(filterHermesSessions(rows, "nonexistent-xyz").isEmpty())
    }

    @Test
    fun `foldLongToolText keeps short output intact and folds long multi-line or long single-line output`() {
        val short = foldLongToolText("line 1\nline 2\nline 3")
        assertFalse(short.isFolded)
        assertEquals(3, short.totalLines)
        assertEquals("line 1\nline 2\nline 3", short.preview)

        val manyLines = (1..25).joinToString("\r\n") { "log line $it" }
        val foldedLines = foldLongToolText(manyLines)
        assertTrue(foldedLines.isFolded)
        assertEquals(25, foldedLines.totalLines)
        assertTrue(foldedLines.preview.endsWith("\n…"))
        assertTrue(foldedLines.preview.contains("log line 8"))
        assertFalse(foldedLines.preview.contains("log line 9"))

        val longSingle = "a".repeat(650)
        val foldedChars = foldLongToolText(longSingle)
        assertTrue(foldedChars.isFolded)
        assertEquals(1, foldedChars.totalLines)
        assertEquals(650, foldedChars.totalChars)
        assertTrue(foldedChars.preview.length <= 404)
    }

    @Test
    fun `usage summary, model short name, profile resolution, and auth credential description work as expected`() {
        assertEquals("claude-sonnet-4", shortHermesModelName("anthropic/claude-sonnet-4"))
        assertNull(shortHermesModelName("   "))

        val metrics = HermesSessionMetrics(
            model = "anthropic/claude-sonnet-4",
            contextUsed = 12_400,
            contextMax = 200_000,
            totalTokens = 15_800,
            costUsd = 0.025,
        )
        val summary = formatHermesUsageSummary(metrics)
        assertTrue(summary != null && "12.4k/200.0k (6%)" in summary)
        assertTrue(summary != null && "15.8k tok" in summary)
        assertTrue(summary != null && "$0.025" in summary)

        val profiles = listOf(
            HermesProfileSummary(name = "default", displayName = "默认", isDefault = true),
            HermesProfileSummary(name = "work", displayName = "工作区", isDefault = false),
        )
        assertNull(resolveEffectiveRpcProfile(profiles, null))
        assertNull(resolveEffectiveRpcProfile(profiles, "default"))
        assertEquals("work", resolveEffectiveRpcProfile(profiles, "work"))

        val (signedOutTitle, signedOutSub) = HermesAuthManager.describeCredential(null, "")
        assertEquals("未连接", signedOutTitle)
        assertTrue("连接 / 登录" in signedOutSub)

        val connected = HermesAuthManager.describeConnection(
            HermesAuthCredential(
                accessToken = "at",
                refreshToken = "rt",
                authMethod = HermesAuthMethod.NATIVE_BROKER,
                userId = "long",
            ),
            "",
        )
        assertTrue(connected.connected)
        assertEquals("已连接", connected.statusLabel)
        assertEquals("long", connected.accountLabel)
        assertTrue("long" in connected.detail)

        val timeoutMsg = HermesAuthManager.formatFriendlyError(java.net.SocketTimeoutException("timeout"))
        assertTrue("超时" in timeoutMsg)
        val dnsMsg = HermesAuthManager.formatFriendlyError(java.net.UnknownHostException("no host"))
        assertTrue("域名" in dnsMsg)
        val connMsg = HermesAuthManager.formatFriendlyError(java.net.ConnectException("refused"))
        assertTrue("无法连接" in connMsg)

        val reauth = HermesAuthManager.describeConnection(
            HermesAuthCredential(
                accessToken = "old-at",
                refreshToken = "",
                authMethod = HermesAuthMethod.NATIVE_BROKER,
                userId = "long",
                requiresReauth = true,
                reauthReason = HermesAuthClient.DEFAULT_REAUTH_MESSAGE,
            ),
            "",
        )
        assertFalse(reauth.connected)
        assertTrue(reauth.needsReauth)
        assertTrue("重新登录" in reauth.statusLabel)
        assertTrue("long" in reauth.detail)

        val reauthBanner = classifyHermesError(HermesAuthClient.DEFAULT_REAUTH_MESSAGE)
        assertEquals("需要重新登录", reauthBanner.title)
        assertEquals(HermesErrorAction.OPEN_SETTINGS, reauthBanner.action)

        val scrubbed = CrashHandler.scrubSensitiveTokens(
            "Failed Authorization: Bearer eyJhbGciOi.secret.sig refresh_token=rt_secret_999 hermes-gateway-ticket.tkt12345",
        )
        assertFalse(scrubbed.contains("eyJhbGciOi.secret.sig"))
        assertFalse(scrubbed.contains("rt_secret_999"))
        assertFalse(scrubbed.contains("tkt12345"))
        assertTrue(scrubbed.contains("[REDACTED]"))
    }
}
