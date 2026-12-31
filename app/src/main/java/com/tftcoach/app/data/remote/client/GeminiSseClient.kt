package com.tftcoach.app.data.remote.client

import com.tftcoach.app.data.local.converter.TftTypeConverters
import com.tftcoach.app.data.remote.model.AiRequest
import com.tftcoach.app.data.remote.model.AiStreamEvent
import com.tftcoach.app.data.remote.model.GeminiContent
import com.tftcoach.app.data.remote.model.GeminiGenerateRequest
import com.tftcoach.app.data.remote.model.GeminiGenerationConfig
import com.tftcoach.app.data.remote.model.GeminiPart
import com.tftcoach.app.data.remote.model.GeminiStreamResponse
import com.tftcoach.app.data.remote.model.GeminiThinkingConfig
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources

/**
 * Low-latency Google Gemini SSE Streaming Client using OkHttp3 EventSource.
 * Passes the API key exclusively via the `x-goog-api-key` HTTP header (never in the URL).
 */
class GeminiSseClient(
    private val streamingClient: OkHttpClient = NetworkClientFactory.createStreamingClient(),
    private val standardClient: OkHttpClient = NetworkClientFactory.createStandardClient(),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val json: Json = TftTypeConverters.SharedJson,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : AiStreamingClient {

    override fun streamCompletion(
        request: AiRequest,
        apiKey: String,
        model: String
    ): Flow<AiStreamEvent> = callbackFlow {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            trySend(AiStreamEvent.Error("Chưa cấu hình Gemini API Key."))
            close()
            return@callbackFlow
        }

        val startTimeNs = System.nanoTime()
        var firstTokenLatencyMs = -1L
        val fullTextBuilder = StringBuilder(256)
        val terminated = AtomicBoolean(false)

        val httpRequest = buildHttpRequest(
            request = request,
            apiKey = trimmedKey,
            model = model,
            streaming = true
        )

        val listener = object : EventSourceListener() {
            override fun onEvent(
                eventSource: EventSource,
                id: String?,
                type: String?,
                data: String
            ) {
                if (terminated.get() || data.isBlank()) return
                val parsed = runCatching {
                    json.decodeFromString<GeminiStreamResponse>(data)
                }.getOrNull() ?: return

                parsed.error?.let { err ->
                    if (terminated.compareAndSet(false, true)) {
                        trySend(
                            AiStreamEvent.Error(
                                message = err.message ?: "Gemini API lỗi (${err.status ?: err.code})",
                                httpCode = err.code
                            )
                        )
                        close()
                    }
                    return
                }

                val chunkText = extractTextFromResponse(parsed)
                if (chunkText.isNotEmpty()) {
                    if (firstTokenLatencyMs < 0L) {
                        firstTokenLatencyMs = (System.nanoTime() - startTimeNs) / 1_000_000L
                    }
                    fullTextBuilder.append(chunkText)
                    trySend(AiStreamEvent.TextChunk(chunkText))
                }
            }

            override fun onClosed(eventSource: EventSource) {
                if (terminated.compareAndSet(false, true)) {
                    val totalDurationMs = (System.nanoTime() - startTimeNs) / 1_000_000L
                    val firstLatency = if (firstTokenLatencyMs >= 0L) firstTokenLatencyMs else totalDurationMs
                    trySend(
                        AiStreamEvent.Completed(
                            fullText = fullTextBuilder.toString(),
                            latencyToFirstTokenMs = firstLatency,
                            totalDurationMs = totalDurationMs
                        )
                    )
                    close()
                }
            }

            override fun onFailure(
                eventSource: EventSource,
                t: Throwable?,
                response: Response?
            ) {
                if (!terminated.compareAndSet(false, true)) return
                val httpCode = response?.code
                val rawBody = runCatching { response?.body?.string() }.getOrNull()
                val parsedError = rawBody?.let {
                    runCatching { json.decodeFromString<GeminiStreamResponse>(it).error?.message }.getOrNull()
                }
                val message = when {
                    !parsedError.isNullOrBlank() -> parsedError
                    httpCode == 401 || httpCode == 403 -> "Gemini API Key không hợp lệ hoặc thiếu quyền (HTTP $httpCode)."
                    httpCode == 429 -> "Gemini API vượt giới hạn tần suất (HTTP 429)."
                    httpCode != null -> "Gemini API lỗi kết nối (HTTP $httpCode)."
                    else -> t?.localizedMessage ?: "Mất kết nối luồng SSE Gemini."
                }
                trySend(AiStreamEvent.Error(message = message, httpCode = httpCode, cause = t))
                close()
            }
        }

        val eventSource = EventSources.createFactory(streamingClient)
            .newEventSource(httpRequest, listener)

        awaitClose {
            terminated.set(true)
            eventSource.cancel()
        }
    }.flowOn(ioDispatcher)

    override suspend fun complete(
        request: AiRequest,
        apiKey: String,
        model: String
    ): Result<String> = withContext(ioDispatcher) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Chưa cấu hình Gemini API Key."))
        }

        val httpRequest = buildHttpRequest(
            request = request,
            apiKey = trimmedKey,
            model = model,
            streaming = false
        )
        val call = standardClient.newCall(httpRequest)
        try {
            kotlinx.coroutines.suspendCancellableCoroutine<Result<String>> { cont ->
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : okhttp3.Callback {
                    override fun onFailure(call: okhttp3.Call, e: IOException) {
                        if (cont.isActive) {
                            cont.resumeWith(kotlin.Result.success(Result.failure(e)))
                        }
                    }

                    override fun onResponse(call: okhttp3.Call, response: Response) {
                        val parsedResult = runCatching {
                            response.use { res ->
                                val bodyString = res.body?.string().orEmpty()
                                if (!res.isSuccessful) {
                                    val parsedMsg = runCatching {
                                        json.decodeFromString<GeminiStreamResponse>(bodyString).error?.message
                                    }.getOrNull()
                                    throw IOException(
                                        parsedMsg ?: "Gemini request failed with HTTP ${res.code}"
                                    )
                                }
                                val decoded = json.decodeFromString<GeminiStreamResponse>(bodyString)
                                decoded.error?.let { err ->
                                    throw IOException(err.message ?: "Gemini API error ${err.code}")
                                }
                                val text = extractTextFromResponse(decoded)
                                if (text.isBlank()) {
                                    throw IOException("Gemini trả về phản hồi rỗng.")
                                }
                                text
                            }
                        }
                        if (cont.isActive) {
                            cont.resumeWith(kotlin.Result.success(parsedResult))
                        }
                    }
                })
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            call.cancel()
            throw ce
        }
    }

    private fun buildHttpRequest(
        request: AiRequest,
        apiKey: String,
        model: String,
        streaming: Boolean
    ): Request {
        val cleanModel = model.trim().removePrefix("models/")
        val encodedModel = URLEncoder.encode(cleanModel, StandardCharsets.UTF_8.name())
        val action = if (streaming) "streamGenerateContent?alt=sse" else "generateContent"
        val url = "${baseUrl.trimEnd('/')}/v1beta/models/$encodedModel:$action"

        val thinkingConfig = if (streaming && !request.expectJson) {
            resolveFastThinkingConfig(cleanModel)
        } else {
            null
        }

        val payload = GeminiGenerateRequest(
            systemInstruction = request.systemPrompt
                .takeIf { it.isNotBlank() }
                ?.let { GeminiContent(parts = listOf(GeminiPart(text = it))) },
            contents = listOf(
                GeminiContent(
                    role = "user",
                    parts = listOf(GeminiPart(text = request.userPrompt))
                )
            ),
            generationConfig = GeminiGenerationConfig(
                temperature = request.temperature,
                maxOutputTokens = request.maxOutputTokens,
                responseMimeType = if (request.expectJson) "application/json" else null,
                thinkingConfig = thinkingConfig
            )
        )

        val requestBody = json.encodeToString(payload)
            .toRequestBody(NetworkClientFactory.JSON_MEDIA_TYPE)

        return Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .apply {
                if (streaming) {
                    header("Accept", "text/event-stream")
                    header("Cache-Control", "no-cache")
                }
            }
            .post(requestBody)
            .build()
    }

    private fun extractTextFromResponse(response: GeminiStreamResponse): String {
        val parts = response.candidates.firstOrNull()?.content?.parts.orEmpty()
        if (parts.isEmpty()) return ""
        return buildString {
            parts.forEach { part ->
                if (part.thought != true) {
                    part.text?.let { append(it) }
                }
            }
        }
    }

    companion object {
        const val DEFAULT_BASE_URL: String = "https://generativelanguage.googleapis.com"

        /**
         * Picks the lowest-latency verified thinking setting for each Gemini family so live voice
         * calls stream the first spoken token in < 0.8s instead of spending 3-5s on deep thoughts.
         * Returns `null` for models whose thinkingConfig schema is unverified to avoid HTTP 400.
         */
        internal fun resolveFastThinkingConfig(cleanModelName: String): GeminiThinkingConfig? {
            val lower = cleanModelName.lowercase()
            return when {
                lower.startsWith("gemini-3.6-flash") ||
                    lower.startsWith("gemini-3.5-flash-lite") ||
                    lower.startsWith("gemini-3.1-flash-lite") ||
                    lower.startsWith("gemini-3-flash") ->
                    GeminiThinkingConfig(thinkingLevel = "MINIMAL", includeThoughts = false)

                lower.startsWith("gemini-4-hydrogen") ||
                    lower.startsWith("gemini-4-neon") ||
                    lower.startsWith("gemini-4-carbon") ||
                    lower.startsWith("gemini-3.8-flash") ||
                    lower.startsWith("gemini-3.1-pro") ||
                    lower.startsWith("gemini-3-pro") ->
                    GeminiThinkingConfig(thinkingLevel = "LOW", includeThoughts = false)

                lower.startsWith("gemini-2.5-flash") ->
                    GeminiThinkingConfig(thinkingBudget = 0, includeThoughts = false)

                else -> null
            }
        }
    }
}
