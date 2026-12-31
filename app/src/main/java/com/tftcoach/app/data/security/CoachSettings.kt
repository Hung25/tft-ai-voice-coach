package com.tftcoach.app.data.security

import androidx.compose.runtime.Immutable
import com.tftcoach.app.data.local.model.RankTier

/**
 * Game queue mode selected by the user.
 * [NORMAL] enables safe practice & self-learning without risking LP; [RANKED] applies stricter
 * tempo/HP-preservation discipline for maximum Top 4 / Top 1 consistency.
 */
enum class MatchQueueMode(val displayNameVi: String, val shortLabel: String) {
    NORMAL("Đấu Thường (Luyện AI)", "Thường"),
    RANKED("Đấu Xếp Hạng (Rank)", "Rank");

    companion object {
        fun fromString(raw: String?): MatchQueueMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: NORMAL
    }
}

/**
 * Macro win-condition goal driving both local simulation ([TacticalSimulationEngine]) and
 * [DeepBrainEngine] prompt context.
 */
enum class PlaystyleGoal(val displayNameVi: String, val shortLabel: String) {
    SAFE_2_STAR("Giữ 2★ An Toàn (Đẩy 8–9)", "Giữ 2★"),
    REROLL_3_STAR("Roll Săn 3★ (Rủi Ro)", "Săn 3★"),
    ADAPTIVE_FLEX("Linh Hoạt Theo Lobby", "Flex");

    companion object {
        fun fromString(raw: String?): PlaystyleGoal =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SAFE_2_STAR
    }
}

/**
 * Read-Only Floating Tactical HUD panel size presets (S / M / L).
 */
enum class OverlayHudSize(val shortLabel: String, val panelWidthDp: Int, val panelMaxHeightDp: Int) {
    SMALL("S", 288, 250),
    MEDIUM("M", 336, 300),
    LARGE("L", 390, 355);

    fun next(): OverlayHudSize = when (this) {
        SMALL -> MEDIUM
        MEDIUM -> LARGE
        LARGE -> SMALL
    }

    companion object {
        fun fromString(raw: String?): OverlayHudSize =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: MEDIUM
    }
}

/**
 * Immutable UI-safe snapshot of user settings.
 * Intentionally excludes raw API keys so secrets never leak into logs or Compose state dumps.
 */
@Immutable
data class CoachSettings(
    val provider: AiProvider = AiProvider.GEMINI,
    val hasGeminiKey: Boolean = false,
    val hasOpenAiKey: Boolean = false,
    val geminiModel: String = AiProvider.GEMINI.defaultModel,
    val openAiModel: String = AiProvider.OPENAI.defaultModel,
    val rankTier: RankTier = RankTier.GOLD,
    val highEloModeOverride: Boolean? = null,
    val matchQueueMode: MatchQueueMode = MatchQueueMode.NORMAL,
    val playstyleGoal: PlaystyleGoal = PlaystyleGoal.SAFE_2_STAR,
    val overlayHudSize: OverlayHudSize = OverlayHudSize.MEDIUM,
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
