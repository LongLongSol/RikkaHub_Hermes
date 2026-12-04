package me.rerere.rikkahub.data.hermes

import org.json.JSONObject

/** Hermes 网关推来的事件，只留最小聊天要用的几种。 */
sealed interface HermesEvent {
    data object Ready : HermesEvent
    data class SessionReady(val sessionId: String) : HermesEvent
    data class Delta(val text: String) : HermesEvent
    data class Completed(val text: String?, val status: String?) : HermesEvent
    data class Failed(val message: String) : HermesEvent
    data class RpcResult(val id: Long, val result: JSONObject) : HermesEvent
    data class RpcError(val id: Long, val code: Int, val message: String) : HermesEvent
    data object Ignored : HermesEvent
}

object HermesProtocol {

    fun request(id: Long, method: String, params: JSONObject): String =
        JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("method", method)
            .put("params", params)
            .toString()

    /**
     * 每帧 WebSocket 文本消息就是一个完整 JSON 对象，没有换行分隔。
     * 带 method 且带 id 的是服务端反向请求；带 method 无 id 的是事件。
     */
    fun parse(raw: String): HermesEvent {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return HermesEvent.Ignored

        val method = obj.optString("method", "")
        val hasId = obj.has("id")
        val id = if (hasId) obj.optLong("id", -1L) else -1L

        if (method == "event") {
            val params = obj.optJSONObject("params") ?: return HermesEvent.Ignored
            val type = params.optString("type", "")
            val payload = params.optJSONObject("payload") ?: JSONObject()
            return when (type) {
                "gateway.ready" -> HermesEvent.Ready
                "message.delta" -> HermesEvent.Delta(payload.optString("text", ""))
                "message.complete", "turn.end" ->
                    HermesEvent.Completed(
                        payload.optString("text", "").ifEmpty { null },
                        payload.optString("status", "").ifEmpty { null },
                    )
                "error", "turn.error" -> HermesEvent.Failed(payload.optString("message", "未知错误"))
                else -> HermesEvent.Ignored
            }
        }

        if (method.isNotEmpty() && hasId) {
            // 我们声明 server_requests:false，正常情况下不会来；真来了也要应答，别让对方干等。
            return HermesEvent.RpcError(id, -32601, "method not supported")
        }

        if (hasId) {
            val err = obj.optJSONObject("error")
            if (err != null) {
                return HermesEvent.RpcError(id, err.optInt("code", -1), err.optString("message", "RPC 失败"))
            }
            val result = obj.optJSONObject("result") ?: JSONObject()
            val sessionId = result.optString("session_id", "")
            if (sessionId.isNotEmpty()) return HermesEvent.SessionReady(sessionId)
            return HermesEvent.RpcResult(id, result)
        }

        return HermesEvent.Ignored
    }
}