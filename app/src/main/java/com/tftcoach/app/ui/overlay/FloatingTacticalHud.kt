package com.tftcoach.app.ui.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tftcoach.app.data.local.entity.AiLessonEntity
import com.tftcoach.app.data.local.entity.MetaCompEntity
import com.tftcoach.app.data.security.MatchQueueMode
import com.tftcoach.app.data.security.OverlayHudSize
import com.tftcoach.app.data.security.PlaystyleGoal
import com.tftcoach.app.domain.engine.CompViabilityScore
import com.tftcoach.app.domain.engine.TacticalActionType
import com.tftcoach.app.domain.engine.TacticalPlanSnapshot
import com.tftcoach.app.domain.vision.ContestedPoolSummary
import com.tftcoach.app.domain.vision.GameFrameObservation
import com.tftcoach.app.ui.theme.AmberScout
import com.tftcoach.app.ui.theme.ArcaneCyan
import com.tftcoach.app.ui.theme.CoachIcons
import com.tftcoach.app.ui.theme.CrimsonAlert
import com.tftcoach.app.ui.theme.EmeraldSuccess
import com.tftcoach.app.ui.theme.GlassBorderLight
import com.tftcoach.app.ui.theme.GlassBorderSubtle
import com.tftcoach.app.ui.theme.HextechGold
import com.tftcoach.app.ui.theme.TextPrimary
import com.tftcoach.app.ui.theme.TextSecondary
import java.util.Locale
import kotlin.math.roundToInt

private enum class HudTab(val label: String) {
    STRATEGY("Chiến thuật"),
    COMPS("Đội hình"),
    SCOUT("Soi & Học")
}

/**
 * Complete Read-Only state rendered inside the expanded Liquid Glass Tactical HUD panel.
 */
@Immutable
data class TacticalHudState(
    val isCoachingActive: Boolean = true,
    val isScoutingMode: Boolean = false,
    val isPrefetching: Boolean = false,
    val queueMode: MatchQueueMode = MatchQueueMode.NORMAL,
    val playstyleGoal: PlaystyleGoal = PlaystyleGoal.SAFE_2_STAR,
    val hudSize: OverlayHudSize = OverlayHudSize.MEDIUM,
    val observation: GameFrameObservation? = null,
    val selectedTargetComp: MetaCompEntity? = null,
    val tacticalPlan: TacticalPlanSnapshot? = null,
    val contestedSummary: ContestedPoolSummary = ContestedPoolSummary(),
    val availableMetaComps: List<MetaCompEntity> = emptyList(),
    val activeLessons: List<AiLessonEntity> = emptyList(),
    val latestAdvice: String = ""
)

/**
 * Read-Only Multi-Tab Floating Tactical HUD Panel (`SYSTEM_ALERT_WINDOW`).
 *
 * Strictly advisory & anti-cheat safe (zero touch injection, zero AccessibilityService):
 * - Header bar supports smooth window dragging, S/M/L size switching, and 1-tap collapse back
 *   to the tiny 46dp orb.
 * - Tab 1 ("Chiến thuật"): Live quantitative 3-round simulation verdict, carry roll odds,
 *   Normal/Ranked & Playstyle switches, and 1-tap Ask AI / Scout triggers.
 * - Tab 2 ("Đội hình"): Live lobby-scored Meta Comps with 1-tap "Ưu tiên" target lock and
 *   automatic uncontested Pivot recommendation banner.
 * - Tab 3 ("Soi & Học"): Scouted opponent lobby radar, remaining pool counts, and active
 *   self-learned `ai_lessons` guarding the current round.
 */
@Composable
fun FloatingTacticalHudPanel(
    state: TacticalHudState,
    onCollapseToOrb: () -> Unit,
    onCycleHudSize: () -> Unit,
    onSelectQueueMode: (MatchQueueMode) -> Unit,
    onSelectPlaystyle: (PlaystyleGoal) -> Unit,
    onSelectTargetComp: (MetaCompEntity?) -> Unit,
    onAskAiNow: () -> Unit,
    onToggleScouting: () -> Unit,
    onToggleCoaching: () -> Unit,
    onDragDelta: (dx: Float, dy: Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val latestOnDrag by rememberUpdatedState(onDragDelta)
    var selectedTab by remember { mutableStateOf(HudTab.STRATEGY) }

    Column(
        modifier = modifier
            .width(state.hudSize.panelWidthDp.dp)
            .heightIn(max = state.hudSize.panelMaxHeightDp.dp)
            .clip(HUD_PANEL_SHAPE)
            .background(HUD_PANEL_BG)
            .border(width = 1.2.dp, brush = HUD_PANEL_RIM_BRUSH, shape = HUD_PANEL_SHAPE)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        // Draggable Top Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        latestOnDrag(dragAmount.x, dragAmount.y)
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                state.isScoutingMode -> AmberScout
                                state.isCoachingActive -> EmeraldSuccess
                                else -> TextSecondary
                            }
                        )
                )
                Text(
                    text = "TFT COACH",
                    color = HextechGold,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1
                )
                val obs = state.observation
                val stageText = obs?.stage ?: "--"
                val goldText = obs?.gold?.let { "${it}g" } ?: "--"
                val hpText = obs?.hp?.let { "${it}♥" } ?: "--"
                HudTinyPill(text = "$stageText • $goldText • $hpText", tint = ArcaneCyan)
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                HudTinyButton(
                    label = state.hudSize.shortLabel,
                    tint = TextPrimary,
                    onClick = onCycleHudSize
                )
                HudTinyButton(
                    label = "Thu gọn",
                    tint = HextechGold,
                    onClick = onCollapseToOrb
                )
            }
        }

        // 3 Compact Navigation Tabs
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            HudTab.entries.forEach { tab ->
                val active = selectedTab == tab
                val tabLabel = when (tab) {
                    HudTab.COMPS -> "${tab.label} (${state.availableMetaComps.size})"
                    HudTab.SCOUT -> "${tab.label} (${state.contestedSummary.scoutedBoards.size})"
                    HudTab.STRATEGY -> tab.label
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(HUD_TAB_SHAPE)
                        .background(if (active) HUD_TAB_ACTIVE_BG else HUD_TAB_INACTIVE_BG)
                        .border(
                            width = 1.dp,
                            color = if (active) ArcaneCyan else GlassBorderSubtle,
                            shape = HUD_TAB_SHAPE
                        )
                        .clickable { selectedTab = tab }
                        .padding(vertical = 5.dp, horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = tabLabel,
                        color = if (active) ArcaneCyan else TextSecondary,
                        fontSize = 10.5.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        HorizontalDivider(color = HUD_DIVIDER_COLOR, thickness = 1.dp)

        // Tab Body
        Box(modifier = Modifier.weight(1f, fill = false)) {
            when (selectedTab) {
                HudTab.STRATEGY -> HudStrategyTab(
                    state = state,
                    onSelectQueueMode = onSelectQueueMode,
                    onSelectPlaystyle = onSelectPlaystyle,
                    onAskAiNow = onAskAiNow,
                    onToggleScouting = onToggleScouting,
                    onToggleCoaching = onToggleCoaching
                )
                HudTab.COMPS -> HudCompsTab(
                    state = state,
                    onSelectTargetComp = onSelectTargetComp
                )
                HudTab.SCOUT -> HudScoutAndLessonsTab(
                    state = state,
                    onToggleScouting = onToggleScouting
                )
            }
        }
    }
}

@Composable
private fun HudStrategyTab(
    state: TacticalHudState,
    onSelectQueueMode: (MatchQueueMode) -> Unit,
    onSelectPlaystyle: (PlaystyleGoal) -> Unit,
    onAskAiNow: () -> Unit,
    onToggleScouting: () -> Unit,
    onToggleCoaching: () -> Unit
) {
    val plan = state.tacticalPlan

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Primary Quantitative Action Card
        item(key = "hud_primary_action") {
            val actionColor = when (plan?.recommendedAction) {
                TacticalActionType.PIVOT_COMP, TacticalActionType.ROLL_STABILIZE -> CrimsonAlert
                TacticalActionType.SLAM_ITEMS -> AmberScout
                TacticalActionType.PUSH_LEVEL_XP -> ArcaneCyan
                TacticalActionType.SLOW_ROLL_50 -> HextechGold
                TacticalActionType.ECON_INTEREST, null -> EmeraldSuccess
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(HUD_CARD_SHAPE)
                    .background(HUD_CARD_BG)
                    .border(1.dp, actionColor.copy(alpha = 0.55f), HUD_CARD_SHAPE)
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HudTinyPill(
                        text = plan?.recommendedAction?.badgeLabelVi ?: "ĐANG CHỜ TRẬN",
                        tint = actionColor
                    )
                    if (plan != null) {
                        Text(
                            text = "Top 4 ~${plan.estimatedTop4ChancePercent}% • ${plan.confidencePercent}%",
                            color = HextechGold,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Text(
                    text = plan?.headlineVi ?: "Mở trận TFT để AI tự động tính toán 3 vòng & soi bài.",
                    color = TextPrimary,
                    fontSize = 11.5.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (plan != null) {
                    Text(
                        text = plan.rationaleVi,
                        color = TextSecondary,
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // 3-Round Simulation + Carry Pool Odds Strip
        if (plan != null) {
            item(key = "hud_sim_strip") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(HUD_CARD_SHAPE)
                        .background(HUD_CARD_BG)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        SimMiniMetric("Giữ lãi 3v", "${plan.simulation.projectedGoldHold3Rounds}g", EmeraldSuccess)
                        SimMiniMetric("Đẩy XP 3v", "${plan.simulation.projectedGoldPushXp3Rounds}g", ArcaneCyan)
                        SimMiniMetric("Sàn roll", "${plan.simulation.recommendedRollFloorGold}g", HextechGold)
                        SimMiniMetric("Mốc", plan.simulation.nextSpikeStage.substringBefore(" "), AmberScout)
                    }
                    plan.primaryCarryOdds?.let { odds ->
                        val goldCostNote = if (odds.expectedGoldPerCopy >= 999) "chưa mở cấp" else "~${odds.expectedGoldPerCopy}g/con"
                        Text(
                            text = "Carry ${odds.championName}: bể ${odds.remainingPool}/${odds.totalPoolSize} • ${odds.hitInBudgetChancePercent.roundToInt()}% ra (${plan.simulation.rollBudgetGold}g) • $goldCostNote",
                            color = if (odds.remainingPool <= 3) CrimsonAlert else TextSecondary,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Quick Queue Mode & Playstyle Switches (Normal/Ranked + Safe 2* / Reroll 3* / Flex)
        item(key = "hud_mode_switches") {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    MatchQueueMode.entries.forEach { mode ->
                        val selected = state.queueMode == mode
                        HudToggleChip(
                            label = mode.shortLabel,
                            selected = selected,
                            accent = if (mode == MatchQueueMode.RANKED) HextechGold else EmeraldSuccess,
                            onClick = { onSelectQueueMode(mode) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    PlaystyleGoal.entries.forEach { goal ->
                        val selected = state.playstyleGoal == goal
                        HudToggleChip(
                            label = goal.shortLabel,
                            selected = selected,
                            accent = ArcaneCyan,
                            onClick = { onSelectPlaystyle(goal) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // Quick Coach Controls + Latest Spoken Call
        item(key = "hud_quick_controls") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                HudActionPill(
                    label = if (state.isPrefetching) "Đón đầu..." else "Hỏi AI",
                    tint = HextechGold,
                    onClick = onAskAiNow,
                    modifier = Modifier.weight(1f)
                )
                HudActionPill(
                    label = if (state.isScoutingMode) "Xong soi" else "Soi bài",
                    tint = if (state.isScoutingMode) AmberScout else ArcaneCyan,
                    onClick = onToggleScouting,
                    modifier = Modifier.weight(1f)
                )
                HudActionPill(
                    label = if (state.isCoachingActive) "Tạm dừng" else "Tiếp tục",
                    tint = if (state.isCoachingActive) TextSecondary else EmeraldSuccess,
                    onClick = onToggleCoaching,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (state.latestAdvice.isNotBlank()) {
            item(key = "hud_latest_advice") {
                Text(
                    text = "🎙 ${state.latestAdvice}",
                    color = TextPrimary,
                    fontSize = 10.5.sp,
                    lineHeight = 13.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(HUD_SMALL_CARD_SHAPE)
                        .background(HUD_ADVICE_BG)
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                )
            }
        }
    }
}

@Composable
private fun HudCompsTab(
    state: TacticalHudState,
    onSelectTargetComp: (MetaCompEntity?) -> Unit
) {
    val ranked: List<CompViabilityScore> = state.tacticalPlan?.rankedComps.orEmpty()
    val pivot = state.tacticalPlan?.suggestedPivot
    val selectedCompId = state.selectedTargetComp?.compId
    val displayList = remember(ranked, state.availableMetaComps, selectedCompId) {
        if (ranked.isNotEmpty()) {
            ranked.take(8)
        } else {
            state.availableMetaComps.take(8).map { comp ->
                CompViabilityScore(
                    comp = comp,
                    totalScore = 70,
                    contestedOpponents = 0,
                    contestedCopies = 0,
                    shopMatches = 0,
                    itemSynergyMatches = 0,
                    isCurrentTarget = selectedCompId == comp.compId,
                    statusTagVi = "Meta ${comp.tier.name}"
                )
            }
        }
    }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (pivot != null) {
            item(key = "hud_pivot_banner") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(HUD_CARD_SHAPE)
                        .background(HUD_PIVOT_BG)
                        .border(1.dp, HUD_PIVOT_BORDER, HUD_CARD_SHAPE)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Gợi ý xoay bài trống (Điểm ${pivot.totalScore})",
                            color = EmeraldSuccess,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${pivot.comp.compName} (Lv${pivot.comp.rollLevel})",
                            color = TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    HudTinyButton(
                        label = "Xoay ngay",
                        tint = EmeraldSuccess,
                        onClick = { onSelectTargetComp(pivot.comp) }
                    )
                }
            }
        }

        if (displayList.isEmpty()) {
            item(key = "hud_comps_empty") {
                Text(
                    text = "Chưa có đội hình Meta. Mở màn hình chính bấm Đồng bộ để tải bảng xếp hạng Meta.",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(6.dp)
                )
            }
        } else {
            items(displayList, key = { it.comp.compId }) { item ->
                val isSelected = selectedCompId == item.comp.compId
                val borderColor = when {
                    isSelected -> HextechGold
                    item.contestedOpponents >= 2 -> HUD_CONTESTED_BORDER
                    else -> GlassBorderSubtle
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(HUD_CARD_SHAPE)
                        .background(HUD_CARD_BG)
                        .border(1.dp, borderColor, HUD_CARD_SHAPE)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "[${item.comp.tier.name}] ${item.comp.compName}",
                            color = if (isSelected) HextechGold else TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val avgStr = remember(item.comp.avgPlacement) {
                            String.format(Locale.US, "%.2f", item.comp.avgPlacement)
                        }
                        Text(
                            text = "Điểm ${item.totalScore} • Lv${item.comp.rollLevel} • Avg $avgStr • ${item.statusTagVi}",
                            color = if (item.contestedOpponents >= 2) CrimsonAlert else TextSecondary,
                            fontSize = 9.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    HudTinyButton(
                        label = if (isSelected) "Đang khóa" else "Ưu tiên",
                        tint = if (isSelected) HextechGold else ArcaneCyan,
                        onClick = { onSelectTargetComp(if (isSelected) null else item.comp) }
                    )
                }
            }
        }
    }
}

@Composable
private fun HudScoutAndLessonsTab(
    state: TacticalHudState,
    onToggleScouting: () -> Unit
) {
    val summary = state.contestedSummary
    val scoutedList = remember(summary.scoutedBoards) {
        summary.scoutedBoards.values.take(5).toList()
    }
    val topLessons = remember(state.activeLessons) {
        state.activeLessons.take(4)
    }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        item(key = "hud_scout_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(HUD_CARD_SHAPE)
                    .background(HUD_CARD_BG)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Radar Soi bài: ${summary.scoutedBoards.size}/7 nhà",
                        color = ArcaneCyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${summary.totalContestedOpponents} nhà tranh • ${summary.totalContestedCopies} bản sao trùng",
                        color = if (summary.totalContestedOpponents >= 2) CrimsonAlert else TextSecondary,
                        fontSize = 10.sp
                    )
                }
                HudTinyButton(
                    label = if (state.isScoutingMode) "Xong soi" else "Bật soi",
                    tint = if (state.isScoutingMode) AmberScout else ArcaneCyan,
                    onClick = onToggleScouting
                )
            }
        }

        if (scoutedList.isEmpty()) {
            item(key = "hud_scout_empty") {
                Text(
                    text = "Chưa soi nhà nào. Bấm 'Bật soi' (hoặc giữ bong bóng) rồi lướt nhanh qua bàn đối thủ khi giao tranh.",
                    color = TextSecondary,
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        } else {
            items(scoutedList, key = { it.normalizedOpponentKey }) { opp ->
                val traits = opp.detectedTraits.take(3).joinToString(", ").ifBlank { "Đang đọc tộc/hệ" }
                val units = opp.detectedChampions.take(4).joinToString(", ") { "${it.name} ${it.safeStarLevel}★" }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(HUD_SMALL_CARD_SHAPE)
                        .background(HUD_CARD_BG)
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "${opp.opponentName} • $traits",
                        color = TextPrimary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (units.isNotBlank()) {
                        Text(
                            text = units,
                            color = TextSecondary,
                            fontSize = 9.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Active Learned Lessons guarding this match
        item(key = "hud_lessons_header") {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "Bài học AI đang áp dụng (${state.activeLessons.size})",
                color = HextechGold,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold
            )
        }

        if (topLessons.isEmpty()) {
            item(key = "hud_lessons_empty") {
                Text(
                    text = "Chơi vài trận Đấu Thường rồi nhập Top sau trận để AI tự rút kinh nghiệm và tăng tỉ lệ thắng khi vào Rank.",
                    color = TextSecondary,
                    fontSize = 10.sp,
                    lineHeight = 13.sp
                )
            }
        } else {
            items(topLessons, key = { it.lessonId }) { lesson ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(HUD_SMALL_CARD_SHAPE)
                        .background(HUD_LESSON_BG)
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = lesson.triggerContext,
                            color = ArcaneCyan,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "w=${String.format(Locale.US, "%.1f", lesson.weight)}",
                            color = HextechGold,
                            fontSize = 9.5.sp
                        )
                    }
                    Text(
                        text = lesson.lessonRule,
                        color = TextPrimary,
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun SimMiniMetric(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = label, color = TextSecondary, fontSize = 9.sp, maxLines = 1)
        Text(text = value, color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun HudTinyPill(text: String, tint: Color) {
    Box(
        modifier = Modifier
            .clip(HUD_PILL_SHAPE)
            .background(tint.copy(alpha = 0.16f))
            .border(0.8.dp, tint.copy(alpha = 0.5f), HUD_PILL_SHAPE)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            color = tint,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
private fun HudTinyButton(
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(HUD_BUTTON_SHAPE)
            .background(tint.copy(alpha = 0.18f))
            .border(0.8.dp, tint.copy(alpha = 0.55f), HUD_BUTTON_SHAPE)
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = tint,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
private fun HudToggleChip(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(HUD_SMALL_CARD_SHAPE)
            .background(if (selected) accent.copy(alpha = 0.22f) else HUD_CHIP_INACTIVE_BG)
            .border(
                width = 1.dp,
                color = if (selected) accent else GlassBorderSubtle,
                shape = HUD_SMALL_CARD_SHAPE
            )
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) accent else TextSecondary,
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HudActionPill(
    label: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(HUD_SMALL_CARD_SHAPE)
            .background(tint.copy(alpha = 0.16f))
            .border(1.dp, tint.copy(alpha = 0.45f), HUD_SMALL_CARD_SHAPE)
            .clickable(onClick = onClick)
            .padding(vertical = 5.dp, horizontal = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = CoachIcons.AutoAwesome,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(11.dp)
        )
        Spacer(modifier = Modifier.width(3.dp))
        Text(
            text = label,
            color = tint,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private val HUD_PANEL_BG = Color(0xEB0B1322)
private val HUD_CARD_BG = Color(0xCC132036)
private val HUD_TAB_ACTIVE_BG = ArcaneCyan.copy(alpha = 0.22f)
private val HUD_TAB_INACTIVE_BG = Color(0x22FFFFFF)
private val HUD_CHIP_INACTIVE_BG = Color(0x1EFFFFFF)
private val HUD_DIVIDER_COLOR = Color(0x22FFFFFF)
private val HUD_ADVICE_BG = Color(0x331E3A5F)
private val HUD_LESSON_BG = Color(0x2838BDF8)
private val HUD_PIVOT_BG = EmeraldSuccess.copy(alpha = 0.16f)
private val HUD_PIVOT_BORDER = EmeraldSuccess.copy(alpha = 0.65f)
private val HUD_CONTESTED_BORDER = CrimsonAlert.copy(alpha = 0.55f)
private val HUD_PANEL_RIM_BRUSH = Brush.linearGradient(
    colors = listOf(HextechGold.copy(alpha = 0.7f), GlassBorderLight, ArcaneCyan.copy(alpha = 0.55f))
)
private val HUD_PANEL_SHAPE = RoundedCornerShape(16.dp)
private val HUD_TAB_SHAPE = RoundedCornerShape(9.dp)
private val HUD_CARD_SHAPE = RoundedCornerShape(10.dp)
private val HUD_SMALL_CARD_SHAPE = RoundedCornerShape(8.dp)
private val HUD_PILL_SHAPE = RoundedCornerShape(6.dp)
private val HUD_BUTTON_SHAPE = RoundedCornerShape(7.dp)
