package com.tftcoach.app.ui.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tftcoach.app.ui.theme.AmberScout
import com.tftcoach.app.ui.theme.ArcaneCyan
import com.tftcoach.app.ui.theme.CoachIcons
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
@Immutable
data class OverlayBubbleState(
    val isCoachingActive: Boolean = true,
    val isScoutingMode: Boolean = false,
    val isPrefetching: Boolean = false,
    val subtitleText: String = "",
    val contestedOpponentsCount: Int = 0
)

/**
 * Ultra-compact Liquid Glass Floating Coach Orb + auto-hiding subtitle pill + 1-tap quick menu.
 *
 * Designed to stay completely out of the way during TFT Mobile gameplay:
 * - **Idle:** Only the tiny 46dp translucent orb is shown (ZERO sticky idle banner!).
 * - **Speaking:** Compact subtitle pill fades in while voice plays, auto-fades out ~3.5s after
 *   speech ends, and can be dismissed immediately with 1 tap.
 * - **Tap Orb:** Toggles a compact 1-tap quick control bar (`AI`, `Soi`, `Tạm dừng/Bật`, `Ẩn`)
 *   that auto-collapses after 4 seconds of inactivity.
 * - **Long-Press & Hold (>= 400ms):** Instant hold-to-scout ("Đang soi bài") until released.
 * - **Drag:** Smoothly reposition orb via WindowManager delta callbacks.
 */
@Composable
fun FloatingCoachBubble(
    state: OverlayBubbleState,
    onTapToggleCoach: () -> Unit,
    onScoutingHoldChanged: (Boolean) -> Unit,
    onToggleScouting: () -> Unit,
    onAskAiNow: () -> Unit,
    onOpenTacticalHud: () -> Unit = {},
    onDismissSubtitle: () -> Unit,
    onHideOverlay: () -> Unit,
    onDragDelta: (dx: Float, dy: Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val latestOnHold by rememberUpdatedState(onScoutingHoldChanged)
    val latestOnDrag by rememberUpdatedState(onDragDelta)

    val touchSlop = LocalViewConfiguration.current.touchSlop
    val coroutineScope = rememberCoroutineScope()
    var isHoldingLocal by remember { mutableStateOf(false) }
    var isQuickMenuExpanded by remember { mutableStateOf(false) }

    val scoutingActive = state.isScoutingMode || isHoldingLocal

    // Auto-collapse quick action strip after 4 seconds so it never obstructs gameplay
    LaunchedEffect(isQuickMenuExpanded) {
        if (isQuickMenuExpanded) {
            delay(QUICK_MENU_AUTO_COLLAPSE_MS)
            isQuickMenuExpanded = false
        }
    }

    val accentColor = when {
        scoutingActive -> AmberScout
        !state.isCoachingActive -> TextSecondary
        state.isPrefetching -> HextechGold
        else -> ArcaneCyan
    }

    val glassRimBrush = remember(accentColor) {
        Brush.linearGradient(
            colors = listOf(
                accentColor.copy(alpha = 0.85f),
                GlassBorderLight,
                accentColor.copy(alpha = 0.35f)
            )
        )
    }

    // Only show pill during active speech or active scouting — NEVER leave idle/paused text stuck!
    val pillText = when {
        isQuickMenuExpanded -> ""
        scoutingActive -> "Đang soi bài..."
        state.subtitleText.isNotBlank() -> state.subtitleText
        else -> ""
    }

    Row(
        modifier = modifier.padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Ultra-compact 46dp Liquid Glass Orb
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(CircleShape)
                .background(brush = ORB_BG_BRUSH)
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
                                isQuickMenuExpanded = false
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
                                isQuickMenuExpanded = !isQuickMenuExpanded
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = when {
                    scoutingActive -> CoachIcons.Visibility
                    state.isCoachingActive -> CoachIcons.GraphicEq
                    else -> CoachIcons.Pause
                },
                contentDescription = "TFT AI Voice Coach",
                tint = accentColor,
                modifier = Modifier.size(21.dp)
            )

            // Tiny live indicator dot
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(7.dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            scoutingActive -> AmberScout
                            state.isPrefetching -> HextechGold
                            state.isCoachingActive -> EmeraldSuccess
                            else -> TextSecondary
                        }
                    )
            )
        }

        // 1-Tap Quick Control Bar (expands on orb tap, auto-collapses after 4s)
        AnimatedVisibility(
            visible = isQuickMenuExpanded,
            enter = fadeIn() + expandHorizontally(),
            exit = fadeOut() + shrinkHorizontally()
        ) {
            Row(
                modifier = Modifier
                    .clip(QUICK_BAR_SHAPE)
                    .background(QUICK_BAR_BG)
                    .border(
                        width = 1.dp,
                        brush = SUBTLE_GLASS_RIM_BRUSH,
                        shape = QUICK_BAR_SHAPE
                    )
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                QuickOrbChip(
                    icon = CoachIcons.Dashboard,
                    label = "HUD",
                    tint = ArcaneCyan,
                    onClick = {
                        isQuickMenuExpanded = false
                        onOpenTacticalHud()
                    }
                )
                QuickOrbChip(
                    icon = CoachIcons.AutoAwesome,
                    label = "AI",
                    tint = HextechGold,
                    onClick = {
                        isQuickMenuExpanded = false
                        onAskAiNow()
                    }
                )
                QuickOrbChip(
                    icon = CoachIcons.Visibility,
                    label = if (state.isScoutingMode) "Xong" else "Soi",
                    tint = if (state.isScoutingMode) AmberScout else ArcaneCyan,
                    onClick = {
                        isQuickMenuExpanded = false
                        onToggleScouting()
                    }
                )
                QuickOrbChip(
                    icon = if (state.isCoachingActive) CoachIcons.Pause else CoachIcons.PlayArrow,
                    label = if (state.isCoachingActive) "Tạm" else "Bật",
                    tint = if (state.isCoachingActive) TextPrimary else EmeraldSuccess,
                    onClick = {
                        isQuickMenuExpanded = false
                        onTapToggleCoach()
                    }
                )
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable {
                            isQuickMenuExpanded = false
                            onHideOverlay()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = CoachIcons.Close,
                        contentDescription = "Ẩn bong bóng",
                        tint = TextSecondary,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }

        // Ephemeral auto-hiding subtitle pill (tap to dismiss immediately!)
        AnimatedVisibility(
            visible = pillText.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Row(
                modifier = Modifier
                    .widthIn(max = 220.dp)
                    .clip(SUBTITLE_PILL_SHAPE)
                    .background(GlassSurface)
                    .border(
                        width = 1.dp,
                        brush = SUBTLE_GLASS_RIM_BRUSH,
                        shape = SUBTITLE_PILL_SHAPE
                    )
                    .clickable(enabled = !scoutingActive) { onDismissSubtitle() }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (state.contestedOpponentsCount > 0) {
                    Text(
                        text = "${state.contestedOpponentsCount} tranh",
                        color = CrimsonAlert,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                }
                Text(
                    text = pillText,
                    color = if (scoutingActive) AmberScout else TextPrimary,
                    fontSize = 11.5.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun QuickOrbChip(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(QUICK_CHIP_SHAPE)
            .background(QUICK_CHIP_BG)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = label,
            color = tint,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

private val ORB_BG_BRUSH = Brush.verticalGradient(
    colors = listOf(Color(0xCC152238), GlassSurface)
)
private val SUBTLE_GLASS_RIM_BRUSH = Brush.linearGradient(
    colors = listOf(GlassBorderLight, GlassBorderSubtle)
)
private val QUICK_BAR_BG = Color(0xE00D1524)
private val QUICK_CHIP_BG = Color(0x28FFFFFF)
private val QUICK_BAR_SHAPE = RoundedCornerShape(22.dp)
private val SUBTITLE_PILL_SHAPE = RoundedCornerShape(16.dp)
private val QUICK_CHIP_SHAPE = RoundedCornerShape(14.dp)
private const val HOLD_TO_SCOUT_DELAY_MS: Long = 400L
private const val QUICK_MENU_AUTO_COLLAPSE_MS: Long = 4_000L
