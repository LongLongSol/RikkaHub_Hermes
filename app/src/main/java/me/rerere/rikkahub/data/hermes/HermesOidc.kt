package me.rerere.rikkahub.data.hermes

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Keycloak 授权码 + PKCE(S256)。回调 scheme 沿用 hermesclient://callback。 */
object HermesOidc {

    const val REDIRECT = "hermesclient://callback"
    const val CLIENT_ID = "longstation-hermes-client"

    private val defaultHttp = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val formType = "application/x-www-form-urlencoded".toMediaType()

    data class Challenge(val verifier: String, val state: String)

    fun newChallenge(): Challenge {
        val rnd = SecureRandom()
        return Challenge(b64url(ByteArray(32).also(rnd::nextBytes)), b64url(ByteArray(16).also(rnd::nextBytes)))
    }

    private fun challengeOf(verifier: String): String =
        b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    fun authorizeUrl(issuer: String, clientId: String, ch: Challenge): String {
        val base = issuer.trimEnd('/') + "/protocol/openid-connect/auth"
        val q = listOf(
            "client_id" to clientId,
            "response_type" to "code",
            "redirect_uri" to REDIRECT,
            "scope" to "openid offline_access",
            "state" to ch.state,
            "code_challenge" to challengeOf(ch.verifier),
            "code_challenge_method" to "S256",
        ).joinToString("&") { (k, v) -> "$k=${enc(v)}" }
        return "$base?$q"
    }

    fun parseCode(uri: String, expectedState: String): String? {
        val params = uri.substringAfter('?', "")
            .split('&')
            .mapNotNull {
                val i = it.indexOf('=')
                if (i <= 0) null else it.substring(0, i) to it.substring(i + 1)
            }
            .toMap()
        val state = params["state"]
        if (state != null && state != expectedState) return null
        return params["code"]
    }

    suspend fun exchange(
        issuer: String,
        clientId: String,
        code: String,
        verifier: String,
        client: OkHttpClient = defaultHttp,
    ): String =
        withContext(Dispatchers.IO) {
            val body = listOf(
                "grant_type" to "authorization_code",
                "client_id" to clientId,
                "code" to code,
                "redirect_uri" to REDIRECT,
                "code_verifier" to verifier,
            ).joinToString("&") { (k, v) -> "$k=${enc(v)}" }

            val req = Request.Builder()
                .url(issuer.trimEnd('/') + "/protocol/openid-connect/token")
                .post(body.toRequestBody(formType))
                .build()

            client.newCall(req).execute().use { res ->
                val text = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw IllegalStateException("换取 token 失败：HTTP ${res.code}")
                val obj = JSONObject(text)
                obj.optString("id_token").ifEmpty { obj.optString("access_token") }.ifEmpty {
                    throw IllegalStateException("响应里没有 id_token 或 access_token")
                }
            }
        }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    private fun b64url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}