package com.tftcoach.app.ui

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.tftcoach.app.TftCoachApplication
import com.tftcoach.app.data.local.AppDatabase
import com.tftcoach.app.data.local.entity.AiLessonEntity
import com.tftcoach.app.data.local.entity.MetaCompEntity
import com.tftcoach.app.data.local.model.MatchWithSnapshots
import com.tftcoach.app.data.local.model.RankTier
import com.tftcoach.app.data.remote.client.AiModelDiscoverer
import com.tftcoach.app.data.remote.client.AiModelDiscoveryService
import com.tftcoach.app.data.remote.client.ModelDiscoveryResult
import com.tftcoach.app.data.remote.sync.DataSyncManager
import com.tftcoach.app.data.remote.sync.SyncResult
import com.tftcoach.app.data.security.AiProvider
import com.tftcoach.app.data.security.CoachSettings
import com.tftcoach.app.data.security.MatchQueueMode
import com.tftcoach.app.data.security.OverlayHudSize
import com.tftcoach.app.data.security.PlaystyleGoal
import com.tftcoach.app.data.security.SecurePreferencesManager
import com.tftcoach.app.domain.engine.CoachSessionOrchestrator
import com.tftcoach.app.domain.engine.CoachSessionUiState
import com.tftcoach.app.domain.reflection.ReflectionResult
import com.tftcoach.app.domain.vision.ScreenCaptureState
import com.tftcoach.app.service.ScreenCaptureCoordinator
import com.tftcoach.app.service.StreamingTTSManager
import com.tftcoach.app.service.TtsState
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Immutable UI state backing [com.tftcoach.app.ui.screens.MainScreen].
 * Raw API keys are intentionally excluded (read/written directly via [SecurePreferencesManager]).
 */
@Immutable
data class MainUiState(
    val settings: CoachSettings = CoachSettings(),
    val captureState: ScreenCaptureState = ScreenCaptureState.Idle,
    val isCoachingActive: Boolean = true,
    val isManualScoutingActive: Boolean = false,
    val sessionState: CoachSessionUiState = CoachSessionUiState(),
    val ttsState: TtsState = TtsState.Initializing,
    val championsCount: Int = 0,
    val itemsCount: Int = 0,
    val metaComps: List<MetaCompEntity> = emptyList(),
    val matchesWithSnapshots: List<MatchWithSnapshots> = emptyList(),
    val aiLessons: List<AiLessonEntity> = emptyList(),
    val isSyncingMeta: Boolean = false,
    val isDiscoveringModel: Boolean = false,
    val discoveredModelsByProvider: Map<AiProvider, List<String>> = emptyMap(),
    val verifiedModelStatus: String? = null,
    val modelDiscoveryError: String? = null,
    val isAnalyzingMatchId: String? = null,
    val statusBannerMessage: String? = null
) {
    val activeDiscoveredModels: List<String>
        get() = discoveredModelsByProvider[settings.provider].orEmpty()

    val completedMatches: List<MatchWithSnapshots>
        get() = matchesWithSnapshots.filter { it.match.finalPlacement in 1..8 }

    val top4RatePercent: Int
        get() {
            val done = completedMatches
            if (done.isEmpty()) return 0
            val top4 = done.count { it.match.finalPlacement in 1..4 }
            return ((top4 * 100.0) / done.size).roundToInt()
        }

    val top1Count: Int
        get() = completedMatches.count { it.match.finalPlacement == 1 }

    val averagePlacement: Double?
        get() {
            val done = completedMatches
            if (done.isEmpty()) return null
            return done.map { it.match.finalPlacement }.average()
        }

    val pendingLossCount: Int
        get() = matchesWithSnapshots.count {
            it.match.isLossEligibleForReflection && it.snapshots.isNotEmpty()
        }
}

private data class RuntimeControlsSnapshot(
    val settings: CoachSettings,
    val captureState: ScreenCaptureState,
    val isCoachingActive: Boolean,
    val isManualScoutingActive: Boolean,
    val ttsState: TtsState
)

private data class DatabaseSummarySnapshot(
    val championsCount: Int,
    val itemsCount: Int,
    val metaComps: List<MetaCompEntity>,
    val matchesWithSnapshots: List<MatchWithSnapshots>,
    val aiLessons: List<AiLessonEntity>
)

class MainViewModel(
    private val database: AppDatabase,
    private val securePrefs: SecurePreferencesManager,
    private val dataSyncManager: DataSyncManager,
    private val ttsManager: StreamingTTSManager,
    private val captureCoordinator: ScreenCaptureCoordinator,
    private val sessionOrchestrator: CoachSessionOrchestrator,
    private val modelDiscoveryService: AiModelDiscoverer = AiModelDiscoveryService(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

    private var modelDiscoveryJob: Job? = null

    private val _uiState = MutableStateFlow(
        MainUiState(
            settings = securePrefs.currentSettings,
            captureState = captureCoordinator.captureState.value,
            isCoachingActive = captureCoordinator.isCoachingActive.value,
            isManualScoutingActive = captureCoordinator.isManualScoutingActive.value,
            sessionState = sessionOrchestrator.sessionState.value,
            ttsState = ttsManager.ttsState.value
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        observeReactiveStreams()
        restoreCacheIfEmpty()
    }

    private fun observeReactiveStreams() {
        // Pipeline 1: Settings, capture controls, and TTS status batched into 1 atomic UI update.
        viewModelScope.launch {
            combine(
                securePrefs.settingsFlow,
                captureCoordinator.captureState,
                captureCoordinator.isCoachingActive,
                captureCoordinator.isManualScoutingActive,
                ttsManager.ttsState
            ) { settings, capState, coachingActive, scoutingActive, tts ->
                RuntimeControlsSnapshot(
                    settings = settings,
                    captureState = capState,
                    isCoachingActive = coachingActive,
                    isManualScoutingActive = scoutingActive,
                    ttsState = tts
                )
            }
                .distinctUntilChanged()
                .collect { runtime ->
                    _uiState.update {
                        if (it.settings == runtime.settings &&
                            it.captureState == runtime.captureState &&
                            it.isCoachingActive == runtime.isCoachingActive &&
                            it.isManualScoutingActive == runtime.isManualScoutingActive &&
                            it.ttsState == runtime.ttsState
                        ) {
                            it
                        } else {
                            it.copy(
                                settings = runtime.settings,
                                captureState = runtime.captureState,
                                isCoachingActive = runtime.isCoachingActive,
                                isManualScoutingActive = runtime.isManualScoutingActive,
                                ttsState = runtime.ttsState
                            )
                        }
                    }
                }
        }

        // Pipeline 2: Live coaching session snapshot (already deduplicated by CoachSessionOrchestrator).
        viewModelScope.launch {
            sessionOrchestrator.sessionState.collect { session ->
                _uiState.update { current ->
                    if (current.sessionState == session) current else current.copy(sessionState = session)
                }
            }
        }

        // Pipeline 3: Batched Room DB streams using SQL COUNT(*) for champions & items (zero full-table row loads).
        viewModelScope.launch {
            combine(
                database.championDao().observeCount(),
                database.itemDao().observeCount(),
                database.metaCompDao().observeAll(),
                database.matchHistoryDao().observeAllMatchesWithSnapshots(),
                database.aiLessonDao().observeAllLessons()
            ) { champsCount, itemsCount, comps, matches, lessons ->
                DatabaseSummarySnapshot(
                    championsCount = champsCount,
                    itemsCount = itemsCount,
                    metaComps = comps,
                    matchesWithSnapshots = matches,
                    aiLessons = lessons
                )
            }
                .distinctUntilChanged()
                .collect { db ->
                    _uiState.update {
                        it.copy(
                            championsCount = db.championsCount,
                            itemsCount = db.itemsCount,
                            metaComps = db.metaComps,
                            matchesWithSnapshots = db.matchesWithSnapshots,
                            aiLessons = db.aiLessons
                        )
                    }
                }
        }
    }

    private fun restoreCacheIfEmpty() {
        viewModelScope.launch(ioDispatcher) {
            dataSyncManager.restoreFromCacheIfDatabaseEmpty()
        }
    }

    // -------------------------------------------------------------------------
    // Settings & Auto Model Discovery Actions
    // -------------------------------------------------------------------------

    fun selectProvider(provider: AiProvider) {
        securePrefs.setProvider(provider)
        _uiState.update { it.copy(verifiedModelStatus = null, modelDiscoveryError = null) }
    }

    /**
     * Encrypts and stores the user's API key, then automatically discovers and verifies
     * the fastest working text model available on that key.
     */
    fun saveApiKey(provider: AiProvider, rawKey: String, autoDiscoverModel: Boolean = true) {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) {
            setStatusBanner("Vui lòng nhập API Key hợp lệ.")
            return
        }
        securePrefs.setApiKey(provider, trimmed)
        _uiState.update { it.copy(verifiedModelStatus = null, modelDiscoveryError = null) }

        if (autoDiscoverModel) {
            discoverWorkingModel(provider = provider, explicitApiKey = trimmed)
        } else {
            setStatusBanner("Đã mã hóa và lưu API Key ${provider.displayName} an toàn.")
        }
    }

    fun discoverWorkingModel(
        provider: AiProvider = _uiState.value.settings.provider,
        explicitApiKey: String? = null
    ) {
        val key = (explicitApiKey ?: securePrefs.getApiKey(provider))?.trim()
        if (key.isNullOrEmpty()) {
            setStatusBanner("Vui lòng lưu API Key ${provider.displayName} trước khi dò model.")
            return
        }

        modelDiscoveryJob?.cancel()
        modelDiscoveryJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDiscoveringModel = true,
                    verifiedModelStatus = null,
                    modelDiscoveryError = null
                )
            }

            val currentPreferred = when (provider) {
                AiProvider.GEMINI -> securePrefs.currentSettings.geminiModel
                AiProvider.OPENAI -> securePrefs.currentSettings.openAiModel
            }

            val result = modelDiscoveryService.discoverAndVerifyModel(
                provider = provider,
                apiKey = key,
                preferredModel = currentPreferred
            )

            when (result) {
                is ModelDiscoveryResult.Success -> {
                    securePrefs.setModel(provider, result.selectedModel)
                    val verifiedNote = "Đã kết nối • ${result.selectedModel} (${result.latencyMs}ms)"
                    _uiState.update { state ->
                        state.copy(
                            isDiscoveringModel = false,
                            discoveredModelsByProvider = state.discoveredModelsByProvider +
                                (provider to result.availableModels),
                            verifiedModelStatus = verifiedNote,
                            modelDiscoveryError = null,
                            statusBannerMessage = "Đã lưu khóa & tự chọn model dùng được: ${result.selectedModel} (${result.latencyMs}ms)"
                        )
                    }
                }
                is ModelDiscoveryResult.AuthError -> {
                    _uiState.update { state ->
                        state.copy(
                            isDiscoveringModel = false,
                            verifiedModelStatus = null,
                            modelDiscoveryError = result.message,
                            statusBannerMessage = result.message
                        )
                    }
                }
                is ModelDiscoveryResult.QuotaOrUnavailable -> {
                    _uiState.update { state ->
                        state.copy(
                            isDiscoveringModel = false,
                            discoveredModelsByProvider = if (result.availableModels.isNotEmpty()) {
                                state.discoveredModelsByProvider + (provider to result.availableModels)
                            } else {
                                state.discoveredModelsByProvider
                            },
                            verifiedModelStatus = null,
                            modelDiscoveryError = result.message,
                            statusBannerMessage = result.message
                        )
                    }
                }
                is ModelDiscoveryResult.NetworkError -> {
                    _uiState.update { state ->
                        state.copy(
                            isDiscoveringModel = false,
                            verifiedModelStatus = null,
                            modelDiscoveryError = result.message,
                            statusBannerMessage = result.message
                        )
                    }
                }
            }
        }
    }

    fun clearApiKey(provider: AiProvider) {
        modelDiscoveryJob?.cancel()
        securePrefs.clearApiKey(provider)
        _uiState.update { state ->
            state.copy(
                isDiscoveringModel = false,
                discoveredModelsByProvider = state.discoveredModelsByProvider - provider,
                verifiedModelStatus = null,
                modelDiscoveryError = null,
                statusBannerMessage = "Đã xóa API Key ${provider.displayName}."
            )
        }
    }

    fun saveModel(provider: AiProvider, modelName: String) {
        val resolved = modelName.trim().removePrefix("models/").ifEmpty { provider.defaultModel }
        securePrefs.setModel(provider, resolved)
        _uiState.update {
            it.copy(
                verifiedModelStatus = "Đang chọn: $resolved",
                modelDiscoveryError = null,
                statusBannerMessage = "Đã cập nhật model: $resolved"
            )
        }
    }

    fun selectRankTier(rankTier: RankTier) {
        securePrefs.setRankTier(rankTier)
    }

    fun setHighEloOverride(enabled: Boolean?) {
        securePrefs.setHighEloModeOverride(enabled)
    }

    fun selectMatchQueueMode(mode: MatchQueueMode) {
        securePrefs.setMatchQueueMode(mode)
    }

    fun selectPlaystyleGoal(goal: PlaystyleGoal) {
        securePrefs.setPlaystyleGoal(goal)
    }

    fun selectOverlayHudSize(size: OverlayHudSize) {
        securePrefs.setOverlayHudSize(size)
    }

    fun updateTtsConfig(speechRate: Float, pitch: Float) {
        securePrefs.setTtsConfig(speechRate, pitch)
        ttsManager.applyVoiceSettings(speechRate, pitch)
    }

    fun saveMetaDataUrl(url: String) {
        securePrefs.setMetaDataUrl(url)
    }

    fun syncMetaData(customUrl: String? = null) {
        if (_uiState.value.isSyncingMeta) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncingMeta = true, statusBannerMessage = null) }
            val result = dataSyncManager.syncMetaData(customUrl)
            val message = when (result) {
                is SyncResult.Success ->
                    "Đồng bộ Patch ${result.patchVersion} thành công: ${result.championsCount} tướng, ${result.itemsCount} trang bị, ${result.compsCount} đội hình."
                is SyncResult.LoadedFromCache ->
                    "Mất mạng (${result.networkErrorMessage}). Đã tải từ bộ nhớ đệm Patch ${result.patchVersion}."
                is SyncResult.Failure ->
                    "Đồng bộ Meta thất bại: ${result.message}"
            }
            _uiState.update { it.copy(isSyncingMeta = false, statusBannerMessage = message) }
        }
    }

    // -------------------------------------------------------------------------
    // Live Coach & Tactical Actions
    // -------------------------------------------------------------------------

    fun selectTargetComp(comp: MetaCompEntity?) {
        viewModelScope.launch {
            sessionOrchestrator.selectTargetComp(comp)
            val msg = if (comp != null) {
                "Đã khóa mục tiêu: ${comp.compName} (Roll cấp ${comp.rollLevel})."
            } else {
                "Đã bỏ chọn đội hình mục tiêu (Chơi Flex)."
            }
            setStatusBanner(msg)
        }
    }

    fun onCoachServicesStarted() {
        sessionOrchestrator.startListening()
        captureCoordinator.setCoachingActive(true)
        setStatusBanner("Đã bật HLV Giọng nói (Chế độ Chỉ Đọc an toàn).")
    }

    fun onCoachServicesStopped() {
        sessionOrchestrator.stopListening()
        captureCoordinator.setCoachingActive(false)
        ttsManager.clearCurrentSubtitle()
        setStatusBanner("Đã dừng dịch vụ HLV Giọng nói.")
    }

    fun toggleCoachingActive() {
        val next = !captureCoordinator.isCoachingActive.value
        captureCoordinator.setCoachingActive(next)
        if (!next) {
            ttsManager.clearCurrentSubtitle()
        }
    }

    fun toggleManualScouting() {
        val next = !captureCoordinator.isManualScoutingActive.value
        if (next && !captureCoordinator.isCoachingActive.value) {
            captureCoordinator.setCoachingActive(true)
        }
        captureCoordinator.setManualScoutingActive(next)
    }

    fun requestLiveAdviceNow() {
        if (!_uiState.value.settings.hasActiveProviderKey) {
            setStatusBanner("Chưa có API Key cho ${_uiState.value.settings.provider.displayName}. Vào Cài đặt để dán khóa.")
            return
        }
        // Ensure orchestrator collects TTS subtitles & DeepBrain state even when testing before Start Coach
        sessionOrchestrator.startListening()
        sessionOrchestrator.requestLiveAdviceNow()
    }

    fun showStatusMessage(message: String) {
        setStatusBanner(message)
    }

    fun testVoicePlayback() {
        ttsManager.speakUrgent("Loa tiếng Việt đã sẵn sàng, chúc bạn leo rank vui vẻ!")
    }

    // -------------------------------------------------------------------------
    // Match History & Post-Game Reflection Actions
    // -------------------------------------------------------------------------

    fun submitMatchPlacementAndReflect(
        matchId: String,
        finalPlacement: Int,
        compPlayed: String
    ) {
        if (_uiState.value.isAnalyzingMatchId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(isAnalyzingMatchId = matchId) }
            val result = sessionOrchestrator.finishMatchAndReflect(
                finalPlacement = finalPlacement,
                explicitMatchId = matchId,
                compPlayedOverride = compPlayed
            )
            applyReflectionBanner(result)
        }
    }

    fun analyzeStoredLossMatch(matchId: String) {
        if (_uiState.value.isAnalyzingMatchId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(isAnalyzingMatchId = matchId) }
            val result = sessionOrchestrator.reflectionEngine.analyzeLosingMatch(matchId)
            applyReflectionBanner(result)
        }
    }

    fun analyzeAllPendingLosses() {
        if (_uiState.value.isAnalyzingMatchId != null) return
        if (!_uiState.value.settings.hasActiveProviderKey) {
            setStatusBanner("Chưa có API Key để phân tích trận thua. Vào Cài đặt nhập khóa trước.")
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isAnalyzingMatchId = "BATCH") }
            val results = sessionOrchestrator.reflectionEngine.analyzePendingLosses(maxMatches = 5)
            val totalSaved = results.filterIsInstance<ReflectionResult.Success>().sumOf { it.savedLessons.size }
            val failed = results.filterIsInstance<ReflectionResult.Failure>().firstOrNull()
            val msg = when {
                totalSaved > 0 -> "Đã tự học xong ${results.count { it is ReflectionResult.Success }} trận thua và lưu $totalSaved bài học mới!"
                failed != null -> "Phân tích lỗi: ${failed.message}"
                else -> "Không có trận thua Top 5–8 nào còn chờ phân tích."
            }
            _uiState.update { it.copy(isAnalyzingMatchId = null, statusBannerMessage = msg) }
        }
    }

    fun deleteMatch(matchId: String) {
        viewModelScope.launch(ioDispatcher) {
            database.matchHistoryDao().deleteMatchById(matchId)
        }
    }

    fun deleteLesson(lessonId: Long) {
        viewModelScope.launch(ioDispatcher) {
            database.aiLessonDao().deleteById(lessonId)
        }
    }

    fun dismissStatusBanner() {
        _uiState.update { it.copy(statusBannerMessage = null) }
    }

    private fun setStatusBanner(message: String) {
        _uiState.update { it.copy(statusBannerMessage = message) }
    }

    private fun applyReflectionBanner(result: ReflectionResult) {
        val message = when (result) {
            is ReflectionResult.Success ->
                "Đã tự học ${result.savedLessons.size} bài học mới: ${result.summary}"
            is ReflectionResult.Skipped ->
                result.reason
            is ReflectionResult.Failure ->
                "Phân tích trận thua lỗi: ${result.message}"
        }
        _uiState.update { it.copy(isAnalyzingMatchId = null, statusBannerMessage = message) }
    }

    companion object {
        fun provideFactory(app: TftCoachApplication): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return MainViewModel(
                        database = app.database,
                        securePrefs = app.securePrefs,
                        dataSyncManager = app.dataSyncManager,
                        ttsManager = app.ttsManager,
                        captureCoordinator = app.captureCoordinator,
                        sessionOrchestrator = app.sessionOrchestrator,
                        modelDiscoveryService = app.modelDiscoveryService
                    ) as T
                }
            }
    }
}
