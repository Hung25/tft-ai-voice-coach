package com.tftcoach.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tftcoach.app.domain.vision.ScreenCaptureState
import com.tftcoach.app.service.FloatingOverlayService
import com.tftcoach.app.service.ScreenCaptureService
import com.tftcoach.app.ui.MainViewModel
import com.tftcoach.app.ui.screens.MainScreen
import com.tftcoach.app.ui.screens.MainScreenCallbacks
import com.tftcoach.app.ui.theme.TftCoachTheme

/**
 * Main entry point hosting the Jetpack Compose Material 3 dashboard and managing Android runtime
 * permissions (`SYSTEM_ALERT_WINDOW`, `POST_NOTIFICATIONS`, and Read-Only `MediaProjection`).
 */
class MainActivity : ComponentActivity() {

    private val app: TftCoachApplication
        get() = application as TftCoachApplication

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.provideFactory(app)
    }

    private var hasOverlayPermission by mutableStateOf(false)
    private var hasNotificationPermission by mutableStateOf(true)

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        refreshPermissions()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        refreshPermissions()
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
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
        refreshPermissions()

        setContent {
            TftCoachTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val callbacks = remember(viewModel) {
                    MainScreenCallbacks(
                        onRequestOverlayPermission = ::requestOverlayPermission,
                        onOpenAppInfoSettings = ::openAppInfoSettings,
                        onRequestNotificationPermission = ::requestNotificationPermission,
                        onStartCoachAndOverlay = ::launchMediaProjectionConsent,
                        onStopCoachAndOverlay = ::stopCoachAndOverlayServices,
                        onShowOverlayBubble = ::showOverlayBubbleIfPermitted,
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
                        onSelectQueueMode = viewModel::selectMatchQueueMode,
                        onSelectPlaystyleGoal = viewModel::selectPlaystyleGoal,
                        onSelectOverlayHudSize = viewModel::selectOverlayHudSize,
                        onUpdateTtsConfig = viewModel::updateTtsConfig,
                        onSaveMetaDataUrl = viewModel::saveMetaDataUrl,
                        onSyncMetaData = viewModel::syncMetaData,
                        onSubmitMatchPlacement = viewModel::submitMatchPlacementAndReflect,
                        onAnalyzeLossMatch = viewModel::analyzeStoredLossMatch,
                        onAnalyzeAllPendingLosses = viewModel::analyzeAllPendingLosses,
                        onDeleteMatch = viewModel::deleteMatch,
                        onDeleteLesson = viewModel::deleteLesson,
                        onDismissBanner = viewModel::dismissStatusBanner
                    )
                }

                MainScreen(
                    uiState = uiState,
                    hasOverlayPermission = hasOverlayPermission,
                    hasNotificationPermission = hasNotificationPermission,
                    callbacks = callbacks
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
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

    private fun showOverlayBubbleIfPermitted() {
        if (Settings.canDrawOverlays(this)) {
            ContextCompat.startForegroundService(
                this,
                FloatingOverlayService.createStartIntent(this)
            )
        } else {
            requestOverlayPermission()
        }
    }

    private fun requestOverlayPermission() {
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
        val appInfoIntent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName")
        )
        overlayPermissionLauncher.launch(appInfoIntent)
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun launchMediaProjectionConsent() {
        val projectionManager = getSystemService(MediaProjectionManager::class.java) ?: return
        mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun stopCoachAndOverlayServices() {
        stopService(Intent(this, ScreenCaptureService::class.java))
        stopService(Intent(this, FloatingOverlayService::class.java))
        viewModel.onCoachServicesStopped()
    }
}
