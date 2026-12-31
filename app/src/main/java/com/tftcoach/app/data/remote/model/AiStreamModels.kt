package com.tftcoach.app.data.remote.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Provider-agnostic AI prompt request used by DeepBrainEngine (streaming) and
 * PostGameReflectionEngine (structured JSON completion).
 */
data class AiRequest(
    val systemPrompt: String,
    val userPrompt: String,
    val temperature: Double = 0.35,
    val maxOutputTokens: Int = 256,
    val expectJson: Boolean = false
)

/**
 * Real-time SSE events emitted by [com.tftcoach.app.data.remote.client.AiStreamingClient].
 */
sealed interface AiStreamEvent {
    data class TextChunk(val text: String) : AiStreamEvent

    data class Completed(
        val fullText: String,
        val latencyToFirstTokenMs: Long,
        val totalDurationMs: Long
    ) : AiStreamEvent

    data class Error(
        val message: String,
        val httpCode: Int? = null,
        val cause: Throwable? = null
    ) : AiStreamEvent
}

// ============================================================================
// Google Gemini REST API DTOs (v1beta generateContent / streamGenerateContent)
// ============================================================================

@Serializable
data class GeminiGenerateRequest(
    @SerialName("systemInstruction")
    val systemInstruction: GeminiContent? = null,
    @SerialName("contents")
    val contents: List<GeminiContent>,
    @SerialName("generationConfig")
    val generationConfig: GeminiGenerationConfig
)

@Serializable
data class GeminiContent(
    @SerialName("role")
    val role: String? = null,
    @SerialName("parts")
    val parts: List<GeminiPart>
)

@Serializable
data class GeminiPart(
    @SerialName("text")
    val text: String? = null,
    @SerialName("thought")
    val thought: Boolean? = null
)

@Serializable
data class GeminiThinkingConfig(
    @SerialName("thinkingLevel")
    val thinkingLevel: String? = null,
    @SerialName("thinkingBudget")
    val thinkingBudget: Int? = null,
    @SerialName("includeThoughts")
    val includeThoughts: Boolean? = null
)

@Serializable
data class GeminiGenerationConfig(
    @SerialName("temperature")
    val temperature: Double,
    @SerialName("maxOutputTokens")
    val maxOutputTokens: Int,
    @SerialName("responseMimeType")
    val responseMimeType: String? = null,
    @SerialName("thinkingConfig")
    val thinkingConfig: GeminiThinkingConfig? = null
)

@Serializable
data class GeminiStreamResponse(
    @SerialName("candidates")
    val candidates: List<GeminiCandidate> = emptyList(),
    @SerialName("error")
    val error: GeminiErrorDetail? = null
)

@Serializable
data class GeminiCandidate(
    @SerialName("content")
    val content: GeminiContent? = null,
    @SerialName("finishReason")
    val finishReason: String? = null
)

@Serializable
data class GeminiErrorDetail(
    @SerialName("code")
    val code: Int? = null,
    @SerialName("message")
    val message: String? = null,
    @SerialName("status")
    val status: String? = null
)

@Serializable
data class GeminiModelListResponse(
    @SerialName("models")
    val models: List<GeminiModelInfo> = emptyList(),
    @SerialName("error")
    val error: GeminiErrorDetail? = null
)

@Serializable
data class GeminiModelInfo(
    @SerialName("name")
    val name: String = "",
    @SerialName("displayName")
    val displayName: String? = null,
    @SerialName("supportedGenerationMethods")
    val supportedGenerationMethods: List<String> = emptyList()
)

// ============================================================================
// OpenAI Chat Completions REST API DTOs (v1/chat/completions & v1/models)
// ============================================================================

@Serializable
data class OpenAiChatRequest(
    @SerialName("model")
    val model: String,
    @SerialName("messages")
    val messages: List<OpenAiMessage>,
    @SerialName("stream")
    val stream: Boolean,
    @SerialName("temperature")
    val temperature: Double,
    @SerialName("max_tokens")
    val maxTokens: Int,
    @SerialName("response_format")
    val responseFormat: OpenAiResponseFormat? = null
)

@Serializable
data class OpenAiMessage(
    @SerialName("role")
    val role: String,
    @SerialName("content")
    val content: String
)

@Serializable
data class OpenAiResponseFormat(
    @SerialName("type")
    val type: String
)

@Serializable
data class OpenAiStreamChunk(
    @SerialName("choices")
    val choices: List<OpenAiStreamChoice> = emptyList(),
    @SerialName("error")
    val error: OpenAiErrorDetail? = null
)

@Serializable
data class OpenAiStreamChoice(
    @SerialName("delta")
    val delta: OpenAiDelta? = null,
    @SerialName("finish_reason")
    val finishReason: String? = null
)

@Serializable
data class OpenAiDelta(
    @SerialName("content")
    val content: String? = null
)

@Serializable
data class OpenAiCompletionResponse(
    @SerialName("choices")
    val choices: List<OpenAiCompletionChoice> = emptyList(),
    @SerialName("error")
    val error: OpenAiErrorDetail? = null
)

@Serializable
data class OpenAiCompletionChoice(
    @SerialName("message")
    val message: OpenAiMessage? = null,
    @SerialName("finish_reason")
    val finishReason: String? = null
)

@Serializable
data class OpenAiErrorDetail(
    @SerialName("message")
    val message: String? = null,
    @SerialName("type")
    val type: String? = null,
    @SerialName("code")
    val code: String? = null
)

@Serializable
data class OpenAiModelListResponse(
    @SerialName("data")
    val data: List<OpenAiModelInfo> = emptyList(),
    @SerialName("error")
    val error: OpenAiErrorDetail? = null
)

@Serializable
data class OpenAiModelInfo(
    @SerialName("id")
    val id: String = ""
)
