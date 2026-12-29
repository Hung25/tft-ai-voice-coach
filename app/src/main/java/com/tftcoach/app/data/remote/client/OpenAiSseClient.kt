package com.tftcoach.app.data.remote.client

import com.tftcoach.app.data.local.converter.TftTypeConverters
import com.tftcoach.app.data.remote.model.AiRequest
import com.tftcoach.app.data.remote.model.AiStreamEvent
import com.tftcoach.app.data.remote.model.OpenAiChatRequest
import com.tftcoach.app.data.remote.model.OpenAiCompletionResponse
import com.tftcoach.app.data.remote.model.OpenAiMessage
import com.tftcoach.app.data.remote.model.OpenAiResponseFormat
import com.tftcoach.app.data.remote.model.OpenAiStreamChunk
import java.io.IOException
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
 * Low-latency OpenAI Chat Completions SSE Streaming Client using OkHttp3 EventSource.
 */
class OpenAiSseClient(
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
            trySend(AiStreamEvent.Error("Chưa cấu hình OpenAI API Key."))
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

        fun emitCompletedAndClose() {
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

        val listener = object : EventSourceListener() {
            override fun onEvent(
                eventSource: EventSource,
                id: String?,
                type: String?,
                data: String
            ) {
                if (terminated.get() || data.isBlank()) return
                if (data.trim() == "[DONE]") {
                    emitCompletedAndClose()
                    return
                }

                val parsed = runCatching {
                    json.decodeFromString<OpenAiStreamChunk>(data)
                }.getOrNull() ?: return

                parsed.error?.let { err ->
                    if (terminated.compareAndSet(false, true)) {
                        trySend(
                            AiStreamEvent.Error(
                                message = err.message ?: "OpenAI API lỗi (${err.type ?: err.code})"
                            )
                        )
                        close()
                    }
                    return
                }

                val deltaText = parsed.choices.firstOrNull()?.delta?.content.orEmpty()
                if (deltaText.isNotEmpty()) {
                    if (firstTokenLatencyMs < 0L) {
                        firstTokenLatencyMs = (System.nanoTime() - startTimeNs) / 1_000_000L
                    }
                    fullTextBuilder.append(deltaText)
                    trySend(AiStreamEvent.TextChunk(deltaText))
                }
            }

            override fun onClosed(eventSource: EventSource) {
                emitCompletedAndClose()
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
                    runCatching { json.decodeFromString<OpenAiStreamChunk>(it).error?.message }.getOrNull()
                }
                val message = when {
                    !parsedError.isNullOrBlank() -> parsedError
                    httpCode == 401 -> "OpenAI API Key không hợp lệ (HTTP 401)."
                    httpCode == 429 -> "OpenAI vượt hạn mức yêu cầu hoặc hết quota (HTTP 429)."
                    httpCode != null -> "OpenAI API lỗi kết nối (HTTP $httpCode)."
                    else -> t?.localizedMessage ?: "Mất kết nối luồng SSE OpenAI."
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
            return@withContext Result.failure(IllegalStateException("Chưa cấu hình OpenAI API Key."))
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
                                        json.decodeFromString<OpenAiCompletionResponse>(bodyString).error?.message
                                    }.getOrNull()
                                    throw IOException(
                                        parsedMsg ?: "OpenAI request failed with HTTP ${res.code}"
                                    )
                                }
                                val decoded = json.decodeFromString<OpenAiCompletionResponse>(bodyString)
                                decoded.error?.let { err ->
                                    throw IOException(err.message ?: "OpenAI API error")
                                }
                                val text = decoded.choices.firstOrNull()?.message?.content.orEmpty()
                                if (text.isBlank()) {
                                    throw IOException("OpenAI trả về phản hồi rỗng.")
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
        val url = "${baseUrl.trimEnd('/')}/v1/chat/completions"

        val messages = buildList {
            if (request.systemPrompt.isNotBlank()) {
                add(OpenAiMessage(role = "system", content = request.systemPrompt))
            }
            add(OpenAiMessage(role = "user", content = request.userPrompt))
        }

        val payload = OpenAiChatRequest(
            model = model.trim(),
            messages = messages,
            stream = streaming,
            temperature = request.temperature,
            maxTokens = request.maxOutputTokens,
            responseFormat = if (request.expectJson) OpenAiResponseFormat(type = "json_object") else null
        )

        val requestBody = json.encodeToString(payload)
            .toRequestBody(NetworkClientFactory.JSON_MEDIA_TYPE)

        return Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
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

    companion object {
        const val DEFAULT_BASE_URL: String = "https://api.openai.com"
    }
}
