package com.tftcoach.app.data.security

import kotlinx.serialization.Serializable

/**
 * Supported LLM providers for DeepBrainEngine and PostGameReflectionEngine.
 */
@Serializable
enum class AiProvider(
    val displayName: String,
    val defaultModel: String
) {
    GEMINI(
        displayName = "Google Gemini",
        defaultModel = "gemini-2.5-flash"
    ),
    OPENAI(
        displayName = "OpenAI",
        defaultModel = "gpt-4o-mini"
    );

    companion object {
        fun fromString(raw: String?): AiProvider {
            if (raw.isNullOrBlank()) return GEMINI
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: GEMINI
        }
    }
}
