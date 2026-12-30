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
import com.tftcoach.app.domain.engine.DeepBrainState
import com.tftcoach.app.ui.overlay.FloatingCoachBubble
import com.tftcoach.app.ui.overlay.FloatingTacticalHudPanel
import com.tftcoach.app.ui.overlay.OverlayBubbleState
import com.tftcoach.app.ui.overlay.TacticalHudState
import com.tftcoach.app.ui.theme.TftCoachTheme
import kotlin.math.roundToInt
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
                    val isCoachingActive by coordinator.isCoachingActive.collectAsState()
                    val isScouting by coordinator.isManualScoutingActive.collectAsState()
                    val sessionState by orchestrator.sessionState.collectAsState()
                    val settings by app.securePrefs.settingsFlow.collectAsState()
                    var isHudExpanded by remember { mutableStateOf(false) }

                    val toggleCoachingAction = {
                        val next = !coordinator.isCoachingActive.value
                        coordinator.setCoachingActive(next)
                        if (!next) {
                            app.ttsManager.clearCurrentSubtitle()
                        }
                    }
                    val toggleScoutingAction = {
                        val nextScouting = !coordinator.isManualScoutingActive.value
                        if (nextScouting && !coordinator.isCoachingActive.value) {
                            coordinator.setCoachingActive(true)
                        }
                        coordinator.setManualScoutingActive(nextScouting)
                    }

                    if (isHudExpanded) {
                        val hudState = TacticalHudState(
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
                        FloatingTacticalHudPanel(
                            state = hudState,
                            onCollapseToOrb = { isHudExpanded = false },
                            onCycleHudSize = {
                                val nextSize = settings.overlayHudSize.next()
                                app.securePrefs.setOverlayHudSize(nextSize)
                                clampOverlayForSize(nextSize.panelWidthDp, nextSize.panelMaxHeightDp)
                            },
                            onSelectQueueMode = { mode ->
                                app.securePrefs.setMatchQueueMode(mode)
                            },
                            onSelectPlaystyle = { goal ->
                                app.securePrefs.setPlaystyleGoal(goal)
                            },
                            onSelectTargetComp = { comp ->
                                lifecycleScope.launch {
                                    orchestrator.selectTargetComp(comp)
                                }
                            },
                            onAskAiNow = {
                                app.requestLiveAdviceFromQuickAction()
                            },
                            onToggleScouting = toggleScoutingAction,
                            onToggleCoaching = toggleCoachingAction,
                            onDragDelta = { dx, dy ->
                                updateOverlayPosition(dx, dy)
                            }
                        )
                    } else {
                        val bubbleState = OverlayBubbleState(
                            isCoachingActive = isCoachingActive,
                            isScoutingMode = isScouting,
                            isPrefetching = sessionState.deepBrainState is DeepBrainState.Prefetching,
                            subtitleText = sessionState.latestSubtitle,
                            contestedOpponentsCount = sessionState.contestedSummary.totalContestedOpponents
                        )

                        FloatingCoachBubble(
                            state = bubbleState,
                            onTapToggleCoach = toggleCoachingAction,
                            onScoutingHoldChanged = { holding ->
                                coordinator.setManualScoutingActive(holding)
                            },
                            onToggleScouting = toggleScoutingAction,
                            onAskAiNow = {
                                app.requestLiveAdviceFromQuickAction()
                            },
                            onOpenTacticalHud = {
                                isHudExpanded = true
                                clampOverlayForSize(
                                    settings.overlayHudSize.panelWidthDp,
                                    settings.overlayHudSize.panelMaxHeightDp
                                )
                            },
                            onDismissSubtitle = {
                                app.ttsManager.clearCurrentSubtitle()
                            },
                            onHideOverlay = {
                                removeOverlayView()
                                ServiceCompat.stopForeground(
                                    this@FloatingOverlayService,
                                    ServiceCompat.STOP_FOREGROUND_REMOVE
                                )
                                stopSelf()
                            },
                            onDragDelta = { dx, dy ->
                                updateOverlayPosition(dx, dy)
                            }
                        )
                    }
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

    private fun clampOverlayForSize(widthDp: Int, heightDp: Int) {
        val wm = windowManager ?: return
        val view = overlayView ?: return
        val params = overlayParams ?: return

        val dm = resources.displayMetrics
        val targetW = (widthDp * dm.density).roundToInt()
        val targetH = (heightDp * dm.density).roundToInt()
        val maxX = (dm.widthPixels - targetW).coerceAtLeast(0)
        val maxY = (dm.heightPixels - targetH).coerceAtLeast(0)

        params.x = params.x.coerceIn(0, maxX)
        params.y = params.y.coerceIn(0, maxY)
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun updateOverlayPosition(dx: Float, dy: Float) {
        val wm = windowManager ?: return
        val view = overlayView ?: return
        val params = overlayParams ?: return

        val dm = resources.displayMetrics
        val maxX = (dm.widthPixels - view.width).coerceAtLeast(0)
        val maxY = (dm.heightPixels - view.height).coerceAtLeast(0)

        params.x = (params.x + dx.roundToInt()).coerceIn(0, maxX)
        params.y = (params.y + dy.roundToInt()).coerceIn(0, maxY)
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun removeOverlayView() {
        val view = overlayView ?: return
        overlayView = null
        overlayParams = null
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
