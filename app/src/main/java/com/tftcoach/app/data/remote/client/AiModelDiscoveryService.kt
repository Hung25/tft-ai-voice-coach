package com.tftcoach.app.data.remote.client

import com.tftcoach.app.data.local.converter.TftTypeConverters
import com.tftcoach.app.data.remote.model.AiRequest
import com.tftcoach.app.data.remote.model.GeminiModelListResponse
import com.tftcoach.app.data.remote.model.OpenAiModelListResponse
import com.tftcoach.app.data.security.AiProvider
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Outcome of automatic API key validation and fast-model discovery for Gemini or OpenAI.
 */
sealed interface ModelDiscoveryResult {
    data class Success(
        val selectedModel: String,
        val latencyMs: Long,
        val availableModels: List<String>,
        val skippedErrors: List<String> = emptyList()
    ) : ModelDiscoveryResult

    data class AuthError(
        val message: String
    ) : ModelDiscoveryResult

    data class QuotaOrUnavailable(
        val message: String,
        val availableModels: List<String> = emptyList()
    ) : ModelDiscoveryResult

    data class NetworkError(
        val message: String
    ) : ModelDiscoveryResult
}

/**
 * Abstraction for automatic provider model discovery and liveness probing.
 */
interface AiModelDiscoverer {
    suspend fun discoverAndVerifyModel(
        provider: AiProvider,
        apiKey: String,
        preferredModel: String? = null
    ): ModelDiscoveryResult
}

/**
 * Automatically lists models enabled on a user's Gemini or OpenAI API key, ranks fast
 * low-latency text-generation models first for < 1.5s TFT voice coaching, and probes top
 * candidates with a tiny live completion until one responds HTTP 200 OK.
 */
class AiModelDiscoveryService(
    private val httpClient: OkHttpClient = NetworkClientFactory.createStandardClient(),
    private val geminiClient: AiStreamingClient = GeminiSseClient(standardClient = httpClient),
    private val openAiClient: AiStreamingClient = OpenAiSseClient(standardClient = httpClient),
    private val geminiBaseUrl: String = GeminiSseClient.DEFAULT_BASE_URL,
    private val openAiBaseUrl: String = OpenAiSseClient.DEFAULT_BASE_URL,
    private val json: Json = TftTypeConverters.SharedJson,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : AiModelDiscoverer {

    override suspend fun discoverAndVerifyModel(
        provider: AiProvider,
        apiKey: String,
        preferredModel: String?
    ): ModelDiscoveryResult = withContext(ioDispatcher) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            return@withContext ModelDiscoveryResult.AuthError(
                "Vui lòng nhập API Key ${provider.displayName} hợp lệ."
            )
        }

        // Step 1: Query official /models list endpoint for the supplied API key
        val listedResult = fetchCandidateModels(provider, trimmedKey)
        val listedModels = when (listedResult) {
            is FetchModelsOutcome.AuthFailed -> {
                return@withContext ModelDiscoveryResult.AuthError(listedResult.message)
            }
            is FetchModelsOutcome.NetworkFailed -> {
                return@withContext ModelDiscoveryResult.NetworkError(listedResult.message)
            }
            is FetchModelsOutcome.Ok -> listedResult.models
        }

        // Step 2: Rank fastest voice-coach-friendly models first (keeping preferred model high if listed)
        val rankedModels = rankCandidateModels(
            provider = provider,
            listedModels = listedModels,
            preferredModel = preferredModel
        )
        if (rankedModels.isEmpty()) {
            return@withContext ModelDiscoveryResult.QuotaOrUnavailable(
                message = "Không tìm thấy model tạo văn bản nào khả dụng trên khóa ${provider.displayName} này."
            )
        }

        // Step 3: Probe top candidates live so quota-0 / deprecated / unsupported models are skipped automatically
        val probeClient = when (provider) {
            AiProvider.GEMINI -> geminiClient
            AiProvider.OPENAI -> openAiClient
        }
        val probeRequest = AiRequest(
            systemPrompt = "Trả lời siêu ngắn.",
            userPrompt = "OK",
            temperature = 0.0,
            maxOutputTokens = PROBE_MAX_OUTPUT_TOKENS,
            expectJson = false
        )

        val candidatesToProbe = rankedModels.take(MAX_MODELS_TO_PROBE)
        val skippedErrors = mutableListOf<String>()
        var sawQuotaError = false

        for (candidate in candidatesToProbe) {
            val startNs = System.nanoTime()
            val response = probeClient.complete(
                request = probeRequest,
                apiKey = trimmedKey,
                model = candidate
            )
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)

            if (response.isSuccess) {
                return@withContext ModelDiscoveryResult.Success(
                    selectedModel = candidate,
                    latencyMs = elapsedMs,
                    availableModels = rankedModels.take(MAX_EXPOSED_MODEL_CHIPS),
                    skippedErrors = skippedErrors
                )
            }

            val errMsg = response.exceptionOrNull()?.localizedMessage.orEmpty()
            if (isAuthErrorMessage(errMsg)) {
                return@withContext ModelDiscoveryResult.AuthError(
                    "API Key ${provider.displayName} không hợp lệ hoặc không có quyền truy cập."
                )
            }
            if (isQuotaErrorMessage(errMsg)) {
                sawQuotaError = true
            }
            skippedErrors += "$candidate: ${errMsg.take(80)}"
        }

        val summaryMessage = if (sawQuotaError) {
            "API Key hợp lệ nhưng các model ưu tiên đang hết hạn mức (HTTP 429). Đợi 1 phút rồi bấm Dò lại hoặc chọn model khác bên dưới."
        } else {
            "Đã kiểm tra ${candidatesToProbe.size} model nhưng chưa phản hồi được (${skippedErrors.firstOrNull() ?: "không rõ lỗi"})."
        }
        ModelDiscoveryResult.QuotaOrUnavailable(
            message = summaryMessage,
            availableModels = rankedModels.take(MAX_EXPOSED_MODEL_CHIPS)
        )
    }

    private sealed interface FetchModelsOutcome {
        data class Ok(val models: List<String>) : FetchModelsOutcome
        data class AuthFailed(val message: String) : FetchModelsOutcome
        data class NetworkFailed(val message: String) : FetchModelsOutcome
    }

    private suspend fun fetchCandidateModels(
        provider: AiProvider,
        apiKey: String
    ): FetchModelsOutcome {
        val request = when (provider) {
            AiProvider.GEMINI -> Request.Builder()
                .url("${geminiBaseUrl.trimEnd('/')}/v1beta/models?pageSize=100")
                .header("x-goog-api-key", apiKey)
                .get()
                .build()
            AiProvider.OPENAI -> Request.Builder()
                .url("${openAiBaseUrl.trimEnd('/')}/v1/models")
                .header("Authorization", "Bearer $apiKey")
                .get()
                .build()
        }

        val call = httpClient.newCall(request)
        return try {
            suspendCancellableCoroutine { cont ->
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) {
                            cont.resumeWith(
                                Result.success(
                                    FetchModelsOutcome.NetworkFailed(
                                        "Lỗi kết nối mạng tới ${provider.displayName}: ${e.localizedMessage ?: "kiểm tra Internet"}"
                                    )
                                )
                            )
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val outcome = response.use { res ->
                            val body = res.body?.string().orEmpty()
                            when {
                                res.code == 401 || res.code == 403 -> {
                                    FetchModelsOutcome.AuthFailed(
                                        "API Key ${provider.displayName} không hợp lệ hoặc đã bị thu hồi (HTTP ${res.code})."
                                    )
                                }
                                res.code == 400 && isAuthErrorMessage(body) -> {
                                    FetchModelsOutcome.AuthFailed(
                                        "API Key ${provider.displayName} không hợp lệ. Vui lòng kiểm tra lại chuỗi khóa."
                                    )
                                }
                                !res.isSuccessful -> {
                                    // Some proxy/custom keys restrict /models list -> fall back to probing known defaults
                                    FetchModelsOutcome.Ok(defaultFallbackCandidates(provider))
                                }
                                else -> {
                                    val parsed = parseListedModels(provider, body)
                                    FetchModelsOutcome.Ok(
                                        parsed.ifEmpty { defaultFallbackCandidates(provider) }
                                    )
                                }
                            }
                        }
                        if (cont.isActive) {
                            cont.resumeWith(Result.success(outcome))
                        }
                    }
                })
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        }
    }

    private fun parseListedModels(provider: AiProvider, body: String): List<String> {
        return when (provider) {
            AiProvider.GEMINI -> {
                val decoded = runCatching {
                    json.decodeFromString<GeminiModelListResponse>(body)
                }.getOrNull() ?: return emptyList()

                decoded.models
                    .asSequence()
                    .filter { info ->
                        info.supportedGenerationMethods.isEmpty() ||
                            info.supportedGenerationMethods.any {
                                it.equals("generateContent", ignoreCase = true)
                            }
                    }
                    .map { it.name.trim().removePrefix("models/") }
                    .filter { isSupportedGeminiVoiceModel(it) }
                    .distinct()
                    .toList()
            }
            AiProvider.OPENAI -> {
                val decoded = runCatching {
                    json.decodeFromString<OpenAiModelListResponse>(body)
                }.getOrNull() ?: return emptyList()

                decoded.data
                    .asSequence()
                    .map { it.id.trim() }
                    .filter { isSupportedOpenAiVoiceModel(it) }
                    .distinct()
                    .toList()
            }
        }
    }

    internal fun rankCandidateModels(
        provider: AiProvider,
        listedModels: List<String>,
        preferredModel: String? = null
    ): List<String> {
        val cleaned = listedModels
            .map { it.trim().removePrefix("models/") }
            .filter { it.isNotEmpty() }
            .distinct()

        val priorityList = when (provider) {
            AiProvider.GEMINI -> GEMINI_PRIORITY_PREFIXES
            AiProvider.OPENAI -> OPENAI_PRIORITY_PREFIXES
        }

        fun scoreModel(modelId: String): Int {
            val lower = modelId.lowercase()
            // Exact match against preferred curated prefixes gets lowest (best) rank score
            priorityList.forEachIndexed { idx, prefix ->
                if (lower == prefix) return idx * 10
                if (lower.startsWith("$prefix-")) return idx * 10 + 3
            }
            // Prefer lightweight/fast variants over heavyweight pro/preview models
            val baseScore = when {
                lower.contains("flash-lite") || lower.contains("nano") -> 400
                lower.contains("flash") || lower.contains("mini") || lower.contains("helium") -> 450
                lower.contains("hydrogen") -> 470
                lower.contains("pro") || lower.contains("neon") -> 600
                else -> 700
            }
            val penalty = when {
                lower.contains("-exp") || lower.contains("experimental") -> 40
                lower.contains("preview") -> 15
                else -> 0
            }
            return baseScore + penalty
        }

        val sorted = cleaned.sortedWith(
            compareBy<String>({ scoreModel(it) }, { it.length }, { it })
        ).toMutableList()

        // If user already chose a model that is valid and listed, prioritize testing it first if fast
        val cleanPreferred = preferredModel?.trim()?.removePrefix("models/")
        if (!cleanPreferred.isNullOrBlank() && cleanPreferred in sorted && scoreModel(cleanPreferred) <= 500) {
            sorted.remove(cleanPreferred)
            sorted.add(0, cleanPreferred)
        }
        return sorted
    }

    private fun isSupportedGeminiVoiceModel(modelId: String): Boolean {
        if (modelId.isBlank()) return false
        val lower = modelId.lowercase()
        if (!lower.startsWith("gemini-") && !lower.startsWith("gemma-")) return false
        return GEMINI_EXCLUDED_KEYWORDS.none { lower.contains(it) }
    }

    private fun isSupportedOpenAiVoiceModel(modelId: String): Boolean {
        if (modelId.isBlank()) return false
        val lower = modelId.lowercase()
        if (!lower.startsWith("gpt-") && !lower.startsWith("o3-") && !lower.startsWith("o4-")) {
            return false
        }
        return OPENAI_EXCLUDED_KEYWORDS.none { lower.contains(it) }
    }

    private fun defaultFallbackCandidates(provider: AiProvider): List<String> = when (provider) {
        AiProvider.GEMINI -> listOf(
            "gemini-helium",
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-4-hydrogen",
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite"
        )
        AiProvider.OPENAI -> listOf(
            "gpt-4.1-mini",
            "gpt-4o-mini",
            "gpt-4.1-nano",
            "gpt-5-mini",
            "gpt-4o"
        )
    }

    private fun isAuthErrorMessage(message: String): Boolean {
        val lower = message.lowercase()
        return lower.contains("api_key_invalid") ||
            lower.contains("api key not valid") ||
            lower.contains("invalid api key") ||
            lower.contains("incorrect api key") ||
            lower.contains("http 401") ||
            lower.contains("http 403") ||
            lower.contains("permission_denied") ||
            lower.contains("unauthenticated")
    }

    private fun isQuotaErrorMessage(message: String): Boolean {
        val lower = message.lowercase()
        return lower.contains("429") ||
            lower.contains("quota") ||
            lower.contains("rate limit") ||
            lower.contains("resource_exhausted")
    }

    companion object {
        private const val MAX_MODELS_TO_PROBE: Int = 5
        private const val MAX_EXPOSED_MODEL_CHIPS: Int = 8
        private const val PROBE_MAX_OUTPUT_TOKENS: Int = 64

        private val GEMINI_PRIORITY_PREFIXES = listOf(
            "gemini-helium",
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-4-hydrogen",
            "gemini-3-flash",
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite",
            "gemini-flash-latest",
            "gemini-flash-lite-latest",
            "gemini-2.0-flash",
            "gemini-2.0-flash-lite",
            "gemini-4-neon",
            "gemini-2.5-pro",
            "gemini-3-pro",
            "gemini-1.5-flash"
        )

        private val OPENAI_PRIORITY_PREFIXES = listOf(
            "gpt-4.1-mini",
            "gpt-4o-mini",
            "gpt-4.1-nano",
            "gpt-5-mini",
            "gpt-5-nano",
            "gpt-4o",
            "gpt-4.1",
            "gpt-5",
            "o4-mini"
        )

        private val GEMINI_EXCLUDED_KEYWORDS = listOf(
            "embedding",
            "imagen",
            "image",
            "nano-banana",
            "veo",
            "omni",
            "lyria",
            "genie",
            "aqa",
            "tts",
            "audio",
            "live",
            "transcribe",
            "decision",
            "robotics",
            "computer-use",
            "deep-research",
            "vision",
            "bisection",
            "learnlm"
        )

        private val OPENAI_EXCLUDED_KEYWORDS = listOf(
            "embedding",
            "whisper",
            "tts",
            "dall-e",
            "image",
            "audio",
            "realtime",
            "transcribe",
            "moderation",
            "search",
            "codex",
            "sora",
            "instruct",
            "babbage",
            "davinci"
        )
    }
}
