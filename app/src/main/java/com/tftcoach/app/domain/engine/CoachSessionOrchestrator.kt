package com.tftcoach.app.domain.engine

import androidx.compose.runtime.Immutable
import com.tftcoach.app.data.local.AppDatabase
import com.tftcoach.app.data.local.entity.AiLessonEntity
import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.data.local.entity.ItemEntity
import com.tftcoach.app.data.local.entity.MatchHistoryEntity
import com.tftcoach.app.data.local.entity.MetaCompEntity
import com.tftcoach.app.data.remote.client.UnifiedAiCoachClient
import com.tftcoach.app.data.security.SecurePreferencesManager
import com.tftcoach.app.domain.reflection.PostGameReflectionEngine
import com.tftcoach.app.domain.reflection.ReflectionResult
import com.tftcoach.app.domain.vision.CaptureEvent
import com.tftcoach.app.domain.vision.ContestedPoolSummary
import com.tftcoach.app.domain.vision.GameFrameObservation
import com.tftcoach.app.domain.vision.GamePhase
import com.tftcoach.app.service.ScreenCaptureCoordinator
import com.tftcoach.app.service.StreamingTTSManager
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified reactive snapshot of the active live coaching session consumed by both Main UI and
 * Read-Only Floating Tactical HUD Service.
 */
@Immutable
data class CoachSessionUiState(
    val isRunning: Boolean = false,
    val activeMatchId: String? = null,
    val selectedTargetComp: MetaCompEntity? = null,
    val latestObservation: GameFrameObservation? = null,
    val contestedSummary: ContestedPoolSummary = ContestedPoolSummary(),
    val tacticalPlan: TacticalPlanSnapshot? = null,
    val availableMetaComps: List<MetaCompEntity> = emptyList(),
    val activeLessons: List<AiLessonEntity> = emptyList(),
    val deepBrainState: DeepBrainState = DeepBrainState.Idle,
    val latestSubtitle: String = "",
    val lastSpokenAdvice: String = "",
    val recentAlerts: List<FastBrainAlert> = emptyList(),
    val snapshotsRecordedCount: Int = 0
)

/**
 * End-to-end live session coordinator wiring:
 * - Phase 3 [ScreenCaptureCoordinator] capture & scouting events
 * - Phase 4 [FastBrainEngine] (< 50ms local alerts), [TacticalSimulationEngine] (exact TFT
 *   shop/pool math & 3-round econ/XP/roll simulator), and [DeepBrainEngine] (Combat/Post-Scout Pre-fetching)
 * - Phase 1 Room DB (`match_history` + `round_snapshots` FK-verified recording)
 * - Phase 2 [StreamingTTSManager] voice playback & subtitle sync
 * - Phase 4 [PostGameReflectionEngine] automatic Top 5-8 self-learning & Top 1-4 lesson reinforcement
 */
class CoachSessionOrchestrator(
    private val database: AppDatabase,
    private val securePrefs: SecurePreferencesManager,
    private val aiClient: UnifiedAiCoachClient,
    private val ttsManager: StreamingTTSManager,
    private val captureCoordinator: ScreenCaptureCoordinator = ScreenCaptureCoordinator.Shared,
    val fastBrainEngine: FastBrainEngine = FastBrainEngine(),
    val tacticalSimulator: TacticalSimulationEngine = TacticalSimulationEngine(),
    val deepBrainEngine: DeepBrainEngine = DeepBrainEngine(
        database = database,
        securePrefs = securePrefs,
        aiClient = aiClient,
        ttsManager = ttsManager,
        tacticalSimulator = tacticalSimulator
    ),
    val reflectionEngine: PostGameReflectionEngine = PostGameReflectionEngine(
        database = database,
        aiClient = aiClient
    ),
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) : Closeable {

    private val closed = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + defaultDispatcher)
    private val matchLock = Any()
    private val catalogLock = Any()
    private val snapshotMutex = kotlinx.coroutines.sync.Mutex()

    private val _sessionState = MutableStateFlow(CoachSessionUiState())
    val sessionState: StateFlow<CoachSessionUiState> = _sessionState.asStateFlow()

    private var eventCollectorJob: Job? = null
    private var stateSyncJob: Job? = null
    private var activeMatchId: String? = null
    private var lastRecordedStage: String? = null
    private var lastAutoAdvisedStage: String? = null
    private var lastKnownLevel: Int = 1
    private var lastKnownHp: Int = 100
    private var previousStageHp: Int = 100
    private var lastHpStage: String? = null

    private var cachedMetaComps: List<MetaCompEntity> = emptyList()
    private var cachedChampions: List<ChampionEntity> = emptyList()
    private var cachedItems: List<ItemEntity> = emptyList()
    private var lastPlanInputsKey: String? = null

    /**
     * Starts observing capture events, TTS subtitles, Room meta/lessons, and DeepBrain state. Idempotent.
     */
    fun startListening() {
        if (closed.get() || eventCollectorJob?.isActive == true) return

        _sessionState.update { it.copy(isRunning = true) }

        stateSyncJob = scope.launch {
            launch {
                ttsManager.currentSubtitle.collect { subtitle ->
                    captureCoordinator.publishSubtitle(subtitle)
                    _sessionState.update { if (it.latestSubtitle == subtitle) it else it.copy(latestSubtitle = subtitle) }
                }
            }
            launch {
                ttsManager.lastSpokenText.collect { spoken ->
                    if (spoken.isNotBlank()) {
                        _sessionState.update { if (it.lastSpokenAdvice == spoken) it else it.copy(lastSpokenAdvice = spoken) }
                    }
                }
            }
            launch {
                deepBrainEngine.state.collect { deepState ->
                    _sessionState.update { if (it.deepBrainState == deepState) it else it.copy(deepBrainState = deepState) }
                }
            }
            launch {
                captureCoordinator.contestedPoolSummary.collect { summary ->
                    _sessionState.update { if (it.contestedSummary == summary) it else it.copy(contestedSummary = summary) }
                    recomputeTacticalPlan()
                }
            }
            launch {
                securePrefs.settingsFlow.collect { settings ->
                    ttsManager.applyVoiceSettings(settings.ttsSpeechRate, settings.ttsPitch)
                    recomputeTacticalPlan()
                }
            }
            launch(ioDispatcher) {
                database.metaCompDao().observeAll().collect { comps ->
                    synchronized(catalogLock) { cachedMetaComps = comps }
                    deepBrainEngine.invalidateCatalogCache()
                    _sessionState.update { it.copy(availableMetaComps = comps) }
                    recomputeTacticalPlan(force = true)
                }
            }
            launch(ioDispatcher) {
                database.championDao().observeAll().collect { champs ->
                    synchronized(catalogLock) { cachedChampions = champs }
                    deepBrainEngine.invalidateCatalogCache()
                    recomputeTacticalPlan(force = true)
                }
            }
            launch(ioDispatcher) {
                database.itemDao().observeAll().collect { items ->
                    synchronized(catalogLock) { cachedItems = items }
                    deepBrainEngine.invalidateCatalogCache()
                }
            }
            launch(ioDispatcher) {
                database.aiLessonDao().observeAllLessons().collect { lessons ->
                    val top6 = lessons.take(6)
                    _sessionState.update { if (it.activeLessons == top6) it else it.copy(activeLessons = top6) }
                }
            }
        }

        eventCollectorJob = scope.launch {
            captureCoordinator.captureEvents.collect { event ->
                handleCaptureEvent(event)
            }
        }
    }

    /**
     * Stops listening to live capture events (retaining historical match records in Room).
     */
    fun stopListening() {
        eventCollectorJob?.cancel()
        eventCollectorJob = null
        stateSyncJob?.cancel()
        stateSyncJob = null
        deepBrainEngine.resetForNewMatch()
        _sessionState.update { it.copy(isRunning = false, deepBrainState = DeepBrainState.Idle) }
    }

    /**
     * Selects a target [MetaCompEntity] for FastBrain shop alerts, Semi-Auto Scouting contested
     * counting, TacticalSimulationEngine roll odds, and DeepBrain tactical recommendations.
     */
    suspend fun selectTargetComp(metaComp: MetaCompEntity?) {
        val activePatch = securePrefs.currentSettings.activePatchVersion
        val (champions, comps, items) = withContext(ioDispatcher) {
            Triple(
                database.championDao().getAll(),
                database.metaCompDao().getTopCompsByPatch(patchVersion = activePatch, limit = 20),
                database.itemDao().getAll()
            )
        }
        synchronized(catalogLock) {
            cachedChampions = champions
            cachedMetaComps = comps
            cachedItems = items
        }
        fastBrainEngine.setTargetComp(metaComp, champions)
        val trackedIds = fastBrainEngine.currentTargetChampionIds()
        captureCoordinator.updateTrackedChampions(trackedIds)
        _sessionState.update {
            it.copy(
                selectedTargetComp = metaComp,
                availableMetaComps = comps
            )
        }
        recomputeTacticalPlan()
    }

    /**
     * Triggers an immediate live streaming tactical recommendation on demand.
     * Works both mid-match (using live OCR state) and before the first TFT frame is captured
     * (falling back to an opening-round plan tailored to the user's Rank & Target Comp).
     */
    fun requestLiveAdviceNow() {
        val liveObs = _sessionState.value.latestObservation
        val observation = if (liveObs != null) {
            liveObs
        } else {
            captureCoordinator.requestImmediateCapture()
            GameFrameObservation(
                timestampMillis = clockMillis(),
                stage = "2-1",
                gold = 10,
                level = 3,
                hp = 100,
                phase = GamePhase.PLANNING
            )
        }
        val reason = if (liveObs != null) {
            "Người chơi yêu cầu trực tiếp"
        } else {
            "Người chơi yêu cầu tư vấn nhanh định hướng đầu trận theo đội hình mục tiêu"
        }
        deepBrainEngine.streamLiveAdviceNow(
            observation = observation,
            contestedSummary = _sessionState.value.contestedSummary,
            targetComp = _sessionState.value.selectedTargetComp,
            reason = reason
        )
    }

    /**
     * Finalizes the active (or latest) match with placement 1..8:
     * - Top 1-4: Reinforces proven `ai_lessons` applied during this match.
     * - Top 5-8: Runs quantitative mistake diagnosis + LLM reflection automatically.
     */
    suspend fun finishMatchAndReflect(
        finalPlacement: Int,
        explicitMatchId: String? = null,
        compPlayedOverride: String? = null
    ): ReflectionResult {
        val resolvedMatchId = explicitMatchId ?: synchronized(matchLock) { activeMatchId }
            ?: return ReflectionResult.Failure(
                matchId = "",
                message = "Chưa có trận đấu nào đang ghi nhận để kết thúc."
            )

        val compName = compPlayedOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: _sessionState.value.selectedTargetComp?.compName
            ?: "Flex"
        val appliedLessons = deepBrainEngine.getAppliedLessonIdsInCurrentMatch()

        val result = reflectionEngine.recordPlacementAndReflect(
            matchId = resolvedMatchId,
            finalPlacement = finalPlacement,
            compPlayed = compName,
            appliedLessonIds = appliedLessons
        )

        if (explicitMatchId == null || explicitMatchId == synchronized(matchLock) { activeMatchId }) {
            resetLiveMatchTracking()
        }
        return result
    }

    fun resetLiveMatchTracking() {
        synchronized(matchLock) {
            activeMatchId = null
            lastRecordedStage = null
            lastAutoAdvisedStage = null
            lastKnownLevel = 1
            lastKnownHp = 100
            previousStageHp = 100
            lastHpStage = null
        }
        fastBrainEngine.resetForNewMatch()
        deepBrainEngine.resetForNewMatch()
        captureCoordinator.resetMatchSession()
        synchronized(matchLock) {
            lastPlanInputsKey = null
        }
        _sessionState.update {
            it.copy(
                activeMatchId = null,
                latestObservation = null,
                contestedSummary = ContestedPoolSummary(),
                tacticalPlan = null,
                recentAlerts = emptyList(),
                snapshotsRecordedCount = 0
            )
        }
    }

    internal suspend fun handleCaptureEvent(event: CaptureEvent) {
        when (event) {
            is CaptureEvent.FrameAnalyzed -> handleFrameAnalyzed(event)
            is CaptureEvent.OpponentScouted -> {
                _sessionState.update { it.copy(contestedSummary = event.contestedSummary) }
                val updatedPlan = recomputeTacticalPlan(force = true)
                val latestObs = _sessionState.value.latestObservation
                if (latestObs != null && updatedPlan != null) {
                    val pivotAlerts = fastBrainEngine.evaluate(
                        observation = latestObs,
                        isHighEloMode = securePrefs.currentSettings.isHighEloCoachEnabled,
                        tacticalPlan = updatedPlan
                    ).filter { it.type == FastAlertType.CONTESTED_PIVOT_WARNING }
                    if (pivotAlerts.isNotEmpty()) {
                        fastBrainEngine.dispatchAlerts(pivotAlerts, ttsManager)
                        _sessionState.update { state ->
                            state.copy(recentAlerts = (pivotAlerts + state.recentAlerts).take(MAX_RECENT_ALERTS))
                        }
                    }
                }
            }
            is CaptureEvent.ScoutingSessionFinished -> {
                _sessionState.update { it.copy(contestedSummary = event.contestedSummary) }
                recomputeTacticalPlan(force = true)
                val latestObs = _sessionState.value.latestObservation ?: return
                if (event.scoutedOpponentsCount > 0) {
                    deepBrainEngine.prefetchForNextRound(
                        observation = latestObs,
                        contestedSummary = event.contestedSummary,
                        targetComp = _sessionState.value.selectedTargetComp,
                        reason = "Vừa soi xong ${event.scoutedOpponentsCount} nhà đối thủ"
                    )
                }
            }
        }
    }

    private suspend fun handleFrameAnalyzed(event: CaptureEvent.FrameAnalyzed) {
        val obs = event.observation
        val hpDelta = synchronized(matchLock) {
            obs.level?.let { lastKnownLevel = it }
            val currentHp = obs.hp
            val currentStage = obs.stage
            if (currentHp != null) {
                if (!currentStage.isNullOrBlank() && currentStage != lastHpStage) {
                    previousStageHp = lastKnownHp
                    lastHpStage = currentStage
                }
                lastKnownHp = currentHp
            }
            lastKnownHp - previousStageHp
        }

        // Only emit latestObservation to UI StateFlow when observable gameplay telemetry changed
        _sessionState.update { prev ->
            if (isSameObservableTelemetry(prev.latestObservation, obs)) {
                prev
            } else {
                prev.copy(latestObservation = obs)
            }
        }

        // 0. Quantitative Tactical Simulation (< 2ms pure Kotlin, memoized across unchanged frames)
        val tacticalPlan = recomputeTacticalPlan(explicitObs = obs, recentHpDelta = hpDelta)

        // 1. FastBrainEngine (< 50ms local reflex rules including instant pivot & low-HP safety)
        val isHighElo = securePrefs.currentSettings.isHighEloCoachEnabled
        val fastAlerts = fastBrainEngine.evaluate(
            observation = obs,
            isHighEloMode = isHighElo,
            tacticalPlan = tacticalPlan
        )
        if (fastAlerts.isNotEmpty()) {
            fastBrainEngine.dispatchAlerts(fastAlerts, ttsManager)
            _sessionState.update { state ->
                state.copy(recentAlerts = (fastAlerts + state.recentAlerts).take(MAX_RECENT_ALERTS))
            }
        }

        // 2. Persist unique per-stage RoundSnapshot to Room DB (FK-verified, zero orphans)
        val stage = obs.stage
        if (!stage.isNullOrBlank() && stage != synchronized(matchLock) { lastRecordedStage }) {
            persistStageSnapshotAsync(obs, _sessionState.value.contestedSummary.totalContestedCopies)
        }

        // 3. DeepBrainEngine Combat Pre-fetching & Planning Round Immediate Delivery
        if (event.isPhaseTransitionToCombat) {
            deepBrainEngine.prefetchForNextRound(
                observation = obs,
                contestedSummary = _sessionState.value.contestedSummary,
                targetComp = _sessionState.value.selectedTargetComp,
                reason = "Vào giao tranh (Combat Pre-fetch)"
            )
        } else if (obs.phase == GamePhase.PLANNING && event.isStageChanged) {
            val delivered = deepBrainEngine.deliverPrefetchedForPlanningRound(obs.stage)
            val alreadyAdvisedThisStage = !stage.isNullOrBlank() &&
                stage == synchronized(matchLock) { lastAutoAdvisedStage }
            if (!delivered &&
                !stage.isNullOrBlank() &&
                !alreadyAdvisedThisStage &&
                captureCoordinator.isCoachingActive.value &&
                securePrefs.currentSettings.hasActiveProviderKey
            ) {
                synchronized(matchLock) { lastAutoAdvisedStage = stage }
                deepBrainEngine.streamLiveAdviceNow(
                    observation = obs,
                    contestedSummary = _sessionState.value.contestedSummary,
                    targetComp = _sessionState.value.selectedTargetComp,
                    reason = "Bắt đầu vòng chuẩn bị $stage"
                )
            } else if (delivered && !stage.isNullOrBlank()) {
                synchronized(matchLock) { lastAutoAdvisedStage = stage }
            }
        }
    }

    private fun isSameObservableTelemetry(
        prev: GameFrameObservation?,
        next: GameFrameObservation
    ): Boolean {
        if (prev == null) return false
        return prev.stage == next.stage &&
            prev.gold == next.gold &&
            prev.level == next.level &&
            prev.hp == next.hp &&
            prev.phase == next.phase &&
            prev.prepRemainingSeconds == next.prepRemainingSeconds &&
            prev.unslammedComponentCount == next.unslammedComponentCount &&
            prev.occupiedItemBenchCount == next.occupiedItemBenchCount &&
            prev.recognizedShopChampionIds() == next.recognizedShopChampionIds()
    }

    private fun recomputeTacticalPlan(
        explicitObs: GameFrameObservation? = null,
        recentHpDelta: Int = synchronized(matchLock) { lastKnownHp - previousStageHp },
        force: Boolean = false
    ): TacticalPlanSnapshot? {
        val currentState = _sessionState.value
        val obs = explicitObs ?: currentState.latestObservation ?: GameFrameObservation(
            timestampMillis = clockMillis(),
            stage = "2-1",
            gold = 10,
            level = 3,
            hp = 100,
            phase = GamePhase.PLANNING
        )
        val (comps, champs, items) = synchronized(catalogLock) {
            Triple(cachedMetaComps, cachedChampions, cachedItems)
        }
        val settings = securePrefs.currentSettings
        val inputsKey = buildString(96) {
            append(obs.stage).append('|')
            append(obs.gold).append('|')
            append(obs.level).append('|')
            append(obs.hp).append('|')
            append(obs.unslammedComponentCount).append('|')
            append(obs.recognizedShopChampionIds().joinToString(",")).append('|')
            append(currentState.contestedSummary.updatedAtMillis).append('|')
            append(currentState.selectedTargetComp?.compId).append('|')
            append(settings.rankTier.name).append('|')
            append(settings.isHighEloCoachEnabled).append('|')
            append(settings.matchQueueMode.name).append('|')
            append(settings.playstyleGoal.name).append('|')
            append(recentHpDelta).append('|')
            append(comps.size).append('|').append(champs.size)
        }

        if (!force && inputsKey == synchronized(matchLock) { lastPlanInputsKey } && currentState.tacticalPlan != null) {
            return currentState.tacticalPlan
        }

        val plan = tacticalSimulator.analyze(
            observation = obs,
            contestedSummary = currentState.contestedSummary,
            targetComp = currentState.selectedTargetComp,
            allMetaComps = comps,
            championsCatalog = champs,
            itemsCatalog = items,
            rankTier = settings.rankTier,
            isHighElo = settings.isHighEloCoachEnabled,
            queueMode = settings.matchQueueMode,
            playstyleGoal = settings.playstyleGoal,
            recentHpDelta = recentHpDelta
        )
        synchronized(matchLock) { lastPlanInputsKey = inputsKey }
        _sessionState.update { it.copy(tacticalPlan = plan) }
        return plan
    }

    private fun persistStageSnapshotAsync(
        observation: GameFrameObservation,
        contestedCount: Int
    ) {
        val stage = observation.stage ?: return
        scope.launch(ioDispatcher) {
            snapshotMutex.lock()
            try {
                if (synchronized(matchLock) { lastRecordedStage } == stage) {
                    return@launch
                }
                val matchId = ensureActiveMatchRecordLocked()
                val snapshot = observation.toRoundSnapshotEntity(
                    matchId = matchId,
                    fallbackLevel = lastKnownLevel,
                    fallbackHp = lastKnownHp,
                    contestedCount = contestedCount
                ) ?: return@launch

                database.roundSnapshotDao().insertSnapshotVerified(snapshot)
                synchronized(matchLock) {
                    lastRecordedStage = stage
                }
                _sessionState.update { state ->
                    state.copy(
                        activeMatchId = matchId,
                        snapshotsRecordedCount = state.snapshotsRecordedCount + 1
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Keep live coaching resilient even if a noisy OCR frame fails snapshot validation
            } finally {
                snapshotMutex.unlock()
            }
        }
    }

    private suspend fun ensureActiveMatchRecordLocked(): String {
        val existing = synchronized(matchLock) { activeMatchId }
        if (existing != null) return existing

        val settings = securePrefs.currentSettings
        val newMatchId = "match_${clockMillis()}_${UUID.randomUUID().toString().take(8)}"
        val matchEntity = MatchHistoryEntity(
            matchId = newMatchId,
            timestamp = clockMillis(),
            patchVersion = settings.activePatchVersion,
            userRank = settings.rankTier,
            finalPlacement = 0, // Ongoing match
            compPlayed = _sessionState.value.selectedTargetComp?.compName ?: "Flex",
            isAnalyzed = false
        )
        database.matchHistoryDao().upsertMatch(matchEntity)
        synchronized(matchLock) {
            activeMatchId = newMatchId
        }
        return newMatchId
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        stopListening()
        deepBrainEngine.close()
        scope.cancel()
    }

    companion object {
        private const val MAX_RECENT_ALERTS: Int = 12
    }
}
