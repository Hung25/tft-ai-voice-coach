package com.tftcoach.app.data.remote.client

import com.tftcoach.app.data.remote.model.AiRequest
import com.tftcoach.app.data.remote.model.AiStreamEvent
import com.tftcoach.app.data.security.AiProvider
import com.tftcoach.app.data.security.SecurePreferencesManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Unified AI Gateway routing requests transparently to the user's selected provider
 * (Gemini or OpenAI) using decrypted credentials from [SecurePreferencesManager].
 */
class UnifiedAiCoachClient(
    private val securePrefs: SecurePreferencesManager,
    private val geminiClient: AiStreamingClient = GeminiSseClient(),
    private val openAiClient: AiStreamingClient = OpenAiSseClient()
) {

    fun streamAdvice(request: AiRequest): Flow<AiStreamEvent> {
        val settings = securePrefs.currentSettings
        val apiKey = securePrefs.getApiKey(settings.provider)
        if (apiKey.isNullOrBlank()) {
            return flowOf(
                AiStreamEvent.Error(
                    message = "Chưa nhập API Key cho ${settings.provider.displayName}. Vào Cài đặt để cấu hình."
                )
            )
        }
        return clientFor(settings.provider).streamCompletion(
            request = request,
            apiKey = apiKey,
            model = settings.activeModel
        )
    }

    suspend fun completeStructured(request: AiRequest): Result<String> {
        val settings = securePrefs.currentSettings
        val apiKey = securePrefs.getApiKey(settings.provider)
        if (apiKey.isNullOrBlank()) {
            return Result.failure(
                IllegalStateException(
                    "Chưa nhập API Key cho ${settings.provider.displayName}. Vào Cài đặt để cấu hình."
                )
            )
        }
        return clientFor(settings.provider).complete(
            request = request,
            apiKey = apiKey,
            model = settings.activeModel
        )
    }

    private fun clientFor(provider: AiProvider): AiStreamingClient = when (provider) {
        AiProvider.GEMINI -> geminiClient
        AiProvider.OPENAI -> openAiClient
    }
}
