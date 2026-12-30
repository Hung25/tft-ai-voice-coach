package com.tftcoach.app

import android.app.Application
import com.tftcoach.app.data.local.AppDatabase
import com.tftcoach.app.data.remote.client.UnifiedAiCoachClient
import com.tftcoach.app.data.remote.sync.DataSyncManager
import com.tftcoach.app.data.security.SecurePreferencesManager
import com.tftcoach.app.domain.engine.CoachSessionOrchestrator
import com.tftcoach.app.service.ScreenCaptureCoordinator
import com.tftcoach.app.service.StreamingTTSManager

/**
 * Lightweight manual dependency graph bound strictly to [Application] lifecycle.
 * Avoids heavy DI reflection/codegen frameworks to keep startup instant and Release APK < 25MB.
 */
class TftCoachApplication : Application() {

    private val databaseLazy = lazy { AppDatabase.getInstance(this) }
    val database: AppDatabase get() = databaseLazy.value

    private val securePrefsLazy = lazy { SecurePreferencesManager.getInstance(this) }
    val securePrefs: SecurePreferencesManager get() = securePrefsLazy.value

    private val aiClientLazy = lazy { UnifiedAiCoachClient(securePrefs = securePrefs) }
    val aiClient: UnifiedAiCoachClient get() = aiClientLazy.value

    private val dataSyncManagerLazy = lazy {
        DataSyncManager(
            context = this,
            database = database,
            securePrefs = securePrefs
        )
    }
    val dataSyncManager: DataSyncManager get() = dataSyncManagerLazy.value

    private val ttsManagerLazy = lazy {
        val initial = securePrefs.currentSettings
        StreamingTTSManager(
            context = this,
            initialSpeechRate = initial.ttsSpeechRate,
            initialPitch = initial.ttsPitch
        )
    }
    val ttsManager: StreamingTTSManager get() = ttsManagerLazy.value

    val captureCoordinator: ScreenCaptureCoordinator
        get() = ScreenCaptureCoordinator.Shared

    private val sessionOrchestratorLazy = lazy {
        CoachSessionOrchestrator(
            database = database,
            securePrefs = securePrefs,
            aiClient = aiClient,
            ttsManager = ttsManager,
            captureCoordinator = captureCoordinator
        )
    }
    val sessionOrchestrator: CoachSessionOrchestrator get() = sessionOrchestratorLazy.value

    /**
     * Stops the session orchestrator only if it was actually initialized (avoids forcing lazy
     * KeyStore / TTS initialization during service teardown or Robolectric test cleanup).
     */
    fun stopSessionOrchestratorIfInitialized() {
        if (sessionOrchestratorLazy.isInitialized()) {
            sessionOrchestratorLazy.value.stopListening()
        }
    }

    /**
     * Handles quick "Hỏi AI ngay" actions triggered from PiP RemoteActions or Notification buttons.
     * Provides spoken guidance when API key or initial TFT frame is not yet ready.
     */
    fun requestLiveAdviceFromQuickAction() {
        if (!sessionOrchestratorLazy.isInitialized()) {
            captureCoordinator.requestImmediateCapture()
            return
        }
        val settings = securePrefs.currentSettings
        if (!settings.hasActiveProviderKey) {
            ttsManager.speakUrgent("Chưa nhập API Key ${settings.provider.displayName} trong phần Cài đặt.")
            return
        }
        val orchestrator = sessionOrchestratorLazy.value
        if (orchestrator.sessionState.value.latestObservation == null) {
            captureCoordinator.requestImmediateCapture()
            ttsManager.speakUrgent("Đang quét màn hình trận đấu, đợi vài giây rồi hỏi lại nhé.")
            return
        }
        orchestrator.requestLiveAdviceNow()
    }

    override fun onTerminate() {
        if (sessionOrchestratorLazy.isInitialized()) {
            sessionOrchestratorLazy.value.close()
        }
        if (ttsManagerLazy.isInitialized()) {
            ttsManagerLazy.value.release()
        }
        super.onTerminate()
    }
}
