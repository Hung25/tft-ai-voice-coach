package com.tftcoach.app.data.research

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.net.Proxy
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ResearchApiException(val code: Int) : IOException("HTTP $code")

/**
 * No paid API, no model downloads. The default trust store validates ordinary HTTPS.
 * The optional explicitly entered certificate fingerprint trusts only that self-signed
 * leaf (A90); OkHttp's default hostname/IP SAN verification remains enabled.
 */
class RemoteResearchApi(private val profile: RemoteProfile) {
    private val base = profile.endpoint()
    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .apply {
            if (profile.normalizedFingerprint().isNotEmpty()) {
                val pin = profile.normalizedFingerprint()
                val trust = object : X509TrustManager {
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
                        throw CertificateException("Client certificates are not supported")
                    }
                    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                        val cert = chain.firstOrNull() ?: throw CertificateException("Missing certificate")
                        cert.checkValidity()
                        val actual = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
                            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                        if (!MessageDigest.isEqual(actual.toByteArray(), pin.toByteArray())) {
                            throw CertificateException("Certificate fingerprint mismatch")
                        }
                        try {
                            cert.verify(cert.publicKey)
                        } catch (e: Exception) {
                            throw CertificateException("Pinned certificate must be self-signed", e)
                        }
                    }
                }
                val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
                sslSocketFactory(ssl.socketFactory, trust)
            }
        }.build()

    private fun request(vararg segments: String): Request.Builder {
        val url = base.newBuilder().apply { segments.forEach { addPathSegment(it) } }.build()
        return Request.Builder().url(url).header("Authorization", "Bearer ${profile.token}")
            .header("Accept", "application/json")
    }

    suspend fun get(vararg segments: String): JSONObject = perform(request(*segments).get().build())

    suspend fun post(vararg segments: String, body: JSONObject = JSONObject()): JSONObject =
        perform(request(*segments).post(body.toString().toRequestBody("application/json".toMediaType())).build())

    private suspend fun perform(request: Request): JSONObject = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val value = response.use {
                        if (!it.isSuccessful) throw ResearchApiException(it.code)
                        val source = it.body?.source() ?: throw IOException("Empty response")
                        if (source.request(512L * 1024 + 1)) throw IOException("Response too large")
                        JSONObject(source.readUtf8())
                    }
                    if (continuation.isActive) continuation.resume(value)
                } catch (e: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
            }
        })
    }

    fun stream(): Flow<JSONObject> = callbackFlow {
        val socket = client.newWebSocket(request("v1", "ws").build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > 32_768) {
                    webSocket.cancel()
                    close(IOException("Status message too large"))
                    return
                }
                runCatching {
                    val event = JSONObject(text)
                    if (event.optString("type") == "status") {
                        event.getJSONObject("data").also { trySend(it) }
                    }
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
                close()
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { close() }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                response?.close()
                close(t)
            }
        })
        awaitClose { socket.cancel() }
    }

    fun close() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }
}
