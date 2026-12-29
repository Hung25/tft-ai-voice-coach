package com.tftcoach.app.ui.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.RemoveRedEye
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tftcoach.app.ui.theme.AmberScout
import com.tftcoach.app.ui.theme.ArcaneCyan
import com.tftcoach.app.ui.theme.CrimsonAlert
import com.tftcoach.app.ui.theme.EmeraldSuccess
import com.tftcoach.app.ui.theme.GlassBorderLight
import com.tftcoach.app.ui.theme.GlassBorderSubtle
import com.tftcoach.app.ui.theme.GlassSurface
import com.tftcoach.app.ui.theme.HextechGold
import com.tftcoach.app.ui.theme.TextPrimary
import com.tftcoach.app.ui.theme.TextSecondary
import kotlin.math.hypot
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Immutable display state for the lightweight Liquid Glass floating overlay.
 */
data class OverlayBubbleState(
    val isCoachingActive: Boolean = true,
    val isScoutingMode: Boolean = false,
    val isPrefetching: Boolean = false,
    val subtitleText: String = "",
    val contestedOpponentsCount: Int = 0
)

/**
 * Lightweight Liquid Glass Floating Coach Bubble + 1-line subtitle pill.
 *
 * Uses translucent alpha surfaces + subtle gradient glass rim (NO heavy RenderEffect blur shader)
 * so TFT Mobile keeps maximum FPS on every Android 8-15 device.
 *
 * Gestures on the bubble:
 * - **Tap:** Toggle Coach Active / Paused
 * - **Long-Press & Hold (>= 350ms):** Activate Semi-Auto Scouting ("Đang soi bài") until released
 * - **Drag:** Smoothly reposition bubble via WindowManager delta callbacks
 */
@Composable
fun FloatingCoachBubble(
    state: OverlayBubbleState,
    onTapToggleCoach: () -> Unit,
    onScoutingHoldChanged: (Boolean) -> Unit,
    onDragDelta: (dx: Float, dy: Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val latestOnTap by rememberUpdatedState(onTapToggleCoach)
    val latestOnHold by rememberUpdatedState(onScoutingHoldChanged)
    val latestOnDrag by rememberUpdatedState(onDragDelta)

    val touchSlop = LocalViewConfiguration.current.touchSlop
    val coroutineScope = rememberCoroutineScope()
    var isHoldingLocal by remember { mutableStateOf(false) }

    val scoutingActive = state.isScoutingMode || isHoldingLocal

    val accentColor = when {
        scoutingActive -> AmberScout
        !state.isCoachingActive -> TextSecondary
        state.isPrefetching -> HextechGold
        else -> ArcaneCyan
    }

    val glassRimBrush = Brush.linearGradient(
        colors = listOf(
            accentColor.copy(alpha = 0.85f),
            GlassBorderLight,
            accentColor.copy(alpha = 0.35f)
        )
    )

    val pillText = when {
        scoutingActive -> "Đang soi bài đối thủ..."
        !state.isCoachingActive -> "HLV tạm dừng"
        state.subtitleText.isNotBlank() -> state.subtitleText
        state.isPrefetching -> "Đang đón đầu chiến thuật..."
        else -> ""
    }

    Row(
        modifier = modifier.padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Ultra-compact 52dp Liquid Glass Bubble
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0xD6152238),
                            GlassSurface
                        )
                    )
                )
                .border(width = 1.5.dp, brush = glassRimBrush, shape = CircleShape)
                .pointerInput(touchSlop) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startPos = down.position
                        var totalMoved = 0f
                        var isDragging = false
                        var holdTriggered = false

                        val holdJob: Job = coroutineScope.launch {
                            delay(HOLD_TO_SCOUT_DELAY_MS)
                            if (!isDragging) {
                                holdTriggered = true
                                isHoldingLocal = true
                                latestOnHold(true)
                            }
                        }

                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: event.changes.firstOrNull()
                                    ?: break

                                if (!change.pressed) {
                                    break
                                }

                                val delta = change.position - change.previousPosition
                                totalMoved = hypot(
                                    (change.position.x - startPos.x),
                                    (change.position.y - startPos.y)
                                )

                                if (!holdTriggered && !isDragging && totalMoved > touchSlop) {
                                    isDragging = true
                                    holdJob.cancel()
                                }

                                if (isDragging && (delta.x != 0f || delta.y != 0f)) {
                                    change.consume()
                                    latestOnDrag(delta.x, delta.y)
                                }
                            }
                        } finally {
                            holdJob.cancel()
                            if (holdTriggered) {
                                isHoldingLocal = false
                                latestOnHold(false)
                            } else if (!isDragging) {
                                latestOnTap()
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = when {
                    scoutingActive -> Icons.Rounded.RemoveRedEye
                    state.isCoachingActive -> Icons.Rounded.GraphicEq
                    else -> Icons.Rounded.Pause
                },
                contentDescription = "TFT AI Voice Coach",
                tint = accentColor,
                modifier = Modifier.size(24.dp)
            )

            // Tiny status indicator dot
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            scoutingActive -> AmberScout
                            state.isCoachingActive -> EmeraldSuccess
                            else -> TextSecondary
                        }
                    )
            )
        }

        // Single-line translucent Liquid Glass subtitle pill synced with TTS speech
        AnimatedVisibility(
            visible = pillText.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Row(
                modifier = Modifier
                    .widthIn(max = 260.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(GlassSurface)
                    .border(
                        width = 1.dp,
                        brush = Brush.linearGradient(listOf(GlassBorderLight, GlassBorderSubtle)),
                        shape = RoundedCornerShape(18.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (state.contestedOpponentsCount > 0) {
                    Text(
                        text = "${state.contestedOpponentsCount} tranh",
                        color = CrimsonAlert,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text(
                    text = pillText,
                    color = if (scoutingActive) AmberScout else TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private const val HOLD_TO_SCOUT_DELAY_MS: Long = 350L
