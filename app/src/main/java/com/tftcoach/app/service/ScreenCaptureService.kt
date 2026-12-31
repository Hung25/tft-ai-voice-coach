package com.tftcoach.app.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.WindowManager
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.tftcoach.app.MainActivity
import com.tftcoach.app.R
import com.tftcoach.app.data.local.AppDatabase
import com.tftcoach.app.domain.vision.CaptureEvent
import com.tftcoach.app.domain.vision.GameFrameRoiBitmaps
import com.tftcoach.app.domain.vision.GamePhase
import com.tftcoach.app.domain.vision.LightweightVisualMatcher
import com.tftcoach.app.domain.vision.RoiCropper
import com.tftcoach.app.domain.vision.ScoutFrameRoiBitmaps
import com.tftcoach.app.domain.vision.ScreenCaptureState
import com.tftcoach.app.domain.vision.TftRoiProfile
import com.tftcoach.app.domain.vision.VisionEngine
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

/**
 * Result of a lightweight scouting probe extracted directly from a single screen frame.
 * Always implements [Closeable] so ROI Bitmaps are recycled deterministically.
 */
internal class ScoutProbeCapture(
    val headerBitmap: android.graphics.Bitmap?,
    val lobbyBitmap: android.graphics.Bitmap?,
    val opponentBoardBitmap: android.graphics.Bitmap?,
    val traitSidebarBitmap: android.graphics.Bitmap?
) : Closeable {
    private val closed = AtomicBoolean(false)

    /**
     * Transfers ownership of [opponentBoardBitmap] and [traitSidebarBitmap] into a
     * [ScoutFrameRoiBitmaps] while immediately recycling the small probe header/lobby Bitmaps.
     */
    fun detachBoardRoisAndRecycleProbe(): ScoutFrameRoiBitmaps {
        if (!closed.compareAndSet(false, true)) {
            return ScoutFrameRoiBitmaps()
        }
        RoiCropper.safeRecycle(headerBitmap)
        RoiCropper.safeRecycle(lobbyBitmap)
        return ScoutFrameRoiBitmaps(
            opponentBoardBitmap = opponentBoardBitmap,
            traitSidebarBitmap = traitSidebarBitmap
        )
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        RoiCropper.safeRecycle(headerBitmap)
        RoiCropper.safeRecycle(lobbyBitmap)
        RoiCropper.safeRecycle(opponentBoardBitmap)
        RoiCropper.safeRecycle(traitSidebarBitmap)
    }
}

/**
 * Internal single-frame capture source abstraction enabling deterministic unit testing of the
 * two-event capture pipeline without requiring physical MediaProjection hardware.
 */
internal interface FrameAcquisitionSource : Closeable {
    val captureWidth: Int
    val captureHeight: Int

    /**
     * Acquires at most ONE latest frame, crops only match-rhythm HUD ROIs, and immediately
     * closes the underlying native Image before returning.
     */
    suspend fun acquireGameFrameRois(): GameFrameRoiBitmaps?

    /**
     * Acquires at most ONE latest frame for Semi-Auto Scouting, cropping the small header/lobby
     * probe plus optional opponent board ROIs (or cropping on demand inside the same frame lock).
     */
    suspend fun acquireScoutProbe(
        shouldCaptureBoard: (headerBitmap: android.graphics.Bitmap?, lobbyBitmap: android.graphics.Bitmap?) -> Boolean
    ): ScoutProbeCapture?
}

/**
 * Production [MediaProjection] + [VirtualDisplay] + [ImageReader] single-frame source.
 *
 * Anti-Cheat & Performance guarantees:
 * - Strictly Read-Only screen capture (ZERO AccessibilityService, ZERO input injection).
 * - Does NOT record 30-60 FPS video; only acquires 1 latest image when requested by the
 *   match-rhythm (1.5s / on-demand) or semi-auto scouting (400ms) scheduler.
 * - Downscales capture resolution to max 1280px long edge to slash GPU/RAM bandwidth by > 70%.
 * - Registers [MediaProjection.Callback] BEFORE `createVirtualDisplay(...)` (Android 14+ rule).
 */
internal class MediaProjectionFrameSource(
    private val mediaProjection: MediaProjection,
    initialDisplayWidth: Int,
    initialDisplayHeight: Int,
    private val densityDpi: Int,
    private val roiCropper: RoiCropper = RoiCropper(),
    private val onProjectionStopped: () -> Unit,
    private val onDimensionsChanged: (width: Int, height: Int) -> Unit
) : FrameAcquisitionSource {

    private val closed = AtomicBoolean(false)
    private val readerLock = Any()

    private val callbackThread = HandlerThread("TftMediaProjectionThread").apply { start() }
    private val callbackHandler = Handler(callbackThread.looper)

    @Volatile
    private var _captureWidth: Int = 2

    @Volatile
    private var _captureHeight: Int = 2

    @Volatile
    private var roiProfile: TftRoiProfile

    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (!closed.get()) {
                onProjectionStopped()
            }
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width > 0 && height > 0 && !closed.get()) {
                reconfigureDisplay(width, height)
            }
        }
    }

    override val captureWidth: Int get() = _captureWidth
    override val captureHeight: Int get() = _captureHeight

    init {
        val scaled = computeOptimalCaptureSize(initialDisplayWidth, initialDisplayHeight)
        _captureWidth = scaled.first
        _captureHeight = scaled.second
        roiProfile = TftRoiProfile.forDisplayDimensions(_captureWidth, _captureHeight)

        // Android 14 (API 34)+ requires registering a callback BEFORE createVirtualDisplay()
        mediaProjection.registerCallback(projectionCallback, callbackHandler)

        val reader = ImageReader.newInstance(
            _captureWidth,
            _captureHeight,
            PixelFormat.RGBA_8888,
            IMAGE_READER_MAX_IMAGES
        )
        imageReader = reader
        virtualDisplay = mediaProjection.createVirtualDisplay(
            VIRTUAL_DISPLAY_NAME,
            _captureWidth,
            _captureHeight,
            densityDpi.coerceAtLeast(120),
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            callbackHandler
        )
    }

    /**
     * Rebuilds the [ImageReader] and resizes [VirtualDisplay] safely when the user rotates
     * from portrait launcher into landscape TFT Mobile.
     */
    fun reconfigureDisplay(displayWidth: Int, displayHeight: Int) {
        if (closed.get() || displayWidth <= 0 || displayHeight <= 0) return
        val (newW, newH) = computeOptimalCaptureSize(displayWidth, displayHeight)
        if (newW == _captureWidth && newH == _captureHeight) return

        var resized = false
        synchronized(readerLock) {
            if (closed.get()) return
            val vd = virtualDisplay ?: return
            val nextReader = ImageReader.newInstance(
                newW,
                newH,
                PixelFormat.RGBA_8888,
                IMAGE_READER_MAX_IMAGES
            )
            val oldReader = imageReader
            imageReader = nextReader
            _captureWidth = newW
            _captureHeight = newH
            roiProfile = TftRoiProfile.forDisplayDimensions(newW, newH)

            vd.resize(newW, newH, densityDpi.coerceAtLeast(120))
            vd.surface = nextReader.surface
            runCatching { oldReader?.close() }
            resized = true
        }

        if (resized) {
            onDimensionsChanged(newW, newH)
        }
    }

    override suspend fun acquireGameFrameRois(): GameFrameRoiBitmaps? {
        if (closed.get()) return null
        return synchronized(readerLock) {
            if (closed.get()) return@synchronized null
            val reader = imageReader ?: return@synchronized null
            val profile = roiProfile
            val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@synchronized null
            try {
                roiCropper.cropGameFrameFromImage(image, profile)
            } finally {
                runCatching { image.close() }
            }
        }
    }

    override suspend fun acquireScoutProbe(
        shouldCaptureBoard: (headerBitmap: android.graphics.Bitmap?, lobbyBitmap: android.graphics.Bitmap?) -> Boolean
    ): ScoutProbeCapture? {
        if (closed.get()) return null
        return synchronized(readerLock) {
            if (closed.get()) return@synchronized null
            val reader = imageReader ?: return@synchronized null
            val profile = roiProfile
            val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@synchronized null
            try {
                val (header, lobby) = roiCropper.cropScoutProbeFromImage(image, profile)
                val captureBoard = try {
                    shouldCaptureBoard(header, lobby)
                } catch (e: Throwable) {
                    RoiCropper.safeRecycle(header)
                    RoiCropper.safeRecycle(lobby)
                    throw e
                }
                if (!captureBoard) {
                    RoiCropper.safeRecycle(header)
                    RoiCropper.safeRecycle(lobby)
                    return@synchronized null
                }
                val boardRois = roiCropper.cropOpponentBoardFromImage(image, profile)
                ScoutProbeCapture(
                    headerBitmap = header,
                    lobbyBitmap = lobby,
                    opponentBoardBitmap = boardRois.opponentBoardBitmap,
                    traitSidebarBitmap = boardRois.traitSidebarBitmap
                )
            } finally {
                runCatching { image.close() }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(readerLock) {
            val vdToRelease = virtualDisplay
            val readerToClose = imageReader
            virtualDisplay = null
            imageReader = null
            runCatching { vdToRelease?.release() }
            runCatching { readerToClose?.close() }
        }
        runCatching { mediaProjection.unregisterCallback(projectionCallback) }
        runCatching { mediaProjection.stop() }
        runCatching { callbackThread.quitSafely() }
    }

    companion object {
        private const val VIRTUAL_DISPLAY_NAME: String = "TftAiVoiceCoachCapture"
        private const val IMAGE_READER_MAX_IMAGES: Int = 2
        private const val MAX_CAPTURE_LONG_EDGE_PX: Int = 1280

        /**
         * Scales capture dimensions proportionally so the long edge never exceeds 1280px,
         * and enforces even pixel dimensions for universal Android VirtualDisplay compatibility.
         */
        internal fun computeOptimalCaptureSize(displayWidth: Int, displayHeight: Int): Pair<Int, Int> {
            val safeW = displayWidth.coerceAtLeast(2)
            val safeH = displayHeight.coerceAtLeast(2)
            val longEdge = max(safeW, safeH)
            val scale = if (longEdge > MAX_CAPTURE_LONG_EDGE_PX) {
                MAX_CAPTURE_LONG_EDGE_PX.toFloat() / longEdge.toFloat()
            } else {
                1f
            }
            val scaledW = ((safeW * scale).roundToInt() and 1.inv()).coerceAtLeast(2)
            val scaledH = ((safeH * scale).roundToInt() and 1.inv()).coerceAtLeast(2)
            return Pair(scaledW, scaledH)
        }
    }
}

/**
 * Orchestrates the two-event capture pipeline cleanly on [Dispatchers.Default]:
 * 1. **Match-Rhythm Loop (1.5s interval + On-Demand trigger):** Captures 1 frame, crops HUD ROIs,
 *    runs [VisionEngine.analyzeGameFrame], and detects `PLANNING -> COMBAT` transitions.
 * 2. **Semi-Auto Scouting Loop (400ms lightweight dHash probe during Combat or Hold-to-Scout):**
 *    When the player swipes to an opponent's board, pushes `opponentBoardRoi + traitSidebarRoi`
 *    through a conflated channel (`onUndeliveredElement` recycles superseded Bitmaps immediately)
 *    to a background worker computing opponent comp + `contested_count`.
 */
internal class ScreenCapturePipeline(
    private val frameSource: FrameAcquisitionSource,
    private val visionEngine: VisionEngine,
    private val scoutTracker: SemiAutoScoutTracker,
    private val coordinator: ScreenCaptureCoordinator,
    private val visualMatcher: LightweightVisualMatcher = LightweightVisualMatcher(),
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val matchIntervalMs: Long = DEFAULT_MATCH_INTERVAL_MS,
    private val scoutProbeIntervalMs: Long = DEFAULT_SCOUT_PROBE_INTERVAL_MS,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) : Closeable {

    private data class PendingScoutWork(
        val opponentName: String,
        val stage: String?,
        val rois: ScoutFrameRoiBitmaps,
        val capturedAtMillis: Long
    )

    private val closed = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + defaultDispatcher)

    @Volatile
    private var lastKnownPhase: GamePhase = GamePhase.UNKNOWN

    @Volatile
    private var lastKnownStage: String? = null

    private val scoutWorkChannel = Channel<PendingScoutWork>(
        capacity = Channel.CONFLATED,
        onUndeliveredElement = { dropped -> dropped.rois.close() }
    )

    private var matchLoopJob: Job? = null
    private var scoutLoopJob: Job? = null
    private var scoutWorkerJob: Job? = null
    private var settingsSyncJob: Job? = null

    fun start(launchPollingLoops: Boolean = true) {
        if (closed.get()) return

        coordinator.publishState(
            ScreenCaptureState.Running(
                isCoachingActive = coordinator.isCoachingActive.value,
                isScoutingMode = coordinator.isManualScoutingActive.value,
                captureWidth = frameSource.captureWidth,
                captureHeight = frameSource.captureHeight
            )
        )

        settingsSyncJob = scope.launch {
            launch {
                coordinator.ownPlayerName.collect { name ->
                    if (!name.isNullOrBlank()) {
                        scoutTracker.setOwnPlayerName(name)
                    }
                }
            }
            launch {
                coordinator.trackedChampionIds.collect { tracked ->
                    val updated = scoutTracker.recomputeWithTrackedChampions(
                        catalog = visionEngine.currentChampions(),
                        trackedChampionIds = tracked,
                        ownCopiesByChampion = coordinator.ownCopiesByChampion.value,
                        nowMillis = clockMillis()
                    )
                    coordinator.updateContestedSummary(updated)
                }
            }
            launch {
                coordinator.isManualScoutingActive.collect { manualScouting ->
                    updateRunningState(lastFrameTimestampMillis = coordinator.latestObservation.value?.timestampMillis ?: 0L)
                    if (!manualScouting) {
                        scoutTracker.finishScoutingSessionIfActive(clockMillis())?.let { finished ->
                            coordinator.publishScoutingFinished(finished)
                        }
                    }
                }
            }
            launch {
                coordinator.isCoachingActive.collect {
                    updateRunningState(lastFrameTimestampMillis = coordinator.latestObservation.value?.timestampMillis ?: 0L)
                }
            }
        }

        // Background worker consuming conflated opponent boards for pool/contested analysis
        scoutWorkerJob = scope.launch {
            for (work in scoutWorkChannel) {
                work.rois.use { rois ->
                    val analyzed = visionEngine.analyzeOpponentBoard(
                        opponentName = work.opponentName,
                        stage = work.stage,
                        opponentBoardBitmap = rois.opponentBoardBitmap,
                        traitSidebarBitmap = rois.traitSidebarBitmap,
                        timestampMillis = work.capturedAtMillis
                    )
                    val summary = scoutTracker.recordScoutedBoard(
                        board = analyzed,
                        catalog = visionEngine.currentChampions(),
                        trackedChampionIds = coordinator.trackedChampionIds.value,
                        ownCopiesByChampion = coordinator.ownCopiesByChampion.value,
                        nowMillis = clockMillis()
                    )
                    coordinator.publishOpponentScouted(
                        CaptureEvent.OpponentScouted(
                            opponentBoard = analyzed,
                            contestedSummary = summary
                        )
                    )
                }
            }
        }

        if (!launchPollingLoops) return

        // Event 1: Match-Rhythm capture (Interval 1.5s + immediate On-Demand trigger)
        matchLoopJob = scope.launch {
            while (isActive && !closed.get()) {
                if (!coordinator.isCoachingActive.value) {
                    coordinator.isCoachingActive.first { it }
                    continue
                }

                captureAndAnalyzeMatchFrame()

                // Wait for either the 1.5s interval OR an immediate On-Demand capture request
                waitIntervalOrOnDemand(matchIntervalMs)
            }
        }

        // Event 2: Semi-Auto Scouting probe (runs during Combat OR while user holds Scout mode)
        scoutLoopJob = scope.launch {
            while (isActive && !closed.get()) {
                val shouldScout = coordinator.isCoachingActive.value &&
                    (coordinator.isManualScoutingActive.value || lastKnownPhase == GamePhase.COMBAT)
                if (!shouldScout) {
                    delay(SCOUT_IDLE_POLL_MS)
                    continue
                }

                runScoutProbeStep()
                delay(scoutProbeIntervalMs)
            }
        }
    }

    /**
     * Executes a single match-rhythm capture + VisionEngine analysis cycle.
     */
    @VisibleForTesting
    internal suspend fun captureAndAnalyzeMatchFrame() {
        val rois = try {
            frameSource.acquireGameFrameRois()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        } ?: return

        val observation = rois.use { safeRois ->
            visionEngine.analyzeGameFrame(safeRois, timestampMillis = clockMillis())
        }

        // Auto-learn user's own tactician name from stable Planning frames (outside manual scouting)
        if (!coordinator.isManualScoutingActive.value &&
            (observation.phase == GamePhase.PLANNING || observation.phase == GamePhase.UNKNOWN) &&
            !observation.viewedPlayerName.isNullOrBlank()
        ) {
            scoutTracker.learnOwnPlayerNameIfUnset(observation.viewedPlayerName)
        }

        val previousPhase = lastKnownPhase
        val previousStage = lastKnownStage

        val isTransitionToCombat = observation.phase == GamePhase.COMBAT &&
            previousPhase != GamePhase.COMBAT &&
            previousPhase != GamePhase.UNKNOWN

        val isStageChanged = !observation.stage.isNullOrBlank() &&
            observation.stage != previousStage

        if (observation.phase != GamePhase.UNKNOWN) {
            lastKnownPhase = observation.phase
            // If combat just ended and returned to planning, finalize any open scout session
            if (previousPhase == GamePhase.COMBAT && observation.phase == GamePhase.PLANNING) {
                scoutTracker.finishScoutingSessionIfActive(clockMillis())?.let { finished ->
                    coordinator.publishScoutingFinished(finished)
                }
            }
        }
        if (!observation.stage.isNullOrBlank()) {
            lastKnownStage = observation.stage
        }

        coordinator.publishFrameObservation(
            observation = observation,
            isPhaseTransitionToCombat = isTransitionToCombat,
            isStageChanged = isStageChanged
        )
        updateRunningState(lastFrameTimestampMillis = observation.timestampMillis)
    }

    /**
     * Executes a single Semi-Auto Scouting probe step:
     * 1. Crops only header + lobby ROIs and evaluates dHash64 delta (< 2ms).
     * 2. Only when visual hash changes, crops opponent board ROIs from the same frame & OCRs name.
     * 3. If opponent board switch confirmed, hands off board ROIs to background analysis worker.
     */
    @VisibleForTesting
    internal suspend fun runScoutProbeStep() {
        val probe = try {
            frameSource.acquireScoutProbe { headerBitmap, lobbyBitmap ->
                val headerHash = visualMatcher.computeDHash64(headerBitmap)
                val lobbyHash = visualMatcher.computeDHash64(lobbyBitmap)
                scoutTracker.shouldRunNameOcr(
                    headerHash = headerHash,
                    lobbyHash = lobbyHash
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        } ?: return

        var ownershipTransferred = false
        try {
            val viewedName = visionEngine.recognizeViewedPlayerName(probe.headerBitmap)
            val now = clockMillis()
            when (val decision = scoutTracker.evaluateViewedBoard(viewedName, now)) {
                is ScoutSwitchDecision.CaptureOpponentBoard -> {
                    val boardRois = probe.detachBoardRoisAndRecycleProbe()
                    ownershipTransferred = true
                    val work = PendingScoutWork(
                        opponentName = decision.opponentName,
                        stage = lastKnownStage,
                        rois = boardRois,
                        capturedAtMillis = now
                    )
                    val sendResult = scoutWorkChannel.trySend(work)
                    if (!sendResult.isSuccess) {
                        boardRois.close()
                    }
                }
                is ScoutSwitchDecision.ReturnedToOwnBoard -> {
                    if (decision.scoutedOpponentsInSession > 0) {
                        coordinator.publishScoutingFinished(
                            CaptureEvent.ScoutingSessionFinished(
                                scoutedOpponentsCount = decision.scoutedOpponentsInSession,
                                contestedSummary = scoutTracker.currentSummary(),
                                timestampMillis = now
                            )
                        )
                    }
                }
                ScoutSwitchDecision.NoChange -> Unit
            }
        } finally {
            if (!ownershipTransferred) {
                probe.close()
            }
        }
    }

    fun onCaptureDimensionsUpdated(width: Int, height: Int) {
        if (closed.get()) return
        coordinator.publishState(
            ScreenCaptureState.Running(
                isCoachingActive = coordinator.isCoachingActive.value,
                isScoutingMode = coordinator.isManualScoutingActive.value || lastKnownPhase == GamePhase.COMBAT,
                captureWidth = width,
                captureHeight = height,
                lastFrameTimestampMillis = coordinator.latestObservation.value?.timestampMillis ?: 0L
            )
        )
    }

    private fun updateRunningState(lastFrameTimestampMillis: Long) {
        if (closed.get()) return
        val coaching = coordinator.isCoachingActive.value
        val scouting = coordinator.isManualScoutingActive.value || lastKnownPhase == GamePhase.COMBAT
        val width = frameSource.captureWidth
        val height = frameSource.captureHeight
        val current = coordinator.captureState.value
        if (current is ScreenCaptureState.Running &&
            current.isCoachingActive == coaching &&
            current.isScoutingMode == scouting &&
            current.captureWidth == width &&
            current.captureHeight == height
        ) {
            // Avoid triggering redundant full-UI Compose recompositions on every 1.5s tick
            return
        }
        coordinator.publishState(
            ScreenCaptureState.Running(
                isCoachingActive = coaching,
                isScoutingMode = scouting,
                captureWidth = width,
                captureHeight = height,
                lastFrameTimestampMillis = lastFrameTimestampMillis
            )
        )
    }

    private suspend fun waitIntervalOrOnDemand(intervalMs: Long) {
        val timerJob = scope.launch { delay(intervalMs) }
        val requestJob = scope.launch { coordinator.onDemandCaptureRequests.first() }
        try {
            select<Unit> {
                timerJob.onJoin { }
                requestJob.onJoin { }
            }
        } finally {
            timerJob.cancel()
            requestJob.cancel()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        matchLoopJob?.cancel()
        scoutLoopJob?.cancel()
        settingsSyncJob?.cancel()
        scoutWorkChannel.close()
        // Drain & recycle any buffered undelivered ScoutFrameRoiBitmaps cleanly
        while (true) {
            val remaining = scoutWorkChannel.tryReceive().getOrNull() ?: break
            remaining.rois.close()
        }
        scoutWorkerJob?.cancel()
        scope.cancel()
    }

    companion object {
        const val DEFAULT_MATCH_INTERVAL_MS: Long = 1_500L
        const val DEFAULT_SCOUT_PROBE_INTERVAL_MS: Long = 400L
        private const val SCOUT_IDLE_POLL_MS: Long = 350L
    }
}

/**
 * Android ForegroundService running Read-Only [MediaProjection] screen capture for TFT AI Voice Coach.
 *
 * Strictly complies with Anti-Cheat Safe rules (Read-Only, NO AccessibilityService) and Android 14/15
 * foreground service type enforcement (`FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`).
 */
class ScreenCaptureService : LifecycleService() {

    private val coordinator: ScreenCaptureCoordinator = ScreenCaptureCoordinator.Shared
    private val cleanupLock = Any()

    private var frameSource: MediaProjectionFrameSource? = null
    private var visionEngine: VisionEngine? = null
    private var pipeline: ScreenCapturePipeline? = null
    private var scoutTracker: SemiAutoScoutTracker? = null
    private var catalogInitJob: Job? = null
    private var notificationSyncJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        when (intent?.action) {
            ACTION_START -> handleStartCapture(intent)
            ACTION_STOP -> stopCaptureAndSelf()
            ACTION_SET_COACHING_ACTIVE -> {
                val enabled = intent.getBooleanExtra(EXTRA_ENABLED, true)
                coordinator.setCoachingActive(enabled)
            }
            ACTION_SET_SCOUTING_MODE -> {
                val enabled = intent.getBooleanExtra(EXTRA_ENABLED, false)
                coordinator.setManualScoutingActive(enabled)
            }
            ACTION_CAPTURE_ONCE -> coordinator.requestImmediateCapture()
            ACTION_RESET_MATCH -> {
                coordinator.resetMatchSession()
                scoutTracker?.resetForNewMatch(preserveOwnName = true)
                visionEngine?.resetFrameCache()
            }
        }

        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val (w, h, _) = resolveDisplayMetrics()
        frameSource?.reconfigureDisplay(w, h)
    }

    override fun onDestroy() {
        releaseCaptureResources(publishStopped = true)
        super.onDestroy()
    }

    private fun handleStartCapture(intent: Intent) {
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val resultData = IntentCompat.getParcelableExtra(intent, EXTRA_RESULT_DATA, Intent::class.java)
        if (resultCode != Activity.RESULT_OK || resultData == null) {
            coordinator.publishState(
                ScreenCaptureState.Error("Thiếu quyền MediaProjection hợp lệ để đọc màn hình.")
            )
            stopSelf()
            return
        }

        // Release any previous session cleanly before initializing a new MediaProjection
        releaseCaptureResources(publishStopped = false)

        // Android 14+ REQUIRES startForeground(MEDIA_PROJECTION) BEFORE getMediaProjection()
        val notification = buildForegroundNotification()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        } catch (e: Exception) {
            coordinator.publishState(
                ScreenCaptureState.Error("Không thể khởi động dịch vụ nền đọc màn hình: ${e.localizedMessage}")
            )
            stopSelf()
            return
        }

        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        val projection = try {
            projectionManager?.getMediaProjection(resultCode, resultData)
        } catch (e: Exception) {
            coordinator.publishState(
                ScreenCaptureState.Error("Không thể lấy phiên MediaProjection: ${e.localizedMessage}")
            )
            stopCaptureAndSelf()
            return
        }

        if (projection == null) {
            coordinator.publishState(
                ScreenCaptureState.Error("MediaProjection trả về null. Vui lòng cấp quyền lại.")
            )
            stopCaptureAndSelf()
            return
        }

        val (displayWidth, displayHeight, densityDpi) = resolveDisplayMetrics()
        val engine = VisionEngine()
        val tracker = SemiAutoScoutTracker().apply {
            coordinator.ownPlayerName.value?.let(::setOwnPlayerName)
        }

        val source = try {
            MediaProjectionFrameSource(
                mediaProjection = projection,
                initialDisplayWidth = displayWidth,
                initialDisplayHeight = displayHeight,
                densityDpi = densityDpi,
                onProjectionStopped = { stopCaptureAndSelf() },
                onDimensionsChanged = { w, h -> pipeline?.onCaptureDimensionsUpdated(w, h) }
            )
        } catch (e: Exception) {
            runCatching { projection.stop() }
            runCatching { engine.close() }
            coordinator.publishState(
                ScreenCaptureState.Error("Lỗi khởi tạo VirtualDisplay: ${e.localizedMessage}")
            )
            stopCaptureAndSelf()
            return
        }

        val createdPipeline = ScreenCapturePipeline(
            frameSource = source,
            visionEngine = engine,
            scoutTracker = tracker,
            coordinator = coordinator
        )

        synchronized(cleanupLock) {
            frameSource = source
            visionEngine = engine
            scoutTracker = tracker
            pipeline = createdPipeline
        }

        // Load Room DB champion & item catalog on Dispatchers.IO then start capture loops
        val initJob = lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val db = AppDatabase.getInstance(applicationContext)
                engine.refreshCatalogFromDatabase(db)
            }
            createdPipeline.start()
        }
        val notifJob = startNotificationSyncJob()
        synchronized(cleanupLock) {
            catalogInitJob = initJob
            notificationSyncJob = notifJob
        }
    }

    private fun startNotificationSyncJob(): Job = lifecycleScope.launch(Dispatchers.Default) {
        val manager = getSystemService(NotificationManager::class.java) ?: return@launch
        combine(
            coordinator.isCoachingActive,
            coordinator.isManualScoutingActive,
            coordinator.latestObservation,
            coordinator.contestedPoolSummary,
            coordinator.latestSubtitle
        ) { isCoaching, isScouting, obs, contested, subtitle ->
            CaptureNotificationSnapshot(
                isCoachingActive = isCoaching,
                isScoutingActive = isScouting,
                stage = obs?.stage,
                gold = obs?.gold,
                contestedOpponents = contested.totalContestedOpponents,
                subtitle = subtitle
            )
        }
            .distinctUntilChanged()
            .collect { snapshot ->
                runCatching {
                    manager.notify(NOTIFICATION_ID, buildForegroundNotification(snapshot))
                }
            }
    }

    private fun stopCaptureAndSelf() {
        releaseCaptureResources(publishStopped = true)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseCaptureResources(publishStopped: Boolean) {
        val initJobToCancel: Job?
        val notifJobToCancel: Job?
        val pipelineToClose: ScreenCapturePipeline?
        val sourceToClose: MediaProjectionFrameSource?
        val engineToClose: VisionEngine?

        synchronized(cleanupLock) {
            initJobToCancel = catalogInitJob
            notifJobToCancel = notificationSyncJob
            pipelineToClose = pipeline
            sourceToClose = frameSource
            engineToClose = visionEngine
            catalogInitJob = null
            notificationSyncJob = null
            pipeline = null
            frameSource = null
            visionEngine = null
            scoutTracker = null
        }

        initJobToCancel?.cancel()
        notifJobToCancel?.cancel()
        runCatching { pipelineToClose?.close() }
        runCatching { sourceToClose?.close() }
        runCatching { engineToClose?.close() }

        if (publishStopped) {
            (application as? com.tftcoach.app.TftCoachApplication)?.stopSessionOrchestratorIfInitialized()
            coordinator.publishState(ScreenCaptureState.Stopped)
        }
    }

    private fun resolveDisplayMetrics(): Triple<Int, Int, Int> {
        val densityDpi = resources.configuration.densityDpi.takeIf { it > 0 }
            ?: resources.displayMetrics.densityDpi.coerceAtLeast(160)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(WindowManager::class.java)
            val bounds = wm?.maximumWindowMetrics?.bounds
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return Triple(bounds.width(), bounds.height(), densityDpi)
            }
        }
        val dm = resources.displayMetrics
        return Triple(
            dm.widthPixels.coerceAtLeast(2),
            dm.heightPixels.coerceAtLeast(2),
            densityDpi
        )
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            val existing = manager.getNotificationChannel(NOTIFICATION_CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    getString(R.string.notification_channel_coach_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = getString(R.string.notification_channel_coach_desc)
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    internal data class CaptureNotificationSnapshot(
        val isCoachingActive: Boolean = true,
        val isScoutingActive: Boolean = false,
        val stage: String? = null,
        val gold: Int? = null,
        val contestedOpponents: Int = 0,
        val subtitle: String = ""
    )

    private fun currentNotificationSnapshot(): CaptureNotificationSnapshot {
        val obs = coordinator.latestObservation.value
        return CaptureNotificationSnapshot(
            isCoachingActive = coordinator.isCoachingActive.value,
            isScoutingActive = coordinator.isManualScoutingActive.value,
            stage = obs?.stage,
            gold = obs?.gold,
            contestedOpponents = coordinator.contestedPoolSummary.value.totalContestedOpponents,
            subtitle = coordinator.latestSubtitle.value
        )
    }

    @VisibleForTesting
    internal fun buildForegroundNotification(
        snapshot: CaptureNotificationSnapshot = currentNotificationSnapshot()
    ): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            this,
            REQUEST_CODE_OPEN_APP,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleLabel = if (snapshot.isCoachingActive) {
            getString(R.string.notification_action_pause)
        } else {
            getString(R.string.notification_action_resume)
        }
        val toggleIcon = if (snapshot.isCoachingActive) R.drawable.ic_pip_pause else R.drawable.ic_pip_play

        val statusPrefix = when {
            !snapshot.isCoachingActive -> "TFT Coach • Tạm dừng"
            snapshot.isScoutingActive -> "TFT Coach • Đang soi bài"
            else -> "TFT Coach • Đang đọc"
        }
        val telemetryParts = buildList {
            snapshot.stage?.takeIf { it.isNotBlank() }?.let { add(it) }
            snapshot.gold?.let { add("${it}V") }
            if (snapshot.contestedOpponents > 0) add("Tranh ${snapshot.contestedOpponents} nhà")
        }
        val contentTitle = if (telemetryParts.isEmpty()) {
            statusPrefix
        } else {
            "$statusPrefix (${telemetryParts.joinToString(" • ")})"
        }

        val contentText = if (snapshot.subtitle.isNotBlank()) {
            "🎙 ${snapshot.subtitle}"
        } else {
            getString(R.string.notification_capture_text)
        }

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_coach_notification)
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setContentIntent(openAppPendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(
                toggleIcon,
                toggleLabel,
                CoachActionReceiver.createToggleCoachPendingIntent(this)
            )
            .addAction(
                R.drawable.ic_pip_ai,
                getString(R.string.notification_action_ask_ai),
                CoachActionReceiver.createAskAiPendingIntent(this)
            )
            .addAction(
                0,
                getString(R.string.notification_action_stop),
                CoachActionReceiver.createStopCoachPendingIntent(this)
            )
            .build()
    }

    companion object {
        const val NOTIFICATION_CHANNEL_ID: String = "tft_coach_capture_channel"
        const val NOTIFICATION_ID: Int = 3001
        private const val REQUEST_CODE_OPEN_APP: Int = 3003

        const val ACTION_START: String = "com.tftcoach.app.action.START_CAPTURE"
        const val ACTION_STOP: String = "com.tftcoach.app.action.STOP_CAPTURE"
        const val ACTION_SET_COACHING_ACTIVE: String = "com.tftcoach.app.action.SET_COACHING_ACTIVE"
        const val ACTION_SET_SCOUTING_MODE: String = "com.tftcoach.app.action.SET_SCOUTING_MODE"
        const val ACTION_CAPTURE_ONCE: String = "com.tftcoach.app.action.CAPTURE_ONCE"
        const val ACTION_RESET_MATCH: String = "com.tftcoach.app.action.RESET_MATCH"

        const val EXTRA_RESULT_CODE: String = "extra_result_code"
        const val EXTRA_RESULT_DATA: String = "extra_result_data"
        const val EXTRA_ENABLED: String = "extra_enabled"

        fun createStartIntent(
            context: Context,
            resultCode: Int,
            resultData: Intent
        ): Intent = Intent(context, ScreenCaptureService::class.java).apply {
            action = ACTION_START
            putExtra(EXTRA_RESULT_CODE, resultCode)
            putExtra(EXTRA_RESULT_DATA, resultData)
        }

        fun createStopIntent(context: Context): Intent =
            Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_STOP
            }

        fun createSetCoachingActiveIntent(context: Context, enabled: Boolean): Intent =
            Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_SET_COACHING_ACTIVE
                putExtra(EXTRA_ENABLED, enabled)
            }

        fun createSetScoutingModeIntent(context: Context, enabled: Boolean): Intent =
            Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_SET_SCOUTING_MODE
                putExtra(EXTRA_ENABLED, enabled)
            }

        fun createCaptureOnceIntent(context: Context): Intent =
            Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_CAPTURE_ONCE
            }
    }
}
