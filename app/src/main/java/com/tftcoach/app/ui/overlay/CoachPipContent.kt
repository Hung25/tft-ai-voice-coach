package com.tftcoach.app.ui.overlay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tftcoach.app.domain.engine.DeepBrainState
import com.tftcoach.app.domain.vision.ScreenCaptureState
import com.tftcoach.app.ui.MainUiState
import com.tftcoach.app.ui.theme.AmberScout
import com.tftcoach.app.ui.theme.ArcaneCyan
import com.tftcoach.app.ui.theme.CrimsonAlert
import com.tftcoach.app.ui.theme.EmeraldSuccess
import com.tftcoach.app.ui.theme.HextechGold
import com.tftcoach.app.ui.theme.HextechSurface
import com.tftcoach.app.ui.theme.HextechSurfaceElevated
import com.tftcoach.app.ui.theme.ObsidianBg
import com.tftcoach.app.ui.theme.TextPrimary
import com.tftcoach.app.ui.theme.TextSecondary

/**
 * Ultra-compact Picture-in-Picture (PiP) HUD rendered when [com.tftcoach.app.MainActivity] is
 * pinned over TFT Mobile.
 *
 * Works natively on Android 8-16 without requiring `SYSTEM_ALERT_WINDOW` (never blocked by
 * Android 15/16 Enhanced Confirmation Mode on sideloaded APKs). Interactive actions (Pause/Resume,
 * Scout, Ask AI) are provided by Android's PiP `RemoteAction` bar when the user taps the card.
 */
@Composable
fun CoachPipContent(
    uiState: MainUiState,
    modifier: Modifier = Modifier
) {
    val isCaptureRunning = uiState.captureState is ScreenCaptureState.Running
    val isScouting = uiState.isManualScoutingActive
    val isAiBusy = uiState.sessionState.deepBrainState is DeepBrainState.Prefetching ||
        uiState.sessionState.deepBrainState is DeepBrainState.StreamingLive
    val obs = uiState.sessionState.latestObservation
    val contestedCount = uiState.sessionState.contestedSummary.totalContestedOpponents

    val accentColor = when {
        !isCaptureRunning -> TextSecondary
        isScouting -> AmberScout
        !uiState.isCoachingActive -> TextSecondary
        isAiBusy -> ArcaneCyan
        else -> HextechGold
    }

    val statusText = when {
        !isCaptureRunning -> "ĐÃ DỪNG"
        isScouting -> "SOI BÀI"
        !uiState.isCoachingActive -> "TẠM DỪNG"
        uiState.sessionState.deepBrainState is DeepBrainState.StreamingLive -> "AI ĐỌC"
        uiState.sessionState.deepBrainState is DeepBrainState.Prefetching -> "ĐÓN ĐẦU"
        else -> "LIVE"
    }

    val dotColor = when {
        !isCaptureRunning || !uiState.isCoachingActive -> TextSecondary
        isScouting -> AmberScout
        isAiBusy -> ArcaneCyan
        else -> EmeraldSuccess
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        shape = RoundedCornerShape(12.dp),
        color = ObsidianBg,
        border = BorderStroke(1.5.dp, accentColor.copy(alpha = 0.7f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(HextechSurface, ObsidianBg)
                    )
                )
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top bar: status indicator + live Stage / Gold / Contested pills
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = statusText,
                        color = accentColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    obs?.stage?.takeIf { it.isNotBlank() }?.let { stage ->
                        PipMetricPill(text = stage, color = HextechGold)
                    }
                    obs?.gold?.let { gold ->
                        PipMetricPill(text = "${gold}V", color = ArcaneCyan)
                    }
                    if (contestedCount > 0) {
                        PipMetricPill(
                            text = "Tranh $contestedCount",
                            color = if (contestedCount >= 2) CrimsonAlert else AmberScout
                        )
                    }
                }
            }

            // Center: Live AI voice subtitle (2-3 compact lines max)
            val subtitleText = uiState.sessionState.latestSubtitle.takeIf { it.isNotBlank() }
                ?: when {
                    !isCaptureRunning -> "Nhấn mở rộng để bắt đầu HLV."
                    !uiState.isCoachingActive -> "HLV đang tạm dừng đọc lệnh."
                    isScouting -> "Đang soi bàn đối thủ... Lướt qua các nhà rồi tắt Soi bài."
                    else -> "Đang theo dõi màn hình TFT. Lệnh sẽ phát qua loa & hiện tại đây."
                }

            Text(
                text = if (uiState.sessionState.latestSubtitle.isNotBlank()) {
                    "🎙 $subtitleText"
                } else {
                    subtitleText
                },
                color = if (uiState.sessionState.latestSubtitle.isNotBlank()) TextPrimary else TextSecondary,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                fontWeight = if (uiState.sessionState.latestSubtitle.isNotBlank()) {
                    FontWeight.SemiBold
                } else {
                    FontWeight.Normal
                },
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )

            // Bottom subtle footer: Target comp or PiP interaction hint
            val footerText = uiState.sessionState.selectedTargetComp?.let { comp ->
                "Mục tiêu: ${comp.compName} (Cấp ${comp.rollLevel})"
            } ?: "Chạm để Tạm dừng • Soi bài • Hỏi AI"

            Text(
                text = footerText,
                color = TextSecondary.copy(alpha = 0.85f),
                fontSize = 9.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PipMetricPill(
    text: String,
    color: Color
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = HextechSurfaceElevated,
        border = BorderStroke(0.5.dp, color.copy(alpha = 0.55f))
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
        )
    }
}
