package com.tftcoach.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tftcoach.app.data.local.entity.AiLessonEntity
import com.tftcoach.app.data.local.entity.MetaCompEntity
import com.tftcoach.app.data.local.model.MatchWithSnapshots
import com.tftcoach.app.data.local.model.RankTier
import com.tftcoach.app.data.security.AiProvider
import com.tftcoach.app.data.security.MatchQueueMode
import com.tftcoach.app.data.security.OverlayHudSize
import com.tftcoach.app.data.security.PlaystyleGoal
import com.tftcoach.app.domain.engine.DeepBrainState
import com.tftcoach.app.domain.engine.TacticalActionType
import com.tftcoach.app.domain.vision.ScreenCaptureState
import com.tftcoach.app.service.TtsState
import com.tftcoach.app.ui.MainUiState
import com.tftcoach.app.ui.theme.AmberScout
import com.tftcoach.app.ui.theme.ArcaneCyan
import com.tftcoach.app.ui.theme.CoachIcons
import com.tftcoach.app.ui.theme.CrimsonAlert
import com.tftcoach.app.ui.theme.EmeraldSuccess
import com.tftcoach.app.ui.theme.HextechGold
import com.tftcoach.app.ui.theme.HextechSurface
import com.tftcoach.app.ui.theme.HextechSurfaceElevated
import com.tftcoach.app.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val CARD_SHAPE_16 = RoundedCornerShape(16.dp)
private val CARD_SHAPE_14 = RoundedCornerShape(14.dp)
private val CARD_SHAPE_12 = RoundedCornerShape(12.dp)
private val CARD_SHAPE_10 = RoundedCornerShape(10.dp)
private val CARD_SHAPE_8 = RoundedCornerShape(8.dp)
private val BADGE_SHAPE_20 = RoundedCornerShape(20.dp)

@Immutable
private data class HistorySummaryStats(
    val completedCount: Int,
    val top4RatePercent: Int,
    val top1Count: Int,
    val averagePlacementText: String,
    val pendingLossCount: Int
)

private enum class MainTab(val label: String, val icon: ImageVector) {
    COACH("HLV Live", CoachIcons.GraphicEq),
    SETTINGS("Cài đặt", CoachIcons.Settings),
    HISTORY("Lịch sử & Học", CoachIcons.History),
    RESEARCH("AI Server", CoachIcons.Dashboard)
}

@Immutable
data class MainScreenCallbacks(
    val onRequestOverlayPermission: () -> Unit,
    val onOpenAppInfoSettings: () -> Unit,
    val onRequestNotificationPermission: () -> Unit,
    val onStartCoachAndOverlay: () -> Unit,
    val onStopCoachAndOverlay: () -> Unit,
    val onShowOverlayBubble: () -> Unit,
    val onToggleCoachingActive: () -> Unit,
    val onToggleManualScouting: () -> Unit,
    val onRequestLiveAdvice: () -> Unit,
    val onTestVoice: () -> Unit,
    val onSelectTargetComp: (MetaCompEntity?) -> Unit,
    val onSelectProvider: (AiProvider) -> Unit,
    val onSaveApiKey: (AiProvider, String) -> Unit,
    val onDiscoverModel: (AiProvider) -> Unit,
    val onClearApiKey: (AiProvider) -> Unit,
    val onSaveModel: (AiProvider, String) -> Unit,
    val onSelectRankTier: (RankTier) -> Unit,
    val onSetHighEloOverride: (Boolean?) -> Unit,
    val onSelectQueueMode: (MatchQueueMode) -> Unit = {},
    val onSelectPlaystyleGoal: (PlaystyleGoal) -> Unit = {},
    val onSelectOverlayHudSize: (OverlayHudSize) -> Unit = {},
    val onUpdateTtsConfig: (Float, Float) -> Unit,
    val onSaveMetaDataUrl: (String) -> Unit,
    val onSyncMetaData: (String?) -> Unit,
    val onSubmitMatchPlacement: (matchId: String, placement: Int, compPlayed: String) -> Unit,
    val onAnalyzeLossMatch: (matchId: String) -> Unit,
    val onAnalyzeAllPendingLosses: () -> Unit = {},
    val onDeleteMatch: (matchId: String) -> Unit,
    val onDeleteLesson: (lessonId: Long) -> Unit,
    val onDismissBanner: () -> Unit
)

@Composable
fun MainScreen(
    uiState: MainUiState,
    hasOverlayPermission: Boolean,
    hasNotificationPermission: Boolean,
    callbacks: MainScreenCallbacks
) {
    var selectedTab by rememberSaveable { mutableStateOf(MainTab.COACH) }
    val snackbarHostState = remember { SnackbarHostState() }
    var placementDialogMatch by remember { mutableStateOf<Pair<String, String>?>(null) }

    LaunchedEffect(uiState.statusBannerMessage) {
        val message = uiState.statusBannerMessage
        if (!message.isNullOrBlank()) {
            snackbarHostState.showSnackbar(message)
            callbacks.onDismissBanner()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar(containerColor = HextechSurface) {
                MainTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                MainTab.COACH -> CoachDashboardTab(
                    uiState = uiState,
                    hasOverlayPermission = hasOverlayPermission,
                    hasNotificationPermission = hasNotificationPermission,
                    callbacks = callbacks,
                    onNavigateToSettings = { selectedTab = MainTab.SETTINGS },
                    onOpenFinishMatchDialog = { matchId, compName ->
                        placementDialogMatch = matchId to compName
                    }
                )
                MainTab.SETTINGS -> SettingsTab(
                    uiState = uiState,
                    callbacks = callbacks
                )
                MainTab.RESEARCH -> ResearchServerScreen()
                MainTab.HISTORY -> HistoryAndLessonsTab(
                    uiState = uiState,
                    callbacks = callbacks,
                    onOpenPlacementDialog = { matchId, compName ->
                        placementDialogMatch = matchId to compName
                    }
                )
            }
        }
    }

    placementDialogMatch?.let { (matchId, defaultComp) ->
        PlacementResultDialog(
            initialCompPlayed = defaultComp,
            onDismiss = { placementDialogMatch = null },
            onConfirm = { placement, compName ->
                placementDialogMatch = null
                callbacks.onSubmitMatchPlacement(matchId, placement, compName)
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CoachDashboardTab(
    uiState: MainUiState,
    hasOverlayPermission: Boolean,
    hasNotificationPermission: Boolean,
    callbacks: MainScreenCallbacks,
    onNavigateToSettings: () -> Unit,
    onOpenFinishMatchDialog: (String, String) -> Unit
) {
    val isCaptureRunning = uiState.captureState is ScreenCaptureState.Running

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header & Anti-Cheat Read-Only badge
        item(key = "dash_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "TFT AI Voice Coach",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = HextechGold
                    )
                    Text(
                        text = "Patch ${uiState.settings.activePatchVersion} • ${uiState.settings.rankTier.displayNameVi}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
                Surface(
                    shape = BADGE_SHAPE_20,
                    color = EmeraldSuccess.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, EmeraldSuccess.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = CoachIcons.Security,
                            contentDescription = null,
                            tint = EmeraldSuccess,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Anti-Cheat Safe",
                            color = EmeraldSuccess,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // Quick-Setup Checklist (visible whenever API Key or Meta Data still needs 1-tap setup)
        if (!uiState.settings.hasActiveProviderKey || uiState.metaComps.isEmpty()) {
            item(key = "dash_quick_setup") {
                Card(
                    colors = CardDefaults.cardColors(containerColor = HextechSurface),
                    border = BorderStroke(1.dp, AmberScout.copy(alpha = 0.5f)),
                    shape = CARD_SHAPE_16
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Thiết lập nhanh (2 bước trước khi vào trận)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = HextechGold
                        )

                        // Step 1: API Key & Auto Model
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (uiState.settings.hasActiveProviderKey) {
                                        CoachIcons.CheckCircle
                                    } else {
                                        CoachIcons.WarningAmber
                                    },
                                    contentDescription = null,
                                    tint = if (uiState.settings.hasActiveProviderKey) EmeraldSuccess else AmberScout,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column {
                                    Text(
                                        text = "1. API Key AI & tự dò model",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = if (uiState.settings.hasActiveProviderKey) {
                                            "Sẵn sàng: ${uiState.settings.activeModel}"
                                        } else {
                                            "Dán key Gemini miễn phí, app tự tìm model dùng được"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextSecondary
                                    )
                                }
                            }
                            if (!uiState.settings.hasActiveProviderKey) {
                                TextButton(onClick = onNavigateToSettings) {
                                    Text("Nhập Key", fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        // Step 2: Meta Data Sync
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (uiState.metaComps.isNotEmpty()) {
                                        CoachIcons.CheckCircle
                                    } else {
                                        CoachIcons.WarningAmber
                                    },
                                    contentDescription = null,
                                    tint = if (uiState.metaComps.isNotEmpty()) EmeraldSuccess else AmberScout,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column {
                                    Text(
                                        text = "2. Dữ liệu Tướng & Meta TFT",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = if (uiState.metaComps.isNotEmpty()) {
                                            "Đã tải ${uiState.championsCount} tướng • ${uiState.metaComps.size} đội hình"
                                        } else {
                                            "Bấm 1 chạm để tải dữ liệu bản vá hiện tại"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextSecondary
                                    )
                                }
                            }
                            if (uiState.metaComps.isEmpty()) {
                                OutlinedButton(
                                    onClick = { callbacks.onSyncMetaData(null) },
                                    enabled = !uiState.isSyncingMeta,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    if (uiState.isSyncingMeta) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    } else {
                                        Text("Đồng bộ")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Permissions & Launch Coach Card (Floating Overlay Bubble)
        item(key = "dash_launch_coach") {
            Card(
                colors = CardDefaults.cardColors(containerColor = HextechSurface),
                border = BorderStroke(1.dp, HextechGold.copy(alpha = 0.35f)),
                shape = CARD_SHAPE_16
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Điều khiển HLV & Bong bóng nổi",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    if (!hasOverlayPermission || !hasNotificationPermission) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!hasOverlayPermission) {
                                Surface(
                                    color = HextechSurfaceElevated,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, AmberScout.copy(alpha = 0.45f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = "Cấp quyền Bong bóng nổi (Hiển thị trên ứng dụng khác)",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = AmberScout,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "Trên Android 13–16: bấm (1) trước → mở (2) → chọn ⋮ góc phải trên → \"Cho phép cài đặt bị hạn chế\" → quay lại bật. Nếu cài qua ADB, chạy: adb shell appops set com.tftcoach.app SYSTEM_ALERT_WINDOW allow",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary
                                        )
                                        OutlinedButton(
                                            onClick = callbacks.onRequestOverlayPermission,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Icon(CoachIcons.WarningAmber, contentDescription = null, tint = AmberScout)
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text("1. Mở quyền Bong bóng nổi (Overlay)")
                                        }
                                        OutlinedButton(
                                            onClick = callbacks.onOpenAppInfoSettings,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Icon(CoachIcons.Settings, contentDescription = null, tint = ArcaneCyan)
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text("2. Mở Thông tin ứng dụng")
                                        }
                                    }
                                }
                            }
                            if (!hasNotificationPermission) {
                                OutlinedButton(
                                    onClick = callbacks.onRequestNotificationPermission,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(CoachIcons.WarningAmber, contentDescription = null, tint = AmberScout)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Cấp quyền thông báo nền (Android 13+)")
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (!isCaptureRunning) {
                            Button(
                                onClick = callbacks.onStartCoachAndOverlay,
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = HextechGold)
                            ) {
                                Icon(CoachIcons.PlayArrow, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Bắt đầu Coach", fontWeight = FontWeight.Bold)
                            }
                        } else {
                            Button(
                                onClick = callbacks.onStopCoachAndOverlay,
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = CrimsonAlert)
                            ) {
                                Icon(CoachIcons.Stop, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Dừng Coach", fontWeight = FontWeight.Bold)
                            }
                        }

                        OutlinedButton(onClick = callbacks.onTestVoice) {
                            Icon(CoachIcons.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Thử loa")
                        }
                    }

                    if (!isCaptureRunning && uiState.settings.hasActiveProviderKey) {
                        OutlinedButton(
                            onClick = callbacks.onRequestLiveAdvice,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(CoachIcons.AutoAwesome, contentDescription = null, tint = HextechGold, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Thử hỏi AI Coach ngay (${uiState.settings.activeModel})")
                        }
                    }

                    if (isCaptureRunning) {
                        if (hasOverlayPermission) {
                            OutlinedButton(
                                onClick = callbacks.onShowOverlayBubble,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(CoachIcons.GraphicEq, contentDescription = null, tint = ArcaneCyan, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Hiện lại bong bóng nổi")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = callbacks.onToggleCoachingActive,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = if (uiState.isCoachingActive) "Tạm dừng" else "Tiếp tục",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            OutlinedButton(
                                onClick = callbacks.onToggleManualScouting,
                                modifier = Modifier.weight(1f),
                                border = if (uiState.isManualScoutingActive) {
                                    BorderStroke(1.5.dp, AmberScout)
                                } else {
                                    ButtonDefaults.outlinedButtonBorder(enabled = true)
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Icon(
                                    imageVector = CoachIcons.Visibility,
                                    contentDescription = null,
                                    tint = if (uiState.isManualScoutingActive) AmberScout else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (uiState.isManualScoutingActive) "Xong soi" else "Soi bài",
                                    color = if (uiState.isManualScoutingActive) AmberScout else MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            OutlinedButton(
                                onClick = callbacks.onRequestLiveAdvice,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Icon(CoachIcons.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Hỏi AI",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    val ttsStatusLabel = when (val tts = uiState.ttsState) {
                        TtsState.Initializing -> "TTS: Đang khởi tạo..."
                        is TtsState.Ready -> if (tts.vietnameseSupported) "TTS: Tiếng Việt sẵn sàng" else "TTS: Sẵn sàng (mặc định hệ thống)"
                        is TtsState.Error -> "TTS lỗi: ${tts.reason}"
                        TtsState.Released -> "TTS: Đã tắt"
                    }
                    val apiStatusLabel = if (uiState.settings.hasActiveProviderKey) {
                        "${uiState.settings.provider.displayName}: ${uiState.settings.activeModel}"
                    } else {
                        "${uiState.settings.provider.displayName}: Chưa nhập API Key"
                    }
                    Text(
                        text = "$ttsStatusLabel • $apiStatusLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (uiState.settings.hasActiveProviderKey) TextSecondary else AmberScout
                    )
                }
            }
        }

        // Tactical Strategy Mode Card (Normal Practice vs Ranked + Playstyle + HUD Size)
        item(key = "dash_strategy_mode") {
            Card(
                colors = CardDefaults.cardColors(containerColor = HextechSurface),
                border = BorderStroke(1.dp, ArcaneCyan.copy(alpha = 0.3f)),
                shape = CARD_SHAPE_16
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Chế độ trận & Chiến thuật tối ưu thắng",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = ArcaneCyan
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MatchQueueMode.entries.forEach { mode ->
                            FilterChip(
                                selected = uiState.settings.matchQueueMode == mode,
                                onClick = { callbacks.onSelectQueueMode(mode) },
                                label = { Text(mode.displayNameVi, fontSize = 12.sp) }
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PlaystyleGoal.entries.forEach { goal ->
                            FilterChip(
                                selected = uiState.settings.playstyleGoal == goal,
                                onClick = { callbacks.onSelectPlaystyleGoal(goal) },
                                label = { Text(goal.displayNameVi, fontSize = 12.sp) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Cỡ bảng HUD Nổi (Chỉ Đọc):",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OverlayHudSize.entries.forEach { size ->
                                FilterChip(
                                    selected = uiState.settings.overlayHudSize == size,
                                    onClick = { callbacks.onSelectOverlayHudSize(size) },
                                    label = { Text(size.shortLabel, fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Live Telemetry, Quantitative Simulation & Subtitle Card
        item(key = "dash_live_telemetry") {
            val obs = uiState.sessionState.latestObservation
            val plan = uiState.sessionState.tacticalPlan
            val deepState = uiState.sessionState.deepBrainState
            val deepLabel = when (deepState) {
                DeepBrainState.Idle -> "Sẵn sàng"
                is DeepBrainState.Prefetching -> "Đang đón đầu (${deepState.stage})..."
                is DeepBrainState.PrefetchedReady -> "Đã chuẩn bị lệnh (${deepState.stage})"
                is DeepBrainState.StreamingLive -> "Đang đọc trực tiếp..."
                is DeepBrainState.Error -> "Lỗi AI: ${deepState.message}"
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = HextechSurface),
                shape = CARD_SHAPE_16
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Trạng thái & Phân tích 3 vòng",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = deepLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (deepState is DeepBrainState.Error) CrimsonAlert else ArcaneCyan,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        TelemetryStat("Stage", obs?.stage ?: "--")
                        TelemetryStat("Vàng", obs?.gold?.toString() ?: "--")
                        TelemetryStat("Cấp", obs?.level?.toString() ?: "--")
                        TelemetryStat("Máu", obs?.hp?.toString() ?: "--")
                        TelemetryStat(
                            "Tranh bài",
                            "${uiState.sessionState.contestedSummary.totalContestedOpponents} nhà"
                        )
                    }

                    if (plan != null) {
                        val actionColor = when (plan.recommendedAction) {
                            TacticalActionType.PIVOT_COMP, TacticalActionType.ROLL_STABILIZE -> CrimsonAlert
                            TacticalActionType.SLAM_ITEMS -> AmberScout
                            TacticalActionType.PUSH_LEVEL_XP -> ArcaneCyan
                            TacticalActionType.SLOW_ROLL_50 -> HextechGold
                            TacticalActionType.ECON_INTEREST -> EmeraldSuccess
                        }
                        Surface(
                            color = HextechSurfaceElevated,
                            border = BorderStroke(1.dp, actionColor.copy(alpha = 0.55f)),
                            shape = CARD_SHAPE_12,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "⚡ ${plan.recommendedAction.badgeLabelVi}",
                                        color = actionColor,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    )
                                    Text(
                                        text = "Dự báo Top 4: ~${plan.estimatedTop4ChancePercent}%",
                                        color = HextechGold,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp
                                    )
                                }
                                Text(
                                    text = plan.headlineVi,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = plan.rationaleVi,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                                Text(
                                    text = "Giả định 3 vòng: Giữ lãi ~${plan.simulation.projectedGoldHold3Rounds}g • Đẩy XP ~${plan.simulation.projectedGoldPushXp3Rounds}g • Sàn roll ${plan.simulation.recommendedRollFloorGold}g",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ArcaneCyan
                                )
                                plan.primaryCarryOdds?.let { odds ->
                                    val goldNote = if (odds.expectedGoldPerCopy >= 999) "chưa mở cấp" else "~${odds.expectedGoldPerCopy}g/con"
                                    Text(
                                        text = "Xác suất ${odds.championName} (${odds.cost}g): bể còn ${odds.remainingPool}/${odds.totalPoolSize} • ${odds.hitInBudgetChancePercent.roundToInt()}% ra với ${plan.simulation.rollBudgetGold}g ($goldNote)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (odds.remainingPool <= 3) CrimsonAlert else TextSecondary
                                    )
                                }
                                plan.suggestedPivot?.let { pivot ->
                                    OutlinedButton(
                                        onClick = { callbacks.onSelectTargetComp(pivot.comp) },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "Xoay mục tiêu sang ${pivot.comp.compName} (Điểm ${pivot.totalScore}, trống bài)",
                                            color = EmeraldSuccess,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val displayedAdvice = uiState.sessionState.latestSubtitle.ifBlank {
                        uiState.sessionState.lastSpokenAdvice
                    }
                    if (displayedAdvice.isNotBlank()) {
                        Surface(
                            color = HextechSurfaceElevated,
                            shape = CARD_SHAPE_10,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "🎙 $displayedAdvice",
                                modifier = Modifier.padding(10.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    uiState.sessionState.activeMatchId?.let { activeId ->
                        OutlinedButton(
                            onClick = {
                                onOpenFinishMatchDialog(
                                    activeId,
                                    uiState.sessionState.selectedTargetComp?.compName ?: "Flex"
                                )
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Kết thúc trận & Nhập Top 1–8 (${uiState.sessionState.snapshotsRecordedCount} vòng)")
                        }
                    }
                }
            }
        }

        // Target Meta Comp Picker (Live Lobby-Scored Priority Selection)
        item(key = "dash_target_comps") {
            val rankedScores = uiState.sessionState.tacticalPlan?.rankedComps.orEmpty()
            val scoreById = remember(rankedScores) { rankedScores.associateBy { it.comp.compId } }
            val topOrderedComps = remember(rankedScores, uiState.metaComps) {
                if (rankedScores.isNotEmpty()) {
                    rankedScores.take(8).map { it.comp }
                } else {
                    uiState.metaComps.take(8)
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = HextechSurface),
                shape = CARD_SHAPE_16
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Đội hình ưu tiên (Xếp hạng theo Lobby)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (uiState.sessionState.selectedTargetComp != null) {
                            TextButton(onClick = { callbacks.onSelectTargetComp(null) }) {
                                Text("Chơi Flex")
                            }
                        }
                    }

                    if (topOrderedComps.isEmpty()) {
                        Text(
                            text = "Chưa có dữ liệu Meta trong Room DB. Bấm Đồng bộ ở bước 2 phía trên để tải ngay.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            topOrderedComps.forEach { comp ->
                                val isSelected = uiState.sessionState.selectedTargetComp?.compId == comp.compId
                                val scored = scoreById[comp.compId]
                                val scoreLabel = scored?.let { " • ${it.totalScore}đ" }.orEmpty()
                                FilterChip(
                                    selected = isSelected,
                                    onClick = {
                                        callbacks.onSelectTargetComp(if (isSelected) null else comp)
                                    },
                                    label = {
                                        Text(
                                            text = "[${comp.tier.name}] ${comp.compName} (Lv${comp.rollLevel}$scoreLabel)",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Usage Hint Card
        item(key = "dash_usage_hint") {
            Surface(
                color = HextechSurfaceElevated.copy(alpha = 0.65f),
                shape = CARD_SHAPE_14,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Thao tác trên Bong bóng & HUD Nổi trong game",
                        style = MaterialTheme.typography.labelLarge,
                        color = HextechGold
                    )
                    Text(
                        text = "• Chạm bong bóng: Mở thanh nhanh (HUD / AI / Soi / Tạm / Ẩn) — bấm HUD để mở bảng đa tab xem giả lập 3 vòng, tỷ lệ ra tướng & xoay bài trống.\n• Giữ tay vào bong bóng: Bật chế độ Soi bài bán tự động — thả tay để AI phân tích đón đầu & tính lại bể tướng.\n• Chơi Đấu Thường trước và nhập Top sau mỗi trận để AI tích lũy bài học trước khi leo Rank.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun TelemetryStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = label, fontSize = 11.sp, color = TextSecondary)
        Text(text = value, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = HextechGold)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsTab(
    uiState: MainUiState,
    callbacks: MainScreenCallbacks
) {
    val settings = uiState.settings
    var apiKeyInput by rememberSaveable(settings.provider) { mutableStateOf("") }
    var modelInput by rememberSaveable(settings.provider, settings.activeModel) {
        mutableStateOf(settings.activeModel)
    }
    var metaUrlInput by rememberSaveable(settings.metaDataUrl) {
        mutableStateOf(settings.metaDataUrl)
    }
    var speechRate by remember(settings.ttsSpeechRate) { mutableFloatStateOf(settings.ttsSpeechRate) }
    var pitch by remember(settings.ttsPitch) { mutableFloatStateOf(settings.ttsPitch) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "settings_header") {
            Text(
                text = "Cài đặt AI & Đồng bộ Meta",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = HextechGold
            )
        }

        // API Provider & Encrypted API Key Card
        item(key = "settings_api_provider") {
            Card(
                colors = CardDefaults.cardColors(containerColor = HextechSurface),
                shape = CARD_SHAPE_16
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Nhà cung cấp AI (Streaming SSE)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        AiProvider.entries.forEach { provider ->
                            FilterChip(
                                selected = settings.provider == provider,
                                onClick = { callbacks.onSelectProvider(provider) },
                                label = { Text(provider.displayName) }
                            )
                        }
                    }

                    val hasCurrentKey = settings.hasActiveProviderKey
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (hasCurrentKey) CoachIcons.CheckCircle else CoachIcons.WarningAmber,
                            contentDescription = null,
                            tint = if (hasCurrentKey) EmeraldSuccess else AmberScout,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (hasCurrentKey) {
                                "Đã lưu khóa ${settings.provider.displayName} bằng EncryptedSharedPreferences"
                            } else {
                                "Chưa lưu khóa cho ${settings.provider.displayName}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (hasCurrentKey) EmeraldSuccess else AmberScout
                        )
                    }

                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        label = { Text("Dán API Key ${settings.provider.displayName}") },
                        placeholder = {
                            Text(if (settings.provider == AiProvider.GEMINI) "AIza..." else "sk-...")
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                callbacks.onSaveApiKey(settings.provider, apiKeyInput)
                                apiKeyInput = ""
                            },
                            enabled = !uiState.isDiscoveringModel && apiKeyInput.isNotBlank(),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (uiState.isDiscoveringModel) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Đang dò model...")
                            } else {
                                Icon(CoachIcons.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Lưu & Dò model", fontWeight = FontWeight.Bold)
                            }
                        }
                        if (hasCurrentKey) {
                            OutlinedButton(
                                onClick = { callbacks.onClearApiKey(settings.provider) },
                                enabled = !uiState.isDiscoveringModel
                            ) {
                                Text("Xóa khóa", color = CrimsonAlert)
                            }
                        }
                    }

                    if (uiState.isDiscoveringModel) {
                        Text(
                            text = "Đang kiểm tra khóa và tự động dò model nhanh nhất dùng được trên tài khoản của bạn...",
                            style = MaterialTheme.typography.bodySmall,
                            color = ArcaneCyan
                        )
                    } else {
                        uiState.verifiedModelStatus?.let { status ->
                            Surface(
                                color = EmeraldSuccess.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, EmeraldSuccess.copy(alpha = 0.45f)),
                                shape = CARD_SHAPE_10,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = CoachIcons.CheckCircle,
                                        contentDescription = null,
                                        tint = EmeraldSuccess,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = status,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = EmeraldSuccess,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                        uiState.modelDiscoveryError?.let { errorMsg ->
                            Surface(
                                color = CrimsonAlert.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, CrimsonAlert.copy(alpha = 0.45f)),
                                shape = CARD_SHAPE_10,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = errorMsg,
                                    modifier = Modifier.padding(10.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CrimsonAlert
                                )
                            }
                        }
                    }

                    if (uiState.activeDiscoveredModels.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Model tìm thấy trên khóa này (chạm để chọn):",
                                style = MaterialTheme.typography.labelMedium,
                                color = ArcaneCyan
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                uiState.activeDiscoveredModels.forEach { candidateModel ->
                                    FilterChip(
                                        selected = settings.activeModel.equals(candidateModel, ignoreCase = true),
                                        onClick = {
                                            modelInput = candidateModel
                                            callbacks.onSaveModel(settings.provider, candidateModel)
                                        },
                                        label = { Text(candidateModel, fontSize = 12.sp) }
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = HextechSurfaceElevated)

                    OutlinedTextField(
                        value = modelInput,
                        onValueChange = { modelInput = it },
                        label = { Text("Model đang dùng (mặc định: ${settings.provider.defaultModel})") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { callbacks.onSaveModel(settings.provider, modelInput) },
                            enabled = !uiState.isDiscoveringModel,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Lưu model")
                        }
                        if (hasCurrentKey) {
                            OutlinedButton(
                                onClick = { callbacks.onDiscoverModel(settings.provider) },
                                enabled = !uiState.isDiscoveringModel,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(CoachIcons.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Dò lại model")
                            }
                        }
                    }
                }
            }
        }

        // Rank Tier & High-Elo Mode Card
        item(key = "settings_rank_tier") {
            Card(
                colors = CardDefaults.cardColors(containerColor = HextechSurface),
                shape = CARD_SHAPE_16
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Mức Rank hiện tại",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        RankTier.entries.forEach { tier ->
                            FilterChip(
                                selected = settings.rankTier == tier,
                                onClick = { callbacks.onSelectRankTier(tier) },
                                label = { Text(tier.displayNameVi) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Chế độ Rank Cao (Nhắc ghép đồ < 8s)",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Tự động bật từ Kim Cương trở lên hoặc bật thủ công.",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                        Switch(
                            checked = settings.isHighEloCoachEnabled,
                            onCheckedChange = { enabled -> callbacks.onSetHighEloOverride(enabled) }
                        )
                    }
                }
            }
        }

        // TTS Voice Speed & Pitch Card
        item(key = "settings_tts_voice") {
            Card(
                colors = CardDefaults.cardColors(containerColor = HextechSurface),
                shape = CARD_SHAPE_16
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Giọng đọc Tiếng Việt (Streaming TTS)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Tốc độ đọc: ${String.format(Locale.US, "%.2fx", speechRate)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    Slider(
                        value = speechRate,
                        onValueChange = { speechRate = it },
                        onValueChangeFinished = { callbacks.onUpdateTtsConfig(speechRate, pitch) },
                        valueRange = 0.7f..1.8f
                    )
                    Text(
                        text = "Cao độ giọng: ${String.format(Locale.US, "%.2f", pitch)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    Slider(
                        value = pitch,
                        onValueChange = { pitch = it },
                        onValueChangeFinished = { callbacks.onUpdateTtsConfig(speechRate, pitch) },
                        valueRange = 0.7f..1.4f
                    )
                }
            }
        }

        // Meta JSON Sync Card
        item(key = "settings_meta_sync") {
            Card(
                colors = CardDefaults.cardColors(containerColor = HextechSurface),
                shape = CARD_SHAPE_16
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Đồng bộ dữ liệu Meta (Room DB)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Hiện lưu: ${uiState.championsCount} tướng • ${uiState.itemsCount} trang bị • ${uiState.metaComps.size} đội hình (Patch ${settings.activePatchVersion})",
                        style = MaterialTheme.typography.bodySmall,
                        color = ArcaneCyan
                    )

                    OutlinedTextField(
                        value = metaUrlInput,
                        onValueChange = { metaUrlInput = it },
                        label = { Text("URL nguồn Meta JSON (CommunityDragon / GitHub)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (metaUrlInput.trim() != com.tftcoach.app.data.security.CoachSettings.DEFAULT_META_DATA_URL) {
                        TextButton(
                            onClick = {
                                metaUrlInput = com.tftcoach.app.data.security.CoachSettings.DEFAULT_META_DATA_URL
                                callbacks.onSaveMetaDataUrl(metaUrlInput)
                            }
                        ) {
                            Text("Khôi phục nguồn CommunityDragon Tiếng Việt mặc định")
                        }
                    }

                    Button(
                        onClick = {
                            callbacks.onSaveMetaDataUrl(metaUrlInput)
                            callbacks.onSyncMetaData(metaUrlInput)
                        },
                        enabled = !uiState.isSyncingMeta,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (uiState.isSyncingMeta) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Đang đồng bộ Meta...")
                        } else {
                            Icon(CoachIcons.Refresh, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Đồng bộ dữ liệu Meta ngay")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryAndLessonsTab(
    uiState: MainUiState,
    callbacks: MainScreenCallbacks,
    onOpenPlacementDialog: (String, String) -> Unit
) {
    var showLessonsSection by rememberSaveable { mutableStateOf(false) }

    val historyStats = remember(uiState.matchesWithSnapshots) {
        var completed = 0
        var top4 = 0
        var top1 = 0
        var placementSum = 0
        var pendingLosses = 0
        for (item in uiState.matchesWithSnapshots) {
            val placement = item.match.finalPlacement
            if (placement in 1..8) {
                completed++
                placementSum += placement
                if (placement <= 4) top4++
                if (placement == 1) top1++
            }
            if (item.match.isLossEligibleForReflection && item.snapshots.isNotEmpty()) {
                pendingLosses++
            }
        }
        val top4Rate = if (completed == 0) 0 else ((top4 * 100.0) / completed).roundToInt()
        val avgText = if (completed == 0) "--" else String.format(Locale.US, "%.2f", placementSum.toDouble() / completed)
        HistorySummaryStats(
            completedCount = completed,
            top4RatePercent = top4Rate,
            top1Count = top1,
            averagePlacementText = avgText,
            pendingLossCount = pendingLosses
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Text(
            text = "Lịch sử trận & Tự học AI",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = HextechGold
        )
        Spacer(modifier = Modifier.height(10.dp))

        // Winrate & AI Self-Learning Progress Summary Card
        Card(
            colors = CardDefaults.cardColors(containerColor = HextechSurface),
            border = BorderStroke(1.dp, HextechGold.copy(alpha = 0.3f)),
            shape = CARD_SHAPE_14,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TelemetryStat("Trận xong", "${historyStats.completedCount}")
                    TelemetryStat("Top 4", "${historyStats.top4RatePercent}%")
                    TelemetryStat("Top 1", "${historyStats.top1Count}")
                    TelemetryStat("Avg Top", historyStats.averagePlacementText)
                    TelemetryStat("Bài học", "${uiState.aiLessons.size}")
                }
                if (historyStats.pendingLossCount > 0) {
                    Button(
                        onClick = callbacks.onAnalyzeAllPendingLosses,
                        enabled = uiState.isAnalyzingMatchId == null,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (uiState.isAnalyzingMatchId == "BATCH") {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Đang tự học các trận thua...")
                        } else {
                            Icon(CoachIcons.Psychology, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Tự học tất cả trận thua (${historyStats.pendingLossCount} trận)")
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilterChip(
                selected = !showLessonsSection,
                onClick = { showLessonsSection = false },
                label = { Text("Trận đấu (${uiState.matchesWithSnapshots.size})") }
            )
            FilterChip(
                selected = showLessonsSection,
                onClick = { showLessonsSection = true },
                label = { Text("Bài học AI (${uiState.aiLessons.size})") }
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (!showLessonsSection) {
            if (uiState.matchesWithSnapshots.isEmpty()) {
                EmptyStateCard(
                    icon = CoachIcons.History,
                    title = "Chưa có lịch sử trận đấu",
                    subtitle = "Khi bật Coach chơi TFT, hệ thống sẽ tự ghi nhận diễn biến từng vòng (round_snapshots) để phân tích tự học sau trận."
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    items(uiState.matchesWithSnapshots, key = { it.match.matchId }) { item ->
                        MatchHistoryCard(
                            relation = item,
                            isAnalyzing = uiState.isAnalyzingMatchId == item.match.matchId,
                            onEnterPlacement = {
                                onOpenPlacementDialog(item.match.matchId, item.match.compPlayed)
                            },
                            onAnalyzeLoss = { callbacks.onAnalyzeLossMatch(item.match.matchId) },
                            onDelete = { callbacks.onDeleteMatch(item.match.matchId) }
                        )
                    }
                }
            }
        } else {
            if (uiState.aiLessons.isEmpty()) {
                EmptyStateCard(
                    icon = CoachIcons.Psychology,
                    title = "Chưa có bài học tự rút ra",
                    subtitle = "Khi kết thúc Top 5–8 và phân tích trận thua, AI sẽ lưu 1–2 quy tắc cốt lõi vào Room DB để nhắc bạn ở các trận sau."
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    items(uiState.aiLessons, key = { it.lessonId }) { lesson ->
                        AiLessonCard(
                            lesson = lesson,
                            onDelete = { callbacks.onDeleteLesson(lesson.lessonId) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MatchHistoryCard(
    relation: MatchWithSnapshots,
    isAnalyzing: Boolean,
    onEnterPlacement: () -> Unit,
    onAnalyzeLoss: () -> Unit,
    onDelete: () -> Unit
) {
    val match = relation.match
    val placementColor = when (match.finalPlacement) {
        1 -> HextechGold
        in 2..4 -> EmeraldSuccess
        in 5..8 -> CrimsonAlert
        else -> ArcaneCyan
    }
    val placementLabel = if (match.finalPlacement in 1..8) "Top ${match.finalPlacement}" else "Đang chơi"
    val formattedDate = remember(match.timestamp) {
        SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(match.timestamp))
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = HextechSurface),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        color = placementColor.copy(alpha = 0.18f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = placementLabel,
                            color = placementColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = match.compPlayed.ifBlank { "Flex" },
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "$formattedDate • Patch ${match.patchVersion} • ${relation.snapshots.size} vòng",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
                IconButton(onClick = onDelete) {
                    Icon(CoachIcons.DeleteOutline, contentDescription = "Xóa trận", tint = TextSecondary)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (match.finalPlacement == 0) {
                    OutlinedButton(onClick = onEnterPlacement) {
                        Text("Nhập Top 1–8")
                    }
                } else if (match.isLossEligibleForReflection && relation.snapshots.isNotEmpty()) {
                    Button(
                        onClick = onAnalyzeLoss,
                        enabled = !isAnalyzing
                    ) {
                        if (isAnalyzing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Đang rút bài học...")
                        } else {
                            Icon(CoachIcons.Psychology, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Phân tích tự học")
                        }
                    }
                } else if (match.isAnalyzed) {
                    AssistChip(
                        onClick = {},
                        label = { Text("Đã rút bài học") },
                        leadingIcon = {
                            Icon(
                                CoachIcons.CheckCircle,
                                contentDescription = null,
                                tint = EmeraldSuccess,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun AiLessonCard(
    lesson: AiLessonEntity,
    onDelete: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = HextechSurface),
        border = BorderStroke(1.dp, ArcaneCyan.copy(alpha = 0.25f)),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = ArcaneCyan.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = lesson.triggerContext,
                        color = ArcaneCyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Trọng số ${String.format(Locale.US, "%.1f", lesson.weight)}",
                        fontSize = 11.sp,
                        color = HextechGold
                    )
                    IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                        Icon(
                            CoachIcons.DeleteOutline,
                            contentDescription = "Xóa bài học",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Text(
                text = lesson.lessonRule,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            Text(
                text = "Patch ${lesson.patchVersion} • Rank ${lesson.rankTier.displayNameVi}",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
            )
        }
    }
}

@Composable
private fun EmptyStateCard(
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = HextechSurface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(HextechSurfaceElevated),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = HextechGold)
            }
            Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlacementResultDialog(
    initialCompPlayed: String,
    onDismiss: () -> Unit,
    onConfirm: (placement: Int, compPlayed: String) -> Unit
) {
    var selectedPlacement by remember { mutableIntStateOf(6) }
    var compName by remember { mutableStateOf(initialCompPlayed) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Nhập thứ hạng trận đấu") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Nếu bạn kết thúc Top 5–8, AI sẽ tự động phân tích toàn bộ vòng đấu và rút ra 1–2 bài học.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    (1..8).forEach { rank ->
                        FilterChip(
                            selected = selectedPlacement == rank,
                            onClick = { selectedPlacement = rank },
                            label = { Text("Top $rank") }
                        )
                    }
                }
                OutlinedTextField(
                    value = compName,
                    onValueChange = { compName = it },
                    label = { Text("Đội hình đã chơi") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(selectedPlacement, compName) }) {
                Text(if (selectedPlacement >= 5) "Lưu & Tự học" else "Lưu kết quả")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Hủy")
            }
        }
    )
}
