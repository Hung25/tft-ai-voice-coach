package com.tftcoach.app.service

import com.tftcoach.app.domain.vision.CaptureEvent
import com.tftcoach.app.domain.vision.ContestedPoolSummary
import com.tftcoach.app.domain.vision.GameFrameObservation
import com.tftcoach.app.domain.vision.ScreenCaptureState
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-scoped reactive event hub decoupling [ScreenCaptureService] from Phase 4 tactical
 * engines (`FastBrainEngine`, `DeepBrainEngine`) and Phase 5 Compose / Floating Overlay UI.
 *
 * Uses bounded non-blocking buffers (`DROP_OLDEST`) so slow consumers never stall screen capture
 * or cause Bitmap backpressure in memory. Holds zero Activity or Context references.
 */
class ScreenCaptureCoordinator {

    private val _captureState = MutableStateFlow<ScreenCaptureState>(ScreenCaptureState.Idle)
    val captureState: StateFlow<ScreenCaptureState> = _captureState.asStateFlow()

    private val _latestObservation = MutableStateFlow<GameFrameObservation?>(null)
    val latestObservation: StateFlow<GameFrameObservation?> = _latestObservation.asStateFlow()

    private val _contestedPoolSummary = MutableStateFlow(ContestedPoolSummary())
    val contestedPoolSummary: StateFlow<ContestedPoolSummary> = _contestedPoolSummary.asStateFlow()

    private val _captureEvents = MutableSharedFlow<CaptureEvent>(
        replay = 0,
        extraBufferCapacity = EVENT_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val captureEvents: SharedFlow<CaptureEvent> = _captureEvents.asSharedFlow()

    private val _isCoachingActive = MutableStateFlow(true)
    val isCoachingActive: StateFlow<Boolean> = _isCoachingActive.asStateFlow()

    private val _isManualScoutingActive = MutableStateFlow(false)
    val isManualScoutingActive: StateFlow<Boolean> = _isManualScoutingActive.asStateFlow()

    private val _trackedChampionIds = MutableStateFlow<Set<String>>(emptySet())
    val trackedChampionIds: StateFlow<Set<String>> = _trackedChampionIds.asStateFlow()

    private val _ownCopiesByChampion = MutableStateFlow<Map<String, Int>>(emptyMap())
    val ownCopiesByChampion: StateFlow<Map<String, Int>> = _ownCopiesByChampion.asStateFlow()

    private val _ownPlayerName = MutableStateFlow<String?>(null)
    val ownPlayerName: StateFlow<String?> = _ownPlayerName.asStateFlow()

    private val _latestSubtitle = MutableStateFlow("")
    val latestSubtitle: StateFlow<String> = _latestSubtitle.asStateFlow()

    private val _onDemandCaptureRequests = MutableSharedFlow<Unit>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    internal val onDemandCaptureRequests: SharedFlow<Unit> = _onDemandCaptureRequests.asSharedFlow()

    fun setCoachingActive(active: Boolean) {
        _isCoachingActive.value = active
        if (!active) {
            _isManualScoutingActive.value = false
        }
    }

    /**
     * Toggles manual "Đang soi bài" mode (triggered by PiP, Dashboard, or Floating Overlay).
     */
    fun setManualScoutingActive(active: Boolean) {
        _isManualScoutingActive.value = active
    }

    /**
     * Requests a single immediate on-demand frame capture outside the 1.5s interval rhythm.
     */
    fun requestImmediateCapture() {
        _onDemandCaptureRequests.tryEmit(Unit)
    }

    /**
     * Updates the user's target/core champion IDs and own board/bench copy counts so Semi-Auto
     * Scouting reports accurate `contested_count` and remaining pool counts.
     */
    fun updateTrackedChampions(
        championIds: Set<String>,
        ownCopies: Map<String, Int> = emptyMap()
    ) {
        _trackedChampionIds.value = championIds.toSet()
        _ownCopiesByChampion.value = ownCopies.toMap()
    }

    fun setOwnPlayerName(playerName: String?) {
        _ownPlayerName.value = playerName?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun publishSubtitle(subtitle: String) {
        _latestSubtitle.value = subtitle.trim()
    }

    fun resetMatchSession() {
        _latestObservation.value = null
        _contestedPoolSummary.value = ContestedPoolSummary()
        _isManualScoutingActive.value = false
        _latestSubtitle.value = ""
    }

    internal fun publishState(state: ScreenCaptureState) {
        _captureState.value = state
    }

    internal fun publishFrameObservation(
        observation: GameFrameObservation,
        isPhaseTransitionToCombat: Boolean,
        isStageChanged: Boolean
    ) {
        _latestObservation.value = observation
        _captureEvents.tryEmit(
            CaptureEvent.FrameAnalyzed(
                observation = observation,
                isPhaseTransitionToCombat = isPhaseTransitionToCombat,
                isStageChanged = isStageChanged
            )
        )
    }

    internal fun publishOpponentScouted(
        event: CaptureEvent.OpponentScouted
    ) {
        _contestedPoolSummary.value = event.contestedSummary
        _captureEvents.tryEmit(event)
    }

    internal fun publishScoutingFinished(
        event: CaptureEvent.ScoutingSessionFinished
    ) {
        _contestedPoolSummary.value = event.contestedSummary
        _captureEvents.tryEmit(event)
    }

    internal fun updateContestedSummary(summary: ContestedPoolSummary) {
        _contestedPoolSummary.value = summary
    }

    companion object {
        private const val EVENT_BUFFER_CAPACITY: Int = 16

        /**
         * Shared process-wide coordinator used by [ScreenCaptureService], Phase 4 engines, and UI.
         */
        val Shared: ScreenCaptureCoordinator = ScreenCaptureCoordinator()
    }
}
