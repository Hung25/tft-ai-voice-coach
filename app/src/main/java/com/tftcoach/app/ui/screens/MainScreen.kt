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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.WarningAmber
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
import com.tftcoach.app.domain.engine.DeepBrainState
import com.tftcoach.app.domain.vision.ScreenCaptureState
import com.tftcoach.app.service.TtsState
import com.tftcoach.app.ui.MainUiState
import com.tftcoach.app.ui.theme.AmberScout
import com.tftcoach.app.ui.theme.ArcaneCyan
import com.tftcoach.app.ui.theme.CrimsonAlert
import com.tftcoach.app.ui.theme.EmeraldSuccess
import com.tftcoach.app.ui.theme.HextechGold
import com.tftcoach.app.ui.theme.HextechSurface
import com.tftcoach.app.ui.theme.HextechSurfaceElevated
import com.tftcoach.app.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class MainTab(val label: String, val icon: ImageVector) {
    COACH("HLV Live", Icons.Rounded.GraphicEq),
    SETTINGS("Cài đặt", Icons.Rounded.Settings),
    HISTORY("Lịch sử & Học", Icons.Rounded.History)
}

data class MainScreenCallbacks(
    val onRequestOverlayPermission: () -> Unit,
    val onOpenAppInfoSettings: () -> Unit,
    val onRequestNotificationPermission: () -> Unit,
    val onStartCoachAndOverlay: () -> Unit,
    val onStopCoachAndOverlay: () -> Unit,
    val onEnterPipMode: () -> Unit,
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
    val onUpdateTtsConfig: (Float, Float) -> Unit,
    val onSaveMetaDataUrl: (String) -> Unit,
    val onSyncMetaData: (String?) -> Unit,
    val onSubmitMatchPlacement: (matchId: String, placement: Int, compPlayed: String) -> Unit,
    val onAnalyzeLossMatch: (matchId: String) -> Unit,
    val onDeleteMatch: (matchId: String) -> Unit,
    val onDeleteLesson: (lessonId: Long) -> Unit,
    val onDismissBanner: () -> Unit
)

@Composable
fun MainScreen(
    uiState: MainUiState,
    hasOverlayPermission: Boolean,
    hasNotificationPermission: Boolean,
    isPipSupported: Boolean,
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
                    isPipSupported = isPipSupported,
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
    isPipSupported: Boolean,
    callbacks: MainScreenCallbacks,
    onNavigateToSettings: () -> Unit,
    onOpenFinishMatchDialog: (String, String) -> Unit
) {
    val isCaptureRunning = uiState.captureState is ScreenCaptureState.Running
    var showOptionalOverlayHelp by rememberSaveable { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header & Anti-Cheat Read-Only badge
        item {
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
                    shape = RoundedCornerShape(20.dp),
                    color = EmeraldSuccess.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, EmeraldSuccess.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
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
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = HextechSurface),
                    border = BorderStroke(1.dp, AmberScout.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(16.dp)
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
                                        Icons.Rounded.CheckCircle
                                    } else {
                                        Icons.Rounded.WarningAmber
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
                                        Icons.Rounded.CheckCircle
                                    } else {
                                        Icons.Rounded.WarningAmber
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

        // Permissions & Launch Coach Card (PiP-first + Voice/Notification Mode)
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = HextechSurface),
                border = BorderStroke(1.dp, HextechGold.copy(alpha = 0.35f)),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Điều khiển HLV & Cửa sổ nổi PiP",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    // Zero-Overlay PiP + Notification Ready Banner
                    Surface(
                        color = HextechSurfaceElevated,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            1.dp,
                            if (hasOverlayPermission) EmeraldSuccess.copy(alpha = 0.5f) else ArcaneCyan.copy(alpha = 0.45f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (hasOverlayPermission) {
                                    Icons.Rounded.CheckCircle
                                } else {
                                    Icons.Rounded.PictureInPictureAlt
                                },
                                contentDescription = null,
                                tint = if (hasOverlayPermission) EmeraldSuccess else ArcaneCyan,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = when {
                                        hasOverlayPermission -> "Bong bóng nổi (Overlay) + PiP sẵn sàng"
                                        isPipSupported -> "Chế độ nổi PiP + Thanh thông báo sẵn sàng"
                                        else -> "Chế độ Chỉ Giọng Nói + Thanh thông báo sẵn sàng"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (hasOverlayPermission) EmeraldSuccess else ArcaneCyan,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = when {
                                        hasOverlayPermission -> "Chạm bong bóng để mở nút Hỏi AI / Soi bài / Tạm dừng; phụ đề tự ẩn sau vài giây."
                                        isPipSupported -> "Không cần cấp quyền Overlay! Bấm \"Bắt đầu Coach\" rồi mở TFT Mobile — app tự thu nhỏ thành thẻ nổi ở góc màn hình."
                                        else -> "Không cần cấp quyền Overlay! Lệnh đọc trực tiếp qua loa/tai nghe và điều khiển nhanh trên thanh thông báo."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                        }
                    }

                    if (!hasNotificationPermission) {
                        OutlinedButton(
                            onClick = callbacks.onRequestNotificationPermission,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = AmberScout)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Bật thông báo nhanh (hiện phụ đề & nút điều khiển)")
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
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Bắt đầu Coach", fontWeight = FontWeight.Bold)
                            }
                        } else {
                            Button(
                                onClick = callbacks.onStopCoachAndOverlay,
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = CrimsonAlert)
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Dừng Coach", fontWeight = FontWeight.Bold)
                            }
                        }

                        OutlinedButton(onClick = callbacks.onTestVoice) {
                            Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Thử loa")
                        }
                    }

                    if (!isCaptureRunning && uiState.settings.hasActiveProviderKey) {
                        OutlinedButton(
                            onClick = callbacks.onRequestLiveAdvice,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = HextechGold, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Thử hỏi AI Coach ngay (${uiState.settings.activeModel})")
                        }
                    }

                    if (isCaptureRunning) {
                        if (isPipSupported) {
                            Button(
                                onClick = callbacks.onEnterPipMode,
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ArcaneCyan,
                                    contentColor = Color(0xFF042233)
                                )
                            ) {
                                Icon(Icons.Rounded.PictureInPictureAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Thu nhỏ nổi (PiP) để vào TFT Mobile", fontWeight = FontWeight.Bold)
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
                                    imageVector = Icons.Rounded.Visibility,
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
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp))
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

                    // Optional collapsible Overlay setup (never required thanks to PiP + Notification Controls)
                    if (!hasOverlayPermission) {
                        HorizontalDivider(color = HextechSurfaceElevated)
                        TextButton(
                            onClick = { showOptionalOverlayHelp = !showOptionalOverlayHelp },
                            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "Tùy chọn nâng cao: Dùng thêm Bong bóng nổi (Overlay)",
                                style = MaterialTheme.typography.labelMedium,
                                color = TextSecondary
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = if (showOptionalOverlayHelp) {
                                    Icons.Rounded.ExpandLess
                                } else {
                                    Icons.Rounded.ExpandMore
                                },
                                contentDescription = null,
                                tint = TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        if (showOptionalOverlayHelp) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "Chỉ cần dùng nếu bạn muốn bong bóng kéo thả thay cho PiP. Trên Android 13–16 cài APK ngoài, hãy bấm (1) trước rồi vào (2) → biểu tượng ⋮ góc phải trên → \"Cho phép cài đặt bị hạn chế\" (hoặc cài qua ADB).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                                OutlinedButton(
                                    onClick = callbacks.onRequestOverlayPermission,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = AmberScout)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("1. Mở quyền Bong bóng nổi (Overlay)")
                                }
                                OutlinedButton(
                                    onClick = callbacks.onOpenAppInfoSettings,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Rounded.Settings, contentDescription = null, tint = ArcaneCyan)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("2. Mở Thông tin ứng dụng (Cho phép cài đặt hạn chế)")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Live Telemetry & Subtitle Card
        item {
            val obs = uiState.sessionState.latestObservation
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
                shape = RoundedCornerShape(16.dp)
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
                            text = "Trạng thái trận đấu",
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

                    val displayedAdvice = uiState.sessionState.latestSubtitle.ifBlank {
                        uiState.sessionState.lastSpokenAdvice
                    }
                    if (displayedAdvice.isNotBlank()) {
                        Surface(
                            color = HextechSurfaceElevated,
                            shape = RoundedCornerShape(10.dp),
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

        // Target Meta Comp Picker
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = HextechSurface),
                shape = RoundedCornerShape(16.dp)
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
                            text = "Đội hình mục tiêu (Não Nhanh)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (uiState.sessionState.selectedTargetComp != null) {
                            TextButton(onClick = { callbacks.onSelectTargetComp(null) }) {
                                Text("Chơi Flex")
                            }
                        }
                    }

                    if (uiState.metaComps.isEmpty()) {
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
                            uiState.metaComps.take(8).forEach { comp ->
                                val isSelected = uiState.sessionState.selectedTargetComp?.compId == comp.compId
                                FilterChip(
                                    selected = isSelected,
                                    onClick = {
                                        callbacks.onSelectTargetComp(if (isSelected) null else comp)
                                    },
                                    label = {
                                        Text(
                                            text = "[${comp.tier.name}] ${comp.compName} (Lv${comp.rollLevel})",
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
        item {
            Surface(
                color = HextechSurfaceElevated.copy(alpha = 0.65f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Cách dùng nhanh trong trận TFT Mobile",
                        style = MaterialTheme.typography.labelLarge,
                        color = HextechGold
                    )
                    Text(
                        text = "• Bong bóng nổi: Chạm để mở thanh nút nhanh (AI / Soi / Tạm dừng / Ẩn), tự thu gọn sau 4s; giữ tay để soi bài; kéo để di chuyển.\n• Phụ đề trên bong bóng: Tự biến mất sau ~3.5s khi đọc xong (hoặc chạm vào chữ để tắt ngay), không che màn hình game.\n• Thẻ PiP: Chạm vào thẻ để dùng 3 nút Tạm dừng / Soi bài / Hỏi AI, hoặc kéo sang cạnh màn hình để giấu tạm.",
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
        item {
            Text(
                text = "Cài đặt AI & Đồng bộ Meta",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = HextechGold
            )
        }

        // API Provider & Encrypted API Key Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = HextechSurface),
                shape = RoundedCornerShape(16.dp)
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
                            imageVector = if (hasCurrentKey) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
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
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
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
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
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
                                shape = RoundedCornerShape(10.dp),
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
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Dò lại model")
                            }
                        }
                    }
                }
            }
        }

        // Rank Tier & High-Elo Mode Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = HextechSurface),
                shape = RoundedCornerShape(16.dp)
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
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = HextechSurface),
                shape = RoundedCornerShape(16.dp)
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
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = HextechSurface),
                shape = RoundedCornerShape(16.dp)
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
                            Icon(Icons.Rounded.Refresh, contentDescription = null)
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
                    icon = Icons.Rounded.History,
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
                    icon = Icons.Rounded.Psychology,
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
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Xóa trận", tint = TextSecondary)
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
                            Icon(Icons.Rounded.Psychology, contentDescription = null, modifier = Modifier.size(16.dp))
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
                                Icons.Rounded.CheckCircle,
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
                            Icons.Rounded.DeleteOutline,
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
