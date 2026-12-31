package com.tftcoach.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.tftcoach.app.R
import com.tftcoach.app.TftCoachApplication
import com.tftcoach.app.domain.engine.CoachSessionOrchestrator
import com.tftcoach.app.domain.engine.DeepBrainState
import com.tftcoach.app.ui.overlay.FloatingCoachBubble
import com.tftcoach.app.ui.overlay.FloatingTacticalHudPanel
import com.tftcoach.app.ui.overlay.OverlayBubbleState
import com.tftcoach.app.ui.overlay.TacticalHudState
import com.tftcoach.app.ui.theme.TftCoachTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Lightweight Read-Only Floating Overlay Service (`SYSTEM_ALERT_WINDOW`).
 *
 * Hosts a compact, translucent Liquid Glass Compose orb over TFT Mobile that can expand on tap
 * into the Read-Only Multi-Tab Tactical HUD (`Chiến thuật` / `Đội hình` / `Soi & Học`):
 * - Tap Orb -> 1-tap Quick Bar (`HUD`, `AI`, `Soi`, `Tạm/Bật`, `Ẩn`)
 * - Hold Orb -> Enable Semi-Auto Scouting ("Đang soi bài") -> triggers DeepBrain pre-fetch on release
 * - Drag -> Smoothly move orb or expanded HUD without blocking game touch inputs outside the overlay
 * - Zero AccessibilityService, zero input injection, deterministic ComposeView disposal on stop.
 */
class FloatingOverlayService :
    LifecycleService(),
    SavedStateRegistryOwner,
    ViewModelStoreOwner {

    private val savedStateRegistryController: SavedStateRegistryController =
        SavedStateRegistryController.create(this)
    private val serviceViewModelStore: ViewModelStore = ViewModelStore()

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    override val viewModelStore: ViewModelStore
        get() = serviceViewModelStore

    private var windowManager: WindowManager? = null
    private var overlayView: ComposeView? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var dragAccumX: Float = 0f
    private var dragAccumY: Float = 0f

    override fun onCreate() {
        savedStateRegistryController.performAttach()
        savedStateRegistryController.performRestore(null)
        super.onCreate()
        ensureNotificationChannel()
        windowManager = getSystemService(WindowManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        when (intent?.action) {
            ACTION_STOP -> {
                removeOverlayView()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                if (!Settings.canDrawOverlays(this)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                startOverlayForeground()
                attachOverlayIfNeeded()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        removeOverlayView()
        serviceViewModelStore.clear()
        super.onDestroy()
    }

    private fun startOverlayForeground() {
        val notification = buildOverlayNotification()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        }
    }

    private fun attachOverlayIfNeeded() {
        if (overlayView != null) return
        val wm = windowManager ?: return
        val app = application as? TftCoachApplication ?: return
        val coordinator = app.captureCoordinator
        val orchestrator = app.sessionOrchestrator
        orchestrator.startListening()

        dragAccumX = 0f
        dragAccumY = 0f

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = DEFAULT_OVERLAY_X_PX
            y = DEFAULT_OVERLAY_Y_PX
        }

        val composeView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(this@FloatingOverlayService)
            setViewTreeSavedStateRegistryOwner(this@FloatingOverlayService)
            setViewTreeViewModelStoreOwner(this@FloatingOverlayService)
            setContent {
                TftCoachTheme {
                    OverlayRootContent(
                        app = app,
                        coordinator = coordinator,
                        orchestrator = orchestrator,
                        onClampForSize = ::clampOverlayForSize,
                        onDragDelta = ::updateOverlayPosition,
                        onHideOverlay = ::hideAndStopSelf
                    )
                }
            }
        }

        try {
            wm.addView(composeView, params)
            overlayView = composeView
            overlayParams = params
        } catch (_: Exception) {
            runCatching { composeView.disposeComposition() }
            stopSelf()
        }
    }

    @Composable
    private fun OverlayRootContent(
        app: TftCoachApplication,
        coordinator: ScreenCaptureCoordinator,
        orchestrator: CoachSessionOrchestrator,
        onClampForSize: (widthDp: Int, heightDp: Int) -> Unit,
        onDragDelta: (dx: Float, dy: Float) -> Unit,
        onHideOverlay: () -> Unit
    ) {
        var isHudExpanded by remember { mutableStateOf(false) }

        val toggleCoachingAction = remember(coordinator, app) {
            {
                val next = !coordinator.isCoachingActive.value
                coordinator.setCoachingActive(next)
                if (!next) {
                    app.ttsManager.clearCurrentSubtitle()
                }
            }
        }
        val toggleScoutingAction = remember(coordinator) {
            {
                val nextScouting = !coordinator.isManualScoutingActive.value
                if (nextScouting && !coordinator.isCoachingActive.value) {
                    coordinator.setCoachingActive(true)
                }
                coordinator.setManualScoutingActive(nextScouting)
            }
        }
        val askAiNowAction = remember(app) {
            { app.requestLiveAdviceFromQuickAction() }
        }

        if (isHudExpanded) {
            ExpandedTacticalHudContent(
                app = app,
                coordinator = coordinator,
                orchestrator = orchestrator,
                onCollapseToOrb = { isHudExpanded = false },
                onClampForSize = onClampForSize,
                onToggleCoaching = toggleCoachingAction,
                onToggleScouting = toggleScoutingAction,
                onAskAiNow = askAiNowAction,
                onDragDelta = onDragDelta
            )
        } else {
            CollapsedCoachOrbContent(
                app = app,
                coordinator = coordinator,
                orchestrator = orchestrator,
                onOpenTacticalHud = {
                    isHudExpanded = true
                    val hudSize = app.securePrefs.currentSettings.overlayHudSize
                    onClampForSize(hudSize.panelWidthDp, hudSize.panelMaxHeightDp)
                },
                onToggleCoaching = toggleCoachingAction,
                onToggleScouting = toggleScoutingAction,
                onAskAiNow = askAiNowAction,
                onHideOverlay = onHideOverlay,
                onDragDelta = onDragDelta
            )
        }
    }

    /**
     * Narrowly observes ONLY the 5 tiny fields required by the 46dp orb so background
     * telemetry/plan/settings emissions cause ZERO recompositions during active TFT gameplay.
     */
    @Composable
    private fun CollapsedCoachOrbContent(
        app: TftCoachApplication,
        coordinator: ScreenCaptureCoordinator,
        orchestrator: CoachSessionOrchestrator,
        onOpenTacticalHud: () -> Unit,
        onToggleCoaching: () -> Unit,
        onToggleScouting: () -> Unit,
        onAskAiNow: () -> Unit,
        onHideOverlay: () -> Unit,
        onDragDelta: (dx: Float, dy: Float) -> Unit
    ) {
        val bubbleStateFlow = remember(coordinator, orchestrator) {
            val narrowSessionFlow = orchestrator.sessionState
                .map { session ->
                    Triple(
                        session.deepBrainState is DeepBrainState.Prefetching,
                        session.latestSubtitle,
                        session.contestedSummary.totalContestedOpponents
                    )
                }
                .distinctUntilChanged()

            combine(
                coordinator.isCoachingActive,
                coordinator.isManualScoutingActive,
                narrowSessionFlow
            ) { coaching, scouting, (prefetching, subtitle, contested) ->
                OverlayBubbleState(
                    isCoachingActive = coaching,
                    isScoutingMode = scouting,
                    isPrefetching = prefetching,
                    subtitleText = subtitle,
                    contestedOpponentsCount = contested
                )
            }.distinctUntilChanged()
        }

        val initialState = remember(coordinator, orchestrator) {
            val s = orchestrator.sessionState.value
            OverlayBubbleState(
                isCoachingActive = coordinator.isCoachingActive.value,
                isScoutingMode = coordinator.isManualScoutingActive.value,
                isPrefetching = s.deepBrainState is DeepBrainState.Prefetching,
                subtitleText = s.latestSubtitle,
                contestedOpponentsCount = s.contestedSummary.totalContestedOpponents
            )
        }

        val bubbleState by bubbleStateFlow.collectAsState(initial = initialState)
        val onHoldChanged = remember(coordinator) {
            { holding: Boolean -> coordinator.setManualScoutingActive(holding) }
        }
        val onDismissSubtitle = remember(app) {
            { app.ttsManager.clearCurrentSubtitle() }
        }

        FloatingCoachBubble(
            state = bubbleState,
            onTapToggleCoach = onToggleCoaching,
            onScoutingHoldChanged = onHoldChanged,
            onToggleScouting = onToggleScouting,
            onAskAiNow = onAskAiNow,
            onOpenTacticalHud = onOpenTacticalHud,
            onDismissSubtitle = onDismissSubtitle,
            onHideOverlay = onHideOverlay,
            onDragDelta = onDragDelta
        )
    }

    /**
     * Collects full HUD telemetry & user strategy settings ONLY while the HUD panel is expanded.
     */
    @Composable
    private fun ExpandedTacticalHudContent(
        app: TftCoachApplication,
        coordinator: ScreenCaptureCoordinator,
        orchestrator: CoachSessionOrchestrator,
        onCollapseToOrb: () -> Unit,
        onClampForSize: (widthDp: Int, heightDp: Int) -> Unit,
        onToggleCoaching: () -> Unit,
        onToggleScouting: () -> Unit,
        onAskAiNow: () -> Unit,
        onDragDelta: (dx: Float, dy: Float) -> Unit
    ) {
        val isCoachingActive by coordinator.isCoachingActive.collectAsState()
        val isScouting by coordinator.isManualScoutingActive.collectAsState()
        val sessionState by orchestrator.sessionState.collectAsState()
        val settings by app.securePrefs.settingsFlow.collectAsState()

        val hudState = remember(isCoachingActive, isScouting, sessionState, settings) {
            TacticalHudState(
                isCoachingActive = isCoachingActive,
                isScoutingMode = isScouting,
                isPrefetching = sessionState.deepBrainState is DeepBrainState.Prefetching,
                queueMode = settings.matchQueueMode,
                playstyleGoal = settings.playstyleGoal,
                hudSize = settings.overlayHudSize,
                observation = sessionState.latestObservation,
                selectedTargetComp = sessionState.selectedTargetComp,
                tacticalPlan = sessionState.tacticalPlan,
                contestedSummary = sessionState.contestedSummary,
                availableMetaComps = sessionState.availableMetaComps,
                activeLessons = sessionState.activeLessons,
                latestAdvice = sessionState.latestSubtitle.ifBlank { sessionState.lastSpokenAdvice }
            )
        }

        FloatingTacticalHudPanel(
            state = hudState,
            onCollapseToOrb = onCollapseToOrb,
            onCycleHudSize = {
                val nextSize = app.securePrefs.currentSettings.overlayHudSize.next()
                app.securePrefs.setOverlayHudSize(nextSize)
                onClampForSize(nextSize.panelWidthDp, nextSize.panelMaxHeightDp)
            },
            onSelectQueueMode = { mode -> app.securePrefs.setMatchQueueMode(mode) },
            onSelectPlaystyle = { goal -> app.securePrefs.setPlaystyleGoal(goal) },
            onSelectTargetComp = { comp ->
                lifecycleScope.launch {
                    orchestrator.selectTargetComp(comp)
                }
            },
            onAskAiNow = onAskAiNow,
            onToggleScouting = onToggleScouting,
            onToggleCoaching = onToggleCoaching,
            onDragDelta = onDragDelta
        )
    }

    private fun hideAndStopSelf() {
        removeOverlayView()
        ServiceCompat.stopForeground(
            this@FloatingOverlayService,
            ServiceCompat.STOP_FOREGROUND_REMOVE
        )
        stopSelf()
    }

    private fun clampOverlayForSize(widthDp: Int, heightDp: Int) {
        val wm = windowManager ?: return
        val view = overlayView ?: return
        val params = overlayParams ?: return

        dragAccumX = 0f
        dragAccumY = 0f
        val dm = resources.displayMetrics
        val targetW = (widthDp * dm.density).roundToInt()
        val targetH = (heightDp * dm.density).roundToInt()
        val maxX = (dm.widthPixels - targetW).coerceAtLeast(0)
        val maxY = (dm.heightPixels - targetH).coerceAtLeast(0)

        val nextX = params.x.coerceIn(0, maxX)
        val nextY = params.y.coerceIn(0, maxY)
        if (nextX != params.x || nextY != params.y) {
            params.x = nextX
            params.y = nextY
            runCatching { wm.updateViewLayout(view, params) }
        }
    }

    private fun updateOverlayPosition(dx: Float, dy: Float) {
        val wm = windowManager ?: return
        val view = overlayView ?: return
        val params = overlayParams ?: return

        // Accumulate sub-pixel touch deltas so slow drags never stutter or drop movement,
        // and only issue a WindowManager Binder IPC when integer coordinates actually move.
        dragAccumX += dx
        dragAccumY += dy
        val stepX = dragAccumX.toInt()
        val stepY = dragAccumY.toInt()
        if (stepX == 0 && stepY == 0) return

        dragAccumX -= stepX
        dragAccumY -= stepY

        val dm = resources.displayMetrics
        val maxX = (dm.widthPixels - view.width).coerceAtLeast(0)
        val maxY = (dm.heightPixels - view.height).coerceAtLeast(0)

        val nextX = (params.x + stepX).coerceIn(0, maxX)
        val nextY = (params.y + stepY).coerceIn(0, maxY)
        if (nextX != params.x || nextY != params.y) {
            params.x = nextX
            params.y = nextY
            runCatching { wm.updateViewLayout(view, params) }
        }
    }

    private fun removeOverlayView() {
        val view = overlayView ?: return
        overlayView = null
        overlayParams = null
        dragAccumX = 0f
        dragAccumY = 0f
        runCatching { view.disposeComposition() }
        runCatching { windowManager?.removeViewImmediate(view) }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(ScreenCaptureService.NOTIFICATION_CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    ScreenCaptureService.NOTIFICATION_CHANNEL_ID,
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

    private fun buildOverlayNotification(): Notification {
        val stopPending = PendingIntent.getService(
            this,
            REQUEST_CODE_STOP_OVERLAY,
            createStopIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, ScreenCaptureService.NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_coach_notification)
            .setContentTitle(getString(R.string.notification_overlay_title))
            .setContentText(getString(R.string.notification_overlay_text))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.notification_action_hide_overlay), stopPending)
            .build()
    }

    companion object {
        const val ACTION_START: String = "com.tftcoach.app.action.START_OVERLAY"
        const val ACTION_STOP: String = "com.tftcoach.app.action.STOP_OVERLAY"
        private const val NOTIFICATION_ID: Int = 3010
        private const val REQUEST_CODE_STOP_OVERLAY: Int = 3011
        private const val DEFAULT_OVERLAY_X_PX: Int = 24
        private const val DEFAULT_OVERLAY_Y_PX: Int = 120

        fun createStartIntent(context: Context): Intent =
            Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_START
            }

        fun createStopIntent(context: Context): Intent =
            Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_STOP
            }
    }
}
