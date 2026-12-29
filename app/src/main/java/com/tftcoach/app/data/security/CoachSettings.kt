package com.tftcoach.app.data.security

import com.tftcoach.app.data.local.model.RankTier

/**
 * Immutable UI-safe snapshot of user settings.
 * Intentionally excludes raw API keys so secrets never leak into logs or Compose state dumps.
 */
data class CoachSettings(
    val provider: AiProvider = AiProvider.GEMINI,
    val hasGeminiKey: Boolean = false,
    val hasOpenAiKey: Boolean = false,
    val geminiModel: String = AiProvider.GEMINI.defaultModel,
    val openAiModel: String = AiProvider.OPENAI.defaultModel,
    val rankTier: RankTier = RankTier.GOLD,
    val highEloModeOverride: Boolean? = null,
    val metaDataUrl: String = DEFAULT_META_DATA_URL,
    val activePatchVersion: String = DEFAULT_PATCH_VERSION,
    val lastSyncTimestamp: Long = 0L,
    val ttsSpeechRate: Float = 1.15f,
    val ttsPitch: Float = 1.0f
) {
    val isHighEloCoachEnabled: Boolean
        get() = highEloModeOverride ?: rankTier.isHighElo

    val hasActiveProviderKey: Boolean
        get() = when (provider) {
            AiProvider.GEMINI -> hasGeminiKey
            AiProvider.OPENAI -> hasOpenAiKey
        }

    val activeModel: String
        get() = when (provider) {
            AiProvider.GEMINI -> geminiModel.ifBlank { AiProvider.GEMINI.defaultModel }
            AiProvider.OPENAI -> openAiModel.ifBlank { AiProvider.OPENAI.defaultModel }
        }

    companion object {
        const val LEGACY_PLACEHOLDER_META_DATA_URL: String =
            "https://raw.githubusercontent.com/tft-coach-meta/tft-data/main/tft_patch_data.json"
        const val DEFAULT_META_DATA_URL: String =
            "https://raw.communitydragon.org/latest/cdragon/tft/vi_vn.json"
        const val DEFAULT_PATCH_VERSION: String = "Set 19"
    }
}
