package com.tftcoach.app.data.research

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class RemoteResearchApiTest {
    private val token = "testtoken_" + "x".repeat(40)
    private fun profile(host: String, port: Int, tls: Boolean = true) =
        RemoteProfile(label = "Test", host = host, port = port, token = token, tls = tls)

    @Test
    fun secureEndpointsAndRedactedDebugStrings() {
        val direct = profile("100.80.1.2", 8766)
        assertEquals("https://100.80.1.2:8766/", direct.endpoint().toString())
        assertFalse(direct.toString().contains(token))
        assertEquals("https://home.example.ts.net/", profile("home.example.ts.net", 443).endpoint().toString())
        assertThrows(IllegalArgumentException::class.java) { profile("100.80.1.2", 8766, false).endpoint() }
        assertThrows(IllegalArgumentException::class.java) { profile("server/path", 8766).endpoint() }
        assertThrows(IllegalArgumentException::class.java) { direct.copy(token = "short").endpoint() }
        assertThrows(IllegalArgumentException::class.java) { direct.copy(certificateSha256 = "bad").endpoint() }
        assertEquals("http://localhost:8766/", profile("localhost", 8766, false).endpoint().toString())
    }

    @Test
    fun authenticatedHttpAndInferenceRoundTrip() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = RemoteResearchApi(profile("localhost", server.port, false))
            try {
                server.enqueue(MockResponse().setBody("""{"online":true}"""))
                assertTrue(api.get("v1", "status").getBoolean("online"))
                val first = server.takeRequest(3, TimeUnit.SECONDS)!!
                assertEquals("Bearer $token", first.getHeader("Authorization"))
                assertEquals("/v1/status", first.path)

                server.enqueue(MockResponse().setBody("""{"action":"SAVE","episodes":15}"""))
                val payload = JSONObject().put("state", JSONObject().put("credits", 0))
                assertEquals("SAVE", api.post("v1", "infer", body = payload).getString("action"))
                val second = server.takeRequest(3, TimeUnit.SECONDS)!!
                assertEquals("POST", second.method)
                assertEquals(0, JSONObject(second.body.readUtf8()).getJSONObject("state").getInt("credits"))
                server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
                try {
                    api.get("v1", "status")
                    fail("Expected HTTP 401")
                } catch (e: ResearchApiException) {
                    assertEquals(401, e.code)
                }
            } finally { api.close() }
        }
    }

    @Test
    fun websocketNewConnectionAfterDisconnection() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = RemoteResearchApi(profile("localhost", server.port, false))
            try {
                fun statusFrame(episodes: Int) = MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                        webSocket.send("""{"type":"status","data":{"episodes":$episodes}}""")
                    }
                })
                server.enqueue(statusFrame(1))
                assertEquals(1, withTimeout(5000) { api.stream().first() }.getInt("episodes"))
                assertEquals("Bearer $token", server.takeRequest(3, TimeUnit.SECONDS)!!.getHeader("Authorization"))
                server.enqueue(statusFrame(2))
                assertEquals(2, withTimeout(5000) { api.stream().first() }.getInt("episodes"))
            } finally { api.close() }
        }
    }
}
