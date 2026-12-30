package com.tftcoach.app.data.security

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.tftcoach.app.data.local.model.RankTier
import java.io.File
import java.security.GeneralSecurityException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hardware-backed encrypted storage for API keys (Gemini / OpenAI) and coach configuration.
 * Uses AndroidX Security Crypto (AES256-SIV keys + AES256-GCM values) bound strictly to
 * applicationContext so Activity/Service instances can never leak.
 */
class SecurePreferencesManager @VisibleForTesting internal constructor(
    private val prefs: SharedPreferences
) {
    private val _settingsFlow = MutableStateFlow(readSettingsSnapshot())
    val settingsFlow: StateFlow<CoachSettings> = _settingsFlow.asStateFlow()

    val currentSettings: CoachSettings
        get() = _settingsFlow.value

    fun getApiKey(provider: AiProvider): String? {
        val raw = prefs.getString(keyForProvider(provider), null)?.trim()
        return raw?.takeIf { it.isNotEmpty() }
    }

    fun getActiveApiKey(): String? = getApiKey(currentSettings.provider)

    fun setApiKey(provider: AiProvider, apiKey: String) {
        val sanitized = apiKey.trim()
        prefs.edit().apply {
            if (sanitized.isEmpty()) {
                remove(keyForProvider(provider))
            } else {
                putString(keyForProvider(provider), sanitized)
            }
        }.apply()
        refreshState()
    }

    fun clearApiKey(provider: AiProvider) {
        prefs.edit().remove(keyForProvider(provider)).apply()
        refreshState()
    }

    fun setProvider(provider: AiProvider) {
        prefs.edit().putString(KEY_PROVIDER, provider.name).apply()
        refreshState()
    }

    fun setModel(provider: AiProvider, model: String) {
        val trimmed = model.trim().ifEmpty { provider.defaultModel }
        val prefKey = when (provider) {
            AiProvider.GEMINI -> KEY_GEMINI_MODEL
            AiProvider.OPENAI -> KEY_OPENAI_MODEL
        }
        prefs.edit().putString(prefKey, trimmed).apply()
        refreshState()
    }

    fun setRankTier(rankTier: RankTier) {
        prefs.edit().putString(KEY_RANK_TIER, rankTier.name).apply()
        refreshState()
    }

    fun setHighEloModeOverride(enabled: Boolean?) {
        prefs.edit().apply {
            if (enabled == null) {
                remove(KEY_HIGH_ELO_OVERRIDE)
            } else {
                putBoolean(KEY_HIGH_ELO_OVERRIDE, enabled)
            }
        }.apply()
        refreshState()
    }

    fun setMatchQueueMode(mode: MatchQueueMode) {
        prefs.edit().putString(KEY_MATCH_QUEUE_MODE, mode.name).apply()
        refreshState()
    }

    fun setPlaystyleGoal(goal: PlaystyleGoal) {
        prefs.edit().putString(KEY_PLAYSTYLE_GOAL, goal.name).apply()
        refreshState()
    }

    fun setOverlayHudSize(size: OverlayHudSize) {
        prefs.edit().putString(KEY_OVERLAY_HUD_SIZE, size.name).apply()
        refreshState()
    }

    fun setMetaDataUrl(url: String) {
        val sanitized = url.trim().ifEmpty { CoachSettings.DEFAULT_META_DATA_URL }
        prefs.edit().putString(KEY_META_DATA_URL, sanitized).apply()
        refreshState()
    }

    fun recordMetaSync(patchVersion: String, timestampMillis: Long) {
        prefs.edit()
            .putString(KEY_ACTIVE_PATCH, patchVersion.trim().ifEmpty { CoachSettings.DEFAULT_PATCH_VERSION })
            .putLong(KEY_LAST_SYNC_TS, timestampMillis)
            .apply()
        refreshState()
    }

    fun setTtsConfig(speechRate: Float, pitch: Float) {
        prefs.edit()
            .putFloat(KEY_TTS_SPEECH_RATE, speechRate.coerceIn(0.6f, 2.0f))
            .putFloat(KEY_TTS_PITCH, pitch.coerceIn(0.6f, 1.5f))
            .apply()
        refreshState()
    }

    private fun refreshState() {
        _settingsFlow.value = readSettingsSnapshot()
    }

    private fun readSettingsSnapshot(): CoachSettings {
        val provider = AiProvider.fromString(prefs.getString(KEY_PROVIDER, AiProvider.GEMINI.name))
        val rankTier = RankTier.fromString(prefs.getString(KEY_RANK_TIER, RankTier.GOLD.name))
        val highEloOverride = if (prefs.contains(KEY_HIGH_ELO_OVERRIDE)) {
            prefs.getBoolean(KEY_HIGH_ELO_OVERRIDE, rankTier.isHighElo)
        } else {
            null
        }
        val matchQueueMode = MatchQueueMode.fromString(
            prefs.getString(KEY_MATCH_QUEUE_MODE, MatchQueueMode.NORMAL.name)
        )
        val playstyleGoal = PlaystyleGoal.fromString(
            prefs.getString(KEY_PLAYSTYLE_GOAL, PlaystyleGoal.SAFE_2_STAR.name)
        )
        val overlayHudSize = OverlayHudSize.fromString(
            prefs.getString(KEY_OVERLAY_HUD_SIZE, OverlayHudSize.MEDIUM.name)
        )
        return CoachSettings(
            provider = provider,
            hasGeminiKey = !prefs.getString(KEY_GEMINI_API_KEY, null).isNullOrBlank(),
            hasOpenAiKey = !prefs.getString(KEY_OPENAI_API_KEY, null).isNullOrBlank(),
            geminiModel = prefs.getString(KEY_GEMINI_MODEL, AiProvider.GEMINI.defaultModel)
                ?.takeIf { it.isNotBlank() } ?: AiProvider.GEMINI.defaultModel,
            openAiModel = prefs.getString(KEY_OPENAI_MODEL, AiProvider.OPENAI.defaultModel)
                ?.takeIf { it.isNotBlank() } ?: AiProvider.OPENAI.defaultModel,
            rankTier = rankTier,
            highEloModeOverride = highEloOverride,
            matchQueueMode = matchQueueMode,
            playstyleGoal = playstyleGoal,
            overlayHudSize = overlayHudSize,
            metaDataUrl = prefs.getString(KEY_META_DATA_URL, CoachSettings.DEFAULT_META_DATA_URL)
                ?.takeIf { it.isNotBlank() && it != CoachSettings.LEGACY_PLACEHOLDER_META_DATA_URL }
                ?: CoachSettings.DEFAULT_META_DATA_URL,
            activePatchVersion = prefs.getString(KEY_ACTIVE_PATCH, CoachSettings.DEFAULT_PATCH_VERSION)
                ?.takeIf { it.isNotBlank() } ?: CoachSettings.DEFAULT_PATCH_VERSION,
            lastSyncTimestamp = prefs.getLong(KEY_LAST_SYNC_TS, 0L),
            ttsSpeechRate = prefs.getFloat(KEY_TTS_SPEECH_RATE, 1.15f).coerceIn(0.6f, 2.0f),
            ttsPitch = prefs.getFloat(KEY_TTS_PITCH, 1.0f).coerceIn(0.6f, 1.5f)
        )
    }

    private fun keyForProvider(provider: AiProvider): String = when (provider) {
        AiProvider.GEMINI -> KEY_GEMINI_API_KEY
        AiProvider.OPENAI -> KEY_OPENAI_API_KEY
    }

    companion object {
        const val PREFS_FILE_NAME: String = "tft_coach_secure_prefs"

        private const val KEY_PROVIDER = "ai_provider"
        private const val KEY_GEMINI_API_KEY = "api_key_gemini"
        private const val KEY_OPENAI_API_KEY = "api_key_openai"
        private const val KEY_GEMINI_MODEL = "model_gemini"
        private const val KEY_OPENAI_MODEL = "model_openai"
        private const val KEY_RANK_TIER = "user_rank_tier"
        private const val KEY_HIGH_ELO_OVERRIDE = "high_elo_override"
        private const val KEY_MATCH_QUEUE_MODE = "match_queue_mode"
        private const val KEY_PLAYSTYLE_GOAL = "playstyle_goal"
        private const val KEY_OVERLAY_HUD_SIZE = "overlay_hud_size"
        private const val KEY_META_DATA_URL = "meta_data_url"
        private const val KEY_ACTIVE_PATCH = "active_patch_version"
        private const val KEY_LAST_SYNC_TS = "last_sync_timestamp"
        private const val KEY_TTS_SPEECH_RATE = "tts_speech_rate"
        private const val KEY_TTS_PITCH = "tts_pitch"

        @Volatile
        private var instance: SecurePreferencesManager? = null

        fun getInstance(context: Context): SecurePreferencesManager {
            return instance ?: synchronized(this) {
                instance ?: SecurePreferencesManager(
                    createEncryptedPrefs(context.applicationContext)
                ).also { instance = it }
            }
        }

        private fun createEncryptedPrefs(appContext: Context): SharedPreferences {
            return try {
                openEncryptedSharedPreferences(appContext)
            } catch (_: GeneralSecurityException) {
                // Recover from corrupted Android KeyStore keyset (e.g., after OS upgrade or backup mismatch)
                resetCorruptedPrefsFile(appContext)
                openEncryptedSharedPreferences(appContext)
            } catch (_: java.io.IOException) {
                // Recover from corrupted Tink protobuf keyset file on OEM updates/backup restore
                resetCorruptedPrefsFile(appContext)
                openEncryptedSharedPreferences(appContext)
            }
        }

        private fun openEncryptedSharedPreferences(appContext: Context): SharedPreferences {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                appContext,
                PREFS_FILE_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }

        private fun resetCorruptedPrefsFile(appContext: Context) {
            appContext.deleteSharedPreferences(PREFS_FILE_NAME)
            val sharedPrefsDir = File(appContext.applicationInfo.dataDir, "shared_prefs")
            val legacyFile = File(sharedPrefsDir, "$PREFS_FILE_NAME.xml")
            if (legacyFile.exists()) {
                legacyFile.delete()
            }
        }
    }
}
