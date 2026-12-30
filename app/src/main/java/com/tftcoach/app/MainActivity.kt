package com.tftcoach.app

import android.Manifest
import android.app.Activity
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tftcoach.app.domain.vision.ScreenCaptureState
import com.tftcoach.app.service.CoachActionReceiver
import com.tftcoach.app.service.FloatingOverlayService
import com.tftcoach.app.service.ScreenCaptureService
import com.tftcoach.app.ui.MainViewModel
import com.tftcoach.app.ui.overlay.CoachPipContent
import com.tftcoach.app.ui.screens.MainScreen
import com.tftcoach.app.ui.screens.MainScreenCallbacks
import com.tftcoach.app.ui.theme.TftCoachTheme

/**
 * Main entry point hosting the Jetpack Compose Material 3 dashboard, native Android
 * Picture-in-Picture (PiP) mini HUD, and runtime permissions (`MediaProjection`,
 * `POST_NOTIFICATIONS`, and optional `SYSTEM_ALERT_WINDOW`).
 *
 * PiP mode works natively on Android 8-16 without requiring `SYSTEM_ALERT_WINDOW`, allowing
 * sideloaded APKs on Android 15/16 to display a live floating coach HUD over TFT Mobile without
 * encountering Enhanced Confirmation Mode restrictions.
 */
class MainActivity : ComponentActivity() {

    private val app: TftCoachApplication
        get() = application as TftCoachApplication

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.provideFactory(app)
    }

    private var hasOverlayPermission by mutableStateOf(false)
    private var hasNotificationPermission by mutableStateOf(true)
    private var isPipSupported by mutableStateOf(false)
    private var isInPipMode by mutableStateOf(false)
    private var isLaunchingSystemDialog by mutableStateOf(false)

    private val pipModeChangedListener = Consumer<PictureInPictureModeChangedInfo> { info ->
        isInPipMode = info.isInPictureInPictureMode
    }

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        isLaunchingSystemDialog = false
        refreshPermissions()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        isLaunchingSystemDialog = false
        refreshPermissions()
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        isLaunchingSystemDialog = false
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val captureIntent = ScreenCaptureService.createStartIntent(
                context = this,
                resultCode = result.resultCode,
                resultData = data
            )
            ContextCompat.startForegroundService(this, captureIntent)

            if (Settings.canDrawOverlays(this)) {
                ContextCompat.startForegroundService(
                    this,
                    FloatingOverlayService.createStartIntent(this)
                )
            }
            viewModel.onCoachServicesStarted()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        isPipSupported = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        isInPipMode = isInPictureInPictureMode
        addOnPictureInPictureModeChangedListener(pipModeChangedListener)
        refreshPermissions()

        setContent {
            TftCoachTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val isCaptureRunning = uiState.captureState is ScreenCaptureState.Running
                val shouldAutoEnterPip = isPipSupported &&
                    isCaptureRunning &&
                    !hasOverlayPermission &&
                    !isLaunchingSystemDialog

                LaunchedEffect(
                    isPipSupported,
                    shouldAutoEnterPip,
                    uiState.isCoachingActive,
                    uiState.isManualScoutingActive
                ) {
                    syncPictureInPictureParams(
                        isCoachingActive = uiState.isCoachingActive,
                        isScoutingActive = uiState.isManualScoutingActive,
                        autoEnter = shouldAutoEnterPip
                    )
                }

                if (isInPipMode) {
                    CoachPipContent(uiState = uiState)
                } else {
                    MainScreen(
                        uiState = uiState,
                        hasOverlayPermission = hasOverlayPermission,
                        hasNotificationPermission = hasNotificationPermission,
                        isPipSupported = isPipSupported,
                        callbacks = MainScreenCallbacks(
                            onRequestOverlayPermission = ::requestOverlayPermission,
                            onOpenAppInfoSettings = ::openAppInfoSettings,
                            onRequestNotificationPermission = ::requestNotificationPermission,
                            onStartCoachAndOverlay = ::launchMediaProjectionConsent,
                            onStopCoachAndOverlay = ::stopCoachAndOverlayServices,
                            onEnterPipMode = { enterCoachPipMode(showFeedbackOnError = true) },
                            onToggleCoachingActive = viewModel::toggleCoachingActive,
                            onToggleManualScouting = viewModel::toggleManualScouting,
                            onRequestLiveAdvice = viewModel::requestLiveAdviceNow,
                            onTestVoice = viewModel::testVoicePlayback,
                            onSelectTargetComp = viewModel::selectTargetComp,
                            onSelectProvider = viewModel::selectProvider,
                            onSaveApiKey = { provider, key -> viewModel.saveApiKey(provider, key) },
                            onDiscoverModel = { provider -> viewModel.discoverWorkingModel(provider) },
                            onClearApiKey = viewModel::clearApiKey,
                            onSaveModel = viewModel::saveModel,
                            onSelectRankTier = viewModel::selectRankTier,
                            onSetHighEloOverride = viewModel::setHighEloOverride,
                            onUpdateTtsConfig = viewModel::updateTtsConfig,
                            onSaveMetaDataUrl = viewModel::saveMetaDataUrl,
                            onSyncMetaData = viewModel::syncMetaData,
                            onSubmitMatchPlacement = viewModel::submitMatchPlacementAndReflect,
                            onAnalyzeLossMatch = viewModel::analyzeStoredLossMatch,
                            onDeleteMatch = viewModel::deleteMatch,
                            onDeleteLesson = viewModel::deleteLesson,
                            onDismissBanner = viewModel::dismissStatusBanner
                        )
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        isLaunchingSystemDialog = false
        isInPipMode = isInPictureInPictureMode
        refreshPermissions()
        // If user unlocked Overlay permission while ScreenCaptureService is already active, attach bubble immediately
        if (hasOverlayPermission &&
            app.captureCoordinator.captureState.value is ScreenCaptureState.Running
        ) {
            ContextCompat.startForegroundService(
                this,
                FloatingOverlayService.createStartIntent(this)
            )
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // On Android 8-11 (pre-setAutoEnterEnabled), auto-enter PiP when leaving to TFT Mobile
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
            isPipSupported &&
            !isInPictureInPictureMode &&
            !isLaunchingSystemDialog &&
            !hasOverlayPermission &&
            app.captureCoordinator.captureState.value is ScreenCaptureState.Running
        ) {
            enterCoachPipMode(showFeedbackOnError = false)
        }
    }

    override fun onDestroy() {
        removeOnPictureInPictureModeChangedListener(pipModeChangedListener)
        super.onDestroy()
    }

    @VisibleForTesting
    internal fun buildCoachPipParams(
        isCoachingActive: Boolean,
        isScoutingActive: Boolean,
        autoEnter: Boolean
    ): PictureInPictureParams {
        val toggleLabel = getString(
            if (isCoachingActive) R.string.pip_action_pause else R.string.pip_action_resume
        )
        val toggleIcon = Icon.createWithResource(
            this,
            if (isCoachingActive) R.drawable.ic_pip_pause else R.drawable.ic_pip_play
        )
        val toggleCoachAction = RemoteAction(
            toggleIcon,
            toggleLabel,
            toggleLabel,
            CoachActionReceiver.createToggleCoachPendingIntent(this)
        )

        val scoutLabel = getString(
            if (isScoutingActive) R.string.pip_action_scout_done else R.string.pip_action_scout
        )
        val scoutAction = RemoteAction(
            Icon.createWithResource(this, R.drawable.ic_pip_scout),
            scoutLabel,
            scoutLabel,
            CoachActionReceiver.createToggleScoutPendingIntent(this)
        )

        val askAiLabel = getString(R.string.pip_action_ask_ai)
        val askAiAction = RemoteAction(
            Icon.createWithResource(this, R.drawable.ic_pip_ai),
            askAiLabel,
            askAiLabel,
            CoachActionReceiver.createAskAiPendingIntent(this)
        )

        val maxActions = runCatching { maxNumPictureInPictureActions }.getOrDefault(3).coerceAtLeast(0)
        val actions = listOf(toggleCoachAction, scoutAction, askAiAction).take(maxActions)

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(PIP_ASPECT_RATIO)
            .setActions(actions)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder
                .setAutoEnterEnabled(autoEnter)
                .setSeamlessResizeEnabled(false)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val subtitle = when {
                !isCoachingActive -> "Tạm dừng"
                isScoutingActive -> "Đang soi bài"
                else -> "HLV Giọng nói"
            }
            builder
                .setTitle(getString(R.string.app_name))
                .setSubtitle(subtitle)
        }
        return builder.build()
    }

    private fun syncPictureInPictureParams(
        isCoachingActive: Boolean,
        isScoutingActive: Boolean,
        autoEnter: Boolean
    ) {
        if (!isPipSupported) return
        runCatching {
            setPictureInPictureParams(
                buildCoachPipParams(
                    isCoachingActive = isCoachingActive,
                    isScoutingActive = isScoutingActive,
                    autoEnter = autoEnter
                )
            )
        }
    }

    private fun enterCoachPipMode(showFeedbackOnError: Boolean) {
        if (!isPipSupported) {
            if (showFeedbackOnError) {
                viewModel.showStatusMessage(
                    "Thiết bị không hỗ trợ Ảnh trong ảnh (PiP). HLV vẫn đọc giọng nói và điều khiển qua Thanh thông báo."
                )
            }
            return
        }
        val state = viewModel.uiState.value
        val params = buildCoachPipParams(
            isCoachingActive = state.isCoachingActive,
            isScoutingActive = state.isManualScoutingActive,
            autoEnter = false
        )
        val entered = runCatching { enterPictureInPictureMode(params) }.getOrDefault(false)
        if (!entered && showFeedbackOnError) {
            viewModel.showStatusMessage(
                "Không thể mở PiP (hãy kiểm tra mục Ảnh trong ảnh trong Thông tin ứng dụng). HLV vẫn hoạt động qua Thanh thông báo."
            )
        }
    }

    private fun refreshPermissions() {
        hasOverlayPermission = Settings.canDrawOverlays(this)
        hasNotificationPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun disableAutoPipBeforeSystemDialog() {
        isLaunchingSystemDialog = true
        val state = viewModel.uiState.value
        syncPictureInPictureParams(
            isCoachingActive = state.isCoachingActive,
            isScoutingActive = state.isManualScoutingActive,
            autoEnter = false
        )
    }

    private fun requestOverlayPermission() {
        disableAutoPipBeforeSystemDialog()
        val packageIntent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        runCatching {
            overlayPermissionLauncher.launch(packageIntent)
        }.onFailure {
            overlayPermissionLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }

    private fun openAppInfoSettings() {
        disableAutoPipBeforeSystemDialog()
        val appInfoIntent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName")
        )
        overlayPermissionLauncher.launch(appInfoIntent)
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            disableAutoPipBeforeSystemDialog()
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun launchMediaProjectionConsent() {
        val projectionManager = getSystemService(MediaProjectionManager::class.java) ?: return
        disableAutoPipBeforeSystemDialog()
        mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun stopCoachAndOverlayServices() {
        stopService(Intent(this, ScreenCaptureService::class.java))
        stopService(Intent(this, FloatingOverlayService::class.java))
        viewModel.onCoachServicesStopped()
    }

    companion object {
        private val PIP_ASPECT_RATIO: Rational = Rational(21, 10)
    }
}
