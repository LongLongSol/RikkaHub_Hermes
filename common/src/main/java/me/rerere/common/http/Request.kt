package me.rerere.common.http

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okio.IOException
import kotlin.coroutines.resumeWithException

suspend fun Call.await(): Response {
    return suspendCancellableCoroutine { continuation ->
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resume(response) { _, _, _ ->
                    // onCancellation 可能在主线程被调用：response.closeQuietly() 会去读响应体
                    // （网络 IO），在主线程直接抛 NetworkOnMainThreadException 把进程打死。
                    // call.cancel() 是非阻塞的，连接与响应体由 OkHttp 自己的工作线程释放。
                    call.cancel()
                }
            }
        })
    }
}
