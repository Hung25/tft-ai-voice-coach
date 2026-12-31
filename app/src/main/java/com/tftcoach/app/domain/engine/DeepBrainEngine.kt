package com.tftcoach.app.domain.engine

import com.tftcoach.app.data.local.AppDatabase
import com.tftcoach.app.data.local.entity.MetaCompEntity
import com.tftcoach.app.data.remote.client.UnifiedAiCoachClient
import com.tftcoach.app.data.remote.model.AiStreamEvent
import com.tftcoach.app.data.security.SecurePreferencesManager
import com.tftcoach.app.domain.vision.ContestedPoolSummary
import com.tftcoach.app.domain.vision.GameFrameObservation
import com.tftcoach.app.service.StreamingTTSManager
import java.io.Closeable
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Operational state of [DeepBrainEngine] exposed to Floating Overlay and Main Dashboard UI.
 */
sealed interface DeepBrainState {
    data object Idle : DeepBrainState

    data class Prefetching(
        val stage: String,
        val reason: String
    ) : DeepBrainState

    data class PrefetchedReady(
        val stage: String,
        val adviceText: String,
        val appliedLessonsCount: Int,
        val readyAtMillis: Long
    ) : DeepBrainState

    data class StreamingLive(
        val stage: String
    ) : DeepBrainState

    data class Error(
        val message: String
    ) : DeepBrainState
}

/**
 * Cached tactical command generated ahead of time during Combat or immediately after Scouting.
 */
data class PrefetchedAdvice(
    val sourceStage: String,
    val triggerContext: String,
    val fullAdviceText: String,
    val appliedLessonsCount: Int,
    val createdAtMillis: Long
)

/**
 * "Não Sâu" — Streaming Tactical AI Engine with Combat & Post-Scout Pre-fetching.
 *
 * Pre-fetching Flow (< 1.5s latency target, near-0ms delivery at planning start):
 * 1. The instant combat starts OR the player finishes Semi-Auto Scouting, [prefetchForNextRound]
 *    gathers the current [GameFrameObservation], [ContestedPoolSummary], relevant [MetaCompEntity]
 *    lines, and up to 3 relevant `ai_lessons` from Room DB (`Dispatchers.IO`) and starts streaming
 *    from Gemini / OpenAI ahead of time.
 * 2. When the next Planning round begins ([deliverPrefetchedForPlanningRound]):
 *    - If pre-fetch already completed -> immediately queues the ready advice into [StreamingTTSManager].
 *    - If pre-fetch is still streaming in flight -> flips live-pipe mode on, immediately flushes
 *      already-buffered text to [StreamingTTSManager], and streams remaining SSE chunks live!
 */
class DeepBrainEngine(
    private val database: AppDatabase,
    private val securePrefs: SecurePreferencesManager,
    private val aiClient: UnifiedAiCoachClient,
    private val ttsManager: StreamingTTSManager,
    private val contextBuilder: TacticalContextBuilder = TacticalContextBuilder(),
    private val tacticalSimulator: TacticalSimulationEngine = TacticalSimulationEngine(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) : Closeable {

    private data class CachedCatalogSnapshot(
        val patchVersion: String,
        val comps: List<MetaCompEntity>,
        val champions: List<com.tftcoach.app.data.local.entity.ChampionEntity>,
        val items: List<com.tftcoach.app.data.local.entity.ItemEntity>,
        val loadedAtMillis: Long
    )

    private val closed = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + defaultDispatcher)
    private val stateLock = Any()

    private val _state = MutableStateFlow<DeepBrainState>(DeepBrainState.Idle)
    val state: StateFlow<DeepBrainState> = _state.asStateFlow()

    private val _lastDeliveredAdvice = MutableStateFlow("")
    val lastDeliveredAdvice: StateFlow<String> = _lastDeliveredAdvice.asStateFlow()

    private val appliedLessonIdsInMatch = LinkedHashSet<Long>()

    @Volatile
    private var cachedCatalog: CachedCatalogSnapshot? = null

    private var activeJob: Job? = null
    private var activePrefetchDedupeKey: String? = null
    private var prefetchedAdvice: PrefetchedAdvice? = null

    // Supports seamless handoff if Planning starts while Combat pre-fetch is still streaming SSE
    private var inFlightBuffer: StringBuilder? = null
    private var inFlightLivePipeEnabled: Boolean = false
    private var inFlightStage: String? = null

    fun invalidateCatalogCache() {
        cachedCatalog = null
    }

    fun getAppliedLessonIdsInCurrentMatch(): Set<Long> = synchronized(stateLock) {
        appliedLessonIdsInMatch.toSet()
    }

    /**
     * Launches background Combat / Post-Scout Pre-fetching so the next round's tactical command
     * is ready before the planning timer even starts.
     */
    fun prefetchForNextRound(
        observation: GameFrameObservation,
        contestedSummary: ContestedPoolSummary,
        targetComp: MetaCompEntity?,
        reason: String
    ) {
        if (closed.get()) return
        val stage = observation.stage?.takeIf { it.isNotBlank() } ?: "unknown"
        val dedupeKey = "$stage:${contestedSummary.updatedAtMillis}:${targetComp?.compId.orEmpty()}"

        synchronized(stateLock) {
            if (dedupeKey == activePrefetchDedupeKey && (activeJob?.isActive == true || prefetchedAdvice != null)) {
                return
            }
            activePrefetchDedupeKey = dedupeKey
            prefetchedAdvice = null
            activeJob?.cancel()

            val buffer = StringBuilder(256)
            inFlightBuffer = buffer
            inFlightLivePipeEnabled = false
            inFlightStage = stage
            _state.value = DeepBrainState.Prefetching(stage = stage, reason = reason)

            activeJob = scope.launch {
                runPrefetchStream(
                    observation = observation,
                    contestedSummary = contestedSummary,
                    targetComp = targetComp,
                    reason = reason,
                    stage = stage,
                    buffer = buffer
                )
            }
        }
    }

    /**
     * Called the instant a new Planning round begins.
     * Delivers ready pre-fetched advice immediately (< 10ms) OR attaches live SSE piping if the
     * pre-fetch request is still mid-stream.
     *
     * @return true if pre-fetched / in-flight advice was delivered or attached; false if nothing cached.
     */
    fun deliverPrefetchedForPlanningRound(newStage: String?): Boolean {
        if (closed.get()) return false
        val readyToSpeak: PrefetchedAdvice?
        val bufferedMidStream: String?

        synchronized(stateLock) {
            val cached = prefetchedAdvice
            val now = clockMillis()
            if (cached != null && (now - cached.createdAtMillis) <= MAX_PREFETCH_AGE_MS) {
                readyToSpeak = cached
                prefetchedAdvice = null
                bufferedMidStream = null
            } else if (activeJob?.isActive == true && inFlightBuffer != null) {
                // Pre-fetch is still streaming: switch seamlessly to live TTS streaming!
                readyToSpeak = null
                inFlightLivePipeEnabled = true
                bufferedMidStream = inFlightBuffer?.toString().orEmpty()
                inFlightBuffer?.setLength(0)
                _state.value = DeepBrainState.StreamingLive(stage = newStage ?: inFlightStage ?: "unknown")
            } else {
                prefetchedAdvice = null
                readyToSpeak = null
                bufferedMidStream = null
            }
        }

        if (readyToSpeak != null) {
            _lastDeliveredAdvice.value = readyToSpeak.fullAdviceText
            ttsManager.speakQueued(readyToSpeak.fullAdviceText)
            _state.value = DeepBrainState.Idle
            return true
        }

        if (bufferedMidStream != null) {
            ttsManager.beginStreamSession()
            if (bufferedMidStream.isNotEmpty()) {
                ttsManager.enqueueStreamChunk(bufferedMidStream)
            }
            return true
        }
        return false
    }

    /**
     * Immediately streams live tactical advice straight into [StreamingTTSManager] (used on manual
     * request or when entering a round without a pre-fetched cache).
     */
    fun streamLiveAdviceNow(
        observation: GameFrameObservation,
        contestedSummary: ContestedPoolSummary,
        targetComp: MetaCompEntity?,
        reason: String = "Yêu cầu trực tiếp"
    ) {
        if (closed.get()) return
        val stage = observation.stage?.takeIf { it.isNotBlank() } ?: "unknown"

        synchronized(stateLock) {
            activeJob?.cancel()
            prefetchedAdvice = null
            inFlightBuffer = null
            inFlightLivePipeEnabled = false
            inFlightStage = stage
            _state.value = DeepBrainState.StreamingLive(stage = stage)

            activeJob = scope.launch {
                try {
                    val bundle = assembleContextFromDb(
                        observation = observation,
                        contestedSummary = contestedSummary,
                        targetComp = targetComp,
                        reason = reason
                    )
                    val terminal = ttsManager.consumeAiStream(aiClient.streamAdvice(bundle.request))
                    when (terminal) {
                        is AiStreamEvent.Completed -> {
                            _lastDeliveredAdvice.value = terminal.fullText.trim()
                            _state.value = DeepBrainState.Idle
                        }
                        is AiStreamEvent.Error -> {
                            _state.value = DeepBrainState.Error(terminal.message)
                        }
                        else -> _state.value = DeepBrainState.Idle
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    _state.value = DeepBrainState.Error(
                        e.localizedMessage ?: "Không thể gọi AI Coach."
                    )
                }
            }
        }
    }

    fun getPrefetchedAdviceSnapshot(): PrefetchedAdvice? = synchronized(stateLock) { prefetchedAdvice }

    fun resetForNewMatch() {
        synchronized(stateLock) {
            activeJob?.cancel()
            activeJob = null
            activePrefetchDedupeKey = null
            prefetchedAdvice = null
            inFlightBuffer = null
            inFlightLivePipeEnabled = false
            inFlightStage = null
            appliedLessonIdsInMatch.clear()
        }
        _state.value = DeepBrainState.Idle
        _lastDeliveredAdvice.value = ""
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        resetForNewMatch()
        scope.cancel()
    }

    private suspend fun runPrefetchStream(
        observation: GameFrameObservation,
        contestedSummary: ContestedPoolSummary,
        targetComp: MetaCompEntity?,
        reason: String,
        stage: String,
        buffer: StringBuilder
    ) {
        try {
            val bundle = assembleContextFromDb(
                observation = observation,
                contestedSummary = contestedSummary,
                targetComp = targetComp,
                reason = reason
            )

            aiClient.streamAdvice(bundle.request).collect { event ->
                when (event) {
                    is AiStreamEvent.TextChunk -> {
                        val pipeLive = synchronized(stateLock) {
                            if (inFlightBuffer !== buffer) return@synchronized null
                            if (inFlightLivePipeEnabled) {
                                true
                            } else {
                                buffer.append(event.text)
                                false
                            }
                        } ?: return@collect

                        if (pipeLive) {
                            ttsManager.enqueueStreamChunk(event.text)
                        }
                    }

                    is AiStreamEvent.Completed -> {
                        val cleanText = event.fullText.trim()
                        val pipedLive = synchronized(stateLock) {
                            if (inFlightBuffer !== buffer) return@synchronized null
                            val wasLive = inFlightLivePipeEnabled
                            inFlightBuffer = null
                            inFlightLivePipeEnabled = false
                            if (!wasLive && cleanText.isNotEmpty()) {
                                val cached = PrefetchedAdvice(
                                    sourceStage = stage,
                                    triggerContext = bundle.triggerContext,
                                    fullAdviceText = cleanText,
                                    appliedLessonsCount = bundle.appliedLessons.size,
                                    createdAtMillis = clockMillis()
                                )
                                prefetchedAdvice = cached
                                _state.value = DeepBrainState.PrefetchedReady(
                                    stage = stage,
                                    adviceText = cleanText,
                                    appliedLessonsCount = bundle.appliedLessons.size,
                                    readyAtMillis = cached.createdAtMillis
                                )
                            } else {
                                _state.value = DeepBrainState.Idle
                            }
                            wasLive
                        } ?: return@collect

                        if (pipedLive) {
                            ttsManager.finishStreamSession()
                            if (cleanText.isNotEmpty()) {
                                _lastDeliveredAdvice.value = cleanText
                            }
                        }
                    }

                    is AiStreamEvent.Error -> {
                        synchronized(stateLock) {
                            if (inFlightBuffer === buffer) {
                                inFlightBuffer = null
                                inFlightLivePipeEnabled = false
                                _state.value = DeepBrainState.Error(event.message)
                            }
                        }
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            synchronized(stateLock) {
                if (inFlightBuffer === buffer) {
                    inFlightBuffer = null
                    inFlightLivePipeEnabled = false
                    _state.value = DeepBrainState.Error(
                        e.localizedMessage ?: "Lỗi pre-fetch chiến thuật từ AI."
                    )
                }
            }
        }
    }

    private suspend fun assembleContextFromDb(
        observation: GameFrameObservation,
        contestedSummary: ContestedPoolSummary,
        targetComp: MetaCompEntity?,
        reason: String
    ): TacticalContextBundle = withContext(ioDispatcher) {
        val settings = securePrefs.currentSettings
        val patch = settings.activePatchVersion
        val rankTier = settings.rankTier
        val isHighElo = settings.isHighEloCoachEnabled
        val queueMode = settings.matchQueueMode
        val playstyleGoal = settings.playstyleGoal

        val triggerContext = contextBuilder.deriveTriggerContext(
            observation = observation,
            contestedSummary = contestedSummary,
            isHighElo = isHighElo
        )
        val categoryKeyword = contextBuilder.extractCategoryKeyword(triggerContext)

        val now = clockMillis()
        val cached = cachedCatalog
        val catalogSnapshot = if (cached != null &&
            cached.patchVersion == patch &&
            (now - cached.loadedAtMillis) in 0 until CATALOG_CACHE_TTL_MS
        ) {
            cached
        } else {
            val loadedComps = database.metaCompDao().getTopCompsByPatch(patchVersion = patch, limit = 16)
            val loadedChamps = database.championDao().getAll()
            val loadedItems = database.itemDao().getAll()
            CachedCatalogSnapshot(
                patchVersion = patch,
                comps = loadedComps,
                champions = loadedChamps,
                items = loadedItems,
                loadedAtMillis = now
            ).also { fresh ->
                // Only cache non-empty catalogs so early startup queries before sync don't pin empty lists
                if (fresh.comps.isNotEmpty() || fresh.champions.isNotEmpty()) {
                    cachedCatalog = fresh
                }
            }
        }
        val allComps = catalogSnapshot.comps
        val champions = catalogSnapshot.champions
        val items = catalogSnapshot.items
        val relevantLessons = database.aiLessonDao().getTopRelevantLessons(
            patchVersion = patch,
            rankTier = rankTier,
            triggerContext = triggerContext,
            limit = TacticalContextBuilder.MAX_APPLIED_LESSONS,
            categoryKeyword = categoryKeyword
        )

        synchronized(stateLock) {
            relevantLessons.forEach { lesson ->
                if (lesson.lessonId > 0L) {
                    appliedLessonIdsInMatch.add(lesson.lessonId)
                }
            }
        }

        val tacticalPlan = tacticalSimulator.analyze(
            observation = observation,
            contestedSummary = contestedSummary,
            targetComp = targetComp,
            allMetaComps = allComps,
            championsCatalog = champions,
            itemsCatalog = items,
            rankTier = rankTier,
            isHighElo = isHighElo,
            queueMode = queueMode,
            playstyleGoal = playstyleGoal
        )

        val relevantComps = if (tacticalPlan.rankedComps.isNotEmpty()) {
            val ranked = tacticalPlan.rankedComps.map { it.comp }
            if (targetComp != null && ranked.none { it.compId == targetComp.compId }) {
                (listOf(targetComp) + ranked).take(3)
            } else {
                ranked.take(3)
            }
        } else {
            contextBuilder.selectRelevantMetaComps(
                allComps = allComps,
                targetCompId = targetComp?.compId,
                shopChampionIds = observation.recognizedShopChampionIds(),
                contestedSummary = contestedSummary,
                maxComps = 3
            )
        }

        contextBuilder.buildTacticalContext(
            observation = observation,
            contestedSummary = contestedSummary,
            patchVersion = patch,
            rankTier = rankTier,
            isHighElo = isHighElo,
            targetComp = targetComp,
            relevantMetaComps = relevantComps,
            relevantLessons = relevantLessons,
            championsCatalog = champions,
            itemsCatalog = items,
            triggerReason = reason,
            queueMode = queueMode,
            playstyleGoal = playstyleGoal,
            tacticalPlan = tacticalPlan
        )
    }

    companion object {
        // Expire stale pre-fetched advice after 90 seconds so outdated combat recommendations are never spoken
        private const val MAX_PREFETCH_AGE_MS: Long = 90_000L
        private const val CATALOG_CACHE_TTL_MS: Long = 60_000L
    }
}
