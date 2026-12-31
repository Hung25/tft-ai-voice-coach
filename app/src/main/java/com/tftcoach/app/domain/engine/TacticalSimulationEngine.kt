package com.tftcoach.app.domain.engine

import androidx.compose.runtime.Immutable
import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.data.local.entity.ItemEntity
import com.tftcoach.app.data.local.entity.MetaCompEntity
import com.tftcoach.app.data.local.model.CompTier
import com.tftcoach.app.data.local.model.RankTier
import com.tftcoach.app.data.security.MatchQueueMode
import com.tftcoach.app.data.security.PlaystyleGoal
import com.tftcoach.app.domain.vision.ContestedPoolSummary
import com.tftcoach.app.domain.vision.GameFrameObservation
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Primary macro directive computed deterministically by [TacticalSimulationEngine] in < 5ms.
 */
enum class TacticalActionType(val badgeLabelVi: String) {
    ECON_INTEREST("GIỮ LÃI 50G"),
    PUSH_LEVEL_XP("ĐẨY CẤP XP"),
    SLOW_ROLL_50("SLOW-ROLL >50G"),
    ROLL_STABILIZE("XẢ ROLL GIỮ MÁU"),
    PIVOT_COMP("XOAY BÀI NGAY"),
    SLAM_ITEMS("GHÉP ĐỒ NGAY")
}

/**
 * Exact roll probability & remaining bag pool analysis for a key carry champion.
 */
@Immutable
data class CarryRollOdds(
    val championId: String,
    val championName: String,
    val cost: Int,
    val totalPoolSize: Int,
    val opponentCopies: Int,
    val remainingPool: Int,
    val slotHitChancePercent: Double,
    val refreshHitChancePercent: Double,
    val hitInBudgetChancePercent: Double,
    val expectedGoldPerCopy: Int,
    val canSafelyChase3Star: Boolean
)

/**
 * Comparison of the 3 core TFT macro lines simulated 3 rounds ahead.
 */
@Immutable
data class ThreeRoundSimulation(
    val projectedGoldHold3Rounds: Int,
    val projectedGoldPushXp3Rounds: Int,
    val rollBudgetGold: Int,
    val recommendedRollFloorGold: Int,
    val econScore: Int,
    val pushXpScore: Int,
    val rollScore: Int,
    val hpBleedRisk: String,
    val nextSpikeStage: String
)

/**
 * Dynamic lobby-adjusted viability ranking for a single [MetaCompEntity].
 */
@Immutable
data class CompViabilityScore(
    val comp: MetaCompEntity,
    val totalScore: Int,
    val contestedOpponents: Int,
    val contestedCopies: Int,
    val shopMatches: Int,
    val itemSynergyMatches: Int,
    val isCurrentTarget: Boolean,
    val statusTagVi: String
)

/**
 * Complete sub-5ms quantitative tactical snapshot driving both the Read-Only Floating Tactical HUD
 * and [DeepBrainEngine]'s prompt payload.
 */
@Immutable
data class TacticalPlanSnapshot(
    val stage: String,
    val recommendedAction: TacticalActionType,
    val confidencePercent: Int,
    val headlineVi: String,
    val rationaleVi: String,
    val estimatedTop4ChancePercent: Int,
    val simulation: ThreeRoundSimulation,
    val primaryCarryOdds: CarryRollOdds?,
    val rankedComps: List<CompViabilityScore>,
    val suggestedPivot: CompViabilityScore?,
    val evaluationTimeMs: Long
)

/**
 * Pure-Kotlin high-precision TFT quantitative tactical engine (< 5ms, zero network I/O).
 *
 * Combines:
 * 1. Official TFT shop odds by level (Lv 1..10 x Cost 1..5) + shared bag pool depletion math.
 * 2. 3-round forward econ / XP / roll-down simulation adjusted for HP bleed rate, Rank tier,
 *    Queue mode (Normal practice vs Ranked), and Playstyle goal (Safe 2* Fast 8-9 vs Reroll 3*).
 * 3. Live lobby-wide MetaComp viability scoring & automatic uncontested pivot detection from
 *    Semi-Auto Scouting data.
 */
class TacticalSimulationEngine {

    fun analyze(
        observation: GameFrameObservation,
        contestedSummary: ContestedPoolSummary,
        targetComp: MetaCompEntity?,
        allMetaComps: List<MetaCompEntity>,
        championsCatalog: List<ChampionEntity>,
        itemsCatalog: List<ItemEntity>,
        rankTier: RankTier,
        isHighElo: Boolean,
        queueMode: MatchQueueMode,
        playstyleGoal: PlaystyleGoal,
        recentHpDelta: Int = 0
    ): TacticalPlanSnapshot {
        val startNs = System.nanoTime()

        val stage = observation.stage?.takeIf { it.isNotBlank() } ?: "2-1"
        val (majorStage, minorStage) = parseStage(stage)
        val gold = (observation.gold ?: estimateBaselineGold(majorStage)).coerceAtLeast(0)
        val level = (observation.level ?: estimateBaselineLevel(majorStage, minorStage)).coerceIn(1, 10)
        val hp = (observation.hp ?: 100).coerceIn(0, 150)
        val unslammed = observation.unslammedComponentCount.coerceAtLeast(0)

        val champById = championsCatalog.associateBy { it.id }
        val costCountsInCatalog = championsCatalog
            .groupingBy { it.cost.coerceIn(1, 5) }
            .eachCount()

        val heldItemIds = observation.itemBenchSlots
            .mapNotNull { it.matchedItemId }
            .toSet()

        // 1. Score every Meta Comp against live lobby scouting + shop + items + playstyle
        val rankedComps = scoreAllMetaComps(
            allMetaComps = allMetaComps,
            targetCompId = targetComp?.compId,
            observation = observation,
            contestedSummary = contestedSummary,
            itemsCatalog = itemsCatalog,
            heldItemIds = heldItemIds,
            playstyleGoal = playstyleGoal,
            majorStage = majorStage
        )

        val activeTargetScore = rankedComps.firstOrNull { it.isCurrentTarget }
        val effectiveComp = targetComp ?: rankedComps.firstOrNull()?.comp
        val effectiveRollLevel = effectiveComp?.rollLevel?.coerceIn(5, 9)
            ?: defaultTargetRollLevel(playstyleGoal)

        // 2. Determine optimal roll floor & simulate 3 rounds forward
        val recommendedFloorGold = computeRollFloorGold(
            hp = hp,
            majorStage = majorStage,
            minorStage = minorStage,
            level = level,
            targetRollLevel = effectiveRollLevel,
            playstyleGoal = playstyleGoal,
            isHighElo = isHighElo,
            queueMode = queueMode
        )
        val rollBudgetGold = (gold - recommendedFloorGold).coerceAtLeast(0)

        // 3. Exact Carry Pool & Roll Odds math for the primary carry of the active/top comp
        val primaryCarryOdds = computePrimaryCarryOdds(
            comp = effectiveComp,
            level = level,
            rollBudgetGold = rollBudgetGold,
            contestedSummary = contestedSummary,
            champById = champById,
            costCountsInCatalog = costCountsInCatalog
        )

        // 4. Detect best uncontested pivot if target comp is heavily contested or pool-starved
        val suggestedPivot = detectBestPivot(
            targetComp = targetComp,
            activeTargetScore = activeTargetScore,
            primaryCarryOdds = primaryCarryOdds,
            rankedComps = rankedComps
        )

        // 5. Simulate 3-round forward Econ vs Push XP vs Roll Stabilize
        val simulation = simulateThreeRounds(
            majorStage = majorStage,
            minorStage = minorStage,
            gold = gold,
            level = level,
            hp = hp,
            recentHpDelta = recentHpDelta,
            targetRollLevel = effectiveRollLevel,
            recommendedFloorGold = recommendedFloorGold,
            rollBudgetGold = rollBudgetGold,
            primaryCarryOdds = primaryCarryOdds,
            playstyleGoal = playstyleGoal,
            rankTier = rankTier,
            isHighElo = isHighElo,
            queueMode = queueMode
        )

        // 6. Pick winning directive with clear Vietnamese call & rationale
        val (action, confidence, headline, rationale) = chooseBestDirective(
            stage = stage,
            majorStage = majorStage,
            gold = gold,
            level = level,
            hp = hp,
            unslammed = unslammed,
            effectiveRollLevel = effectiveRollLevel,
            contestedOpponents = activeTargetScore?.contestedOpponents
                ?: contestedSummary.totalContestedOpponents,
            primaryCarryOdds = primaryCarryOdds,
            suggestedPivot = suggestedPivot,
            simulation = simulation,
            isHighElo = isHighElo,
            queueMode = queueMode,
            playstyleGoal = playstyleGoal
        )

        // 7. Estimate live Top 4 trajectory
        val top4Chance = estimateTop4Probability(
            majorStage = majorStage,
            gold = gold,
            level = level,
            hp = hp,
            unslammed = unslammed,
            contestedOpponents = activeTargetScore?.contestedOpponents
                ?: contestedSummary.totalContestedOpponents,
            primaryCarryOdds = primaryCarryOdds
        )

        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
        return TacticalPlanSnapshot(
            stage = stage,
            recommendedAction = action,
            confidencePercent = confidence,
            headlineVi = headline,
            rationaleVi = rationale,
            estimatedTop4ChancePercent = top4Chance,
            simulation = simulation,
            primaryCarryOdds = primaryCarryOdds,
            rankedComps = rankedComps,
            suggestedPivot = suggestedPivot,
            evaluationTimeMs = elapsedMs
        )
    }

    internal fun computePrimaryCarryOdds(
        comp: MetaCompEntity?,
        level: Int,
        rollBudgetGold: Int,
        contestedSummary: ContestedPoolSummary,
        champById: Map<String, ChampionEntity>,
        costCountsInCatalog: Map<Int, Int>
    ): CarryRollOdds? {
        if (comp == null || comp.coreChampions.isEmpty()) return null

        // Primary carry: prefer first BIS carry key, otherwise highest-cost core champion
        val bisCarryId = comp.bisItems.keys.firstOrNull { it.isNotBlank() }
        val resolvedCarryId = bisCarryId
            ?: comp.coreChampions.maxByOrNull { id -> champById[id]?.cost ?: 0 }
            ?: comp.coreChampions.first()

        val entity = champById[resolvedCarryId]
        val cost = (entity?.cost ?: inferCostFromRollLevel(comp.rollLevel)).coerceIn(1, 5)
        val totalPool = (entity?.poolSize ?: defaultPoolSizeForCost(cost)).coerceAtLeast(1)
        val opponentCopies = contestedSummary.copiesByChampionId[resolvedCarryId] ?: 0
        val remainingPool = contestedSummary.remainingPoolByChampionId[resolvedCarryId]
            ?: (totalPool - opponentCopies).coerceAtLeast(0)

        val tierOdd = shopOddForCost(level, cost)
        val distinctUnitsInCost = (costCountsInCatalog[cost] ?: defaultDistinctUnitsForCost(cost))
            .coerceAtLeast(1)
        val baselineTierPool = distinctUnitsInCost * defaultPoolSizeForCost(cost)
        val takenInSameCost = contestedSummary.copiesByChampionId.entries.sumOf { (id, copies) ->
            val cCost = champById[id]?.cost ?: 0
            if (cCost == cost) copies else 0
        }
        val remainingTierPool = (baselineTierPool - takenInSameCost).coerceAtLeast(remainingPool.coerceAtLeast(1))

        val slotProb = if (tierOdd <= 0.0 || remainingPool <= 0) {
            0.0
        } else {
            (tierOdd * (remainingPool.toDouble() / remainingTierPool.toDouble())).coerceIn(0.0, 0.99)
        }
        val refreshProb = if (slotProb <= 0.0) 0.0 else (1.0 - (1.0 - slotProb).pow(5.0)).coerceIn(0.0, 0.999)
        val refreshesInBudget = (rollBudgetGold / 2).coerceAtLeast(0)
        val hitInBudgetProb = if (refreshProb <= 0.0 || refreshesInBudget <= 0) {
            0.0
        } else {
            (1.0 - (1.0 - refreshProb).pow(refreshesInBudget.toDouble())).coerceIn(0.0, 0.999)
        }
        val expectedGold = if (refreshProb <= 0.0001) {
            999
        } else {
            (2.0 / refreshProb).roundToInt().coerceIn(2, 999)
        }

        // Need >= 9 total copies for 3-star; if pool left < 7 or opponents hold >= 4 copies, chasing 3* is negative EV
        val canChase3Star = cost <= 3 && remainingPool >= 7 && opponentCopies <= 3

        return CarryRollOdds(
            championId = resolvedCarryId,
            championName = entity?.name ?: resolvedCarryId.removePrefix("TFT_").replace('_', ' '),
            cost = cost,
            totalPoolSize = totalPool,
            opponentCopies = opponentCopies,
            remainingPool = remainingPool,
            slotHitChancePercent = (slotProb * 100.0 * 10.0).roundToInt() / 10.0,
            refreshHitChancePercent = (refreshProb * 100.0 * 10.0).roundToInt() / 10.0,
            hitInBudgetChancePercent = (hitInBudgetProb * 100.0 * 10.0).roundToInt() / 10.0,
            expectedGoldPerCopy = expectedGold,
            canSafelyChase3Star = canChase3Star
        )
    }

    internal fun scoreAllMetaComps(
        allMetaComps: List<MetaCompEntity>,
        targetCompId: String?,
        observation: GameFrameObservation,
        contestedSummary: ContestedPoolSummary,
        itemsCatalog: List<ItemEntity>,
        heldItemIds: Set<String>,
        playstyleGoal: PlaystyleGoal,
        majorStage: Int
    ): List<CompViabilityScore> {
        if (allMetaComps.isEmpty()) return emptyList()

        val shopIdSet = observation.recognizedShopChampionIds().toSet()
        val itemByNameLower = itemsCatalog.associateBy { it.name.trim().lowercase() }
        val scoutedBoards = contestedSummary.scoutedBoards.values

        return allMetaComps.map { comp ->
            val coreSet = comp.coreChampions.toSet()

            // Base Meta Strength (0..48)
            val tierBase = when (comp.tier) {
                CompTier.S -> 36
                CompTier.A -> 29
                CompTier.B -> 22
            }
            val placementBonus = ((5.0 - comp.avgPlacement) * 8.0).roundToInt().coerceIn(0, 14)

            // Contested analysis across all scouted opponents for THIS specific comp
            val compContestedCopies = comp.coreChampions.sumOf { champId ->
                contestedSummary.copiesByChampionId[champId] ?: 0
            }
            val compContestedOpponents = scoutedBoards.count { opp ->
                val sharesCoreUnit = opp.contestedCopiesByChampion.any { (id, copies) ->
                    copies > 0 && id in coreSet
                }
                val sharesTraitName = opp.detectedTraits.any { trait ->
                    trait.length >= 4 && comp.compName.contains(trait, ignoreCase = true)
                }
                sharesCoreUnit || sharesTraitName
            }

            val contestDelta = when {
                compContestedOpponents == 0 && scoutedBoards.isNotEmpty() -> 18
                compContestedOpponents == 0 -> 8
                compContestedOpponents == 1 -> if (compContestedCopies >= 4) -12 else -6
                compContestedOpponents == 2 -> -24
                else -> -36
            } - (if (compContestedCopies >= 6) 8 else 0)

            // Shop & item synergy
            val shopMatches = comp.coreChampions.count { it in shopIdSet }
            val shopBonus = (shopMatches * 9).coerceAtMost(22)

            val bisItemNames = comp.bisItems.values.flatten().map { it.trim().lowercase() }.distinct()
            val itemMatches = if (heldItemIds.isEmpty()) {
                0
            } else {
                bisItemNames.count { bisName ->
                    val entity = itemByNameLower[bisName]
                    entity != null && entity.recipe.any { it in heldItemIds }
                }
            }
            val itemBonus = (itemMatches * 5).coerceAtMost(15)

            // Playstyle fit
            val playstyleDelta = when (playstyleGoal) {
                PlaystyleGoal.SAFE_2_STAR -> when {
                    comp.rollLevel >= 8 -> 10
                    comp.rollLevel == 7 -> 2
                    else -> -6
                }
                PlaystyleGoal.REROLL_3_STAR -> when {
                    comp.rollLevel <= 7 && compContestedOpponents == 0 -> 12
                    comp.rollLevel <= 7 && compContestedOpponents >= 1 -> -10
                    else -> -2
                }
                PlaystyleGoal.ADAPTIVE_FLEX -> if (majorStage <= 3 && shopMatches > 0) 6 else 4
            }

            val rawScore = tierBase + placementBonus + contestDelta + shopBonus + itemBonus + playstyleDelta
            val boundedScore = rawScore.coerceIn(5, 99)

            val statusTag = when {
                compContestedOpponents >= 2 -> "Tranh nặng ($compContestedOpponents nhà)"
                compContestedOpponents == 1 -> "1 nhà tranh"
                shopMatches >= 2 -> "Ra bài đẹp"
                scoutedBoards.isNotEmpty() -> "Trống bài (Open)"
                else -> "Meta ${comp.tier.name}"
            }

            CompViabilityScore(
                comp = comp,
                totalScore = boundedScore,
                contestedOpponents = compContestedOpponents,
                contestedCopies = compContestedCopies,
                shopMatches = shopMatches,
                itemSynergyMatches = itemMatches,
                isCurrentTarget = comp.compId == targetCompId,
                statusTagVi = statusTag
            )
        }.sortedWith(
            compareByDescending<CompViabilityScore> { it.totalScore }
                .thenBy { it.contestedOpponents }
                .thenBy { it.comp.avgPlacement }
        )
    }

    private fun detectBestPivot(
        targetComp: MetaCompEntity?,
        activeTargetScore: CompViabilityScore?,
        primaryCarryOdds: CarryRollOdds?,
        rankedComps: List<CompViabilityScore>
    ): CompViabilityScore? {
        if (targetComp == null || rankedComps.size < 2) return null
        val bestAlt = rankedComps.firstOrNull { !it.isCurrentTarget && it.contestedOpponents <= 1 }
            ?: return null

        val currentScore = activeTargetScore?.totalScore ?: 50
        val heavilyContested = (activeTargetScore?.contestedOpponents ?: 0) >= 2
        val carryStarved = primaryCarryOdds != null &&
            ((primaryCarryOdds.cost >= 4 && primaryCarryOdds.remainingPool <= 4) ||
                (primaryCarryOdds.cost <= 3 && primaryCarryOdds.remainingPool <= 8))

        val clearlyStrongerAlt = bestAlt.totalScore >= currentScore + 12
        return if (heavilyContested || carryStarved || clearlyStrongerAlt) {
            bestAlt
        } else {
            null
        }
    }

    private fun simulateThreeRounds(
        majorStage: Int,
        minorStage: Int,
        gold: Int,
        level: Int,
        hp: Int,
        recentHpDelta: Int,
        targetRollLevel: Int,
        recommendedFloorGold: Int,
        rollBudgetGold: Int,
        primaryCarryOdds: CarryRollOdds?,
        playstyleGoal: PlaystyleGoal,
        rankTier: RankTier,
        isHighElo: Boolean,
        queueMode: MatchQueueMode
    ): ThreeRoundSimulation {
        val goldAfterHold3 = projectGoldAfterRounds(startGold = gold, rounds = 3, xpSpendPerRound = 0)
        val xpSpendPerRound = if (level < targetRollLevel) 8 else 0
        val goldAfterPush3 = projectGoldAfterRounds(startGold = gold, rounds = 3, xpSpendPerRound = xpSpendPerRound)

        val expectedLevelCurve = estimateBaselineLevel(majorStage, minorStage)
        val isBleedFast = recentHpDelta <= -18 || hp <= 35
        val isCriticalHp = hp <= 30

        // Score 1: Hold Econ / Interest 50g
        var econScore = 58
        if (gold in 10..49 && hp >= 55) econScore += 22
        if (gold >= 50 && level < targetRollLevel && majorStage <= 3) econScore += 10
        if (!isHighElo && !rankTier.isHighElo && gold < 50 && hp >= 40) econScore += 14
        if (isCriticalHp) econScore -= 42
        else if (hp <= 45) econScore -= 18
        if (majorStage >= 5 && gold >= 40) econScore -= 16

        // Score 2: Push Level XP
        var pushXpScore = 45
        if (level < expectedLevelCurve && gold >= 16) pushXpScore += 24
        if (level < targetRollLevel && gold >= 44) pushXpScore += 28
        if (playstyleGoal == PlaystyleGoal.SAFE_2_STAR && level < 8 && majorStage >= 3 && gold >= 32) {
            pushXpScore += 16
        }
        if (isStandardLevelUpRound(majorStage, minorStage) && gold >= 24 && level < targetRollLevel) {
            pushXpScore += 14
        }
        if (playstyleGoal == PlaystyleGoal.REROLL_3_STAR && level >= targetRollLevel) {
            pushXpScore -= 25
        }
        if (level >= 9) pushXpScore -= 30
        if (isCriticalHp && level >= targetRollLevel) pushXpScore -= 20

        // Score 3: Roll Down / Stabilize
        var rollScore = 36
        if (isCriticalHp && gold >= 14) rollScore += 52
        else if (hp <= 45 && majorStage >= 4 && gold >= 24) rollScore += 34
        else if (isBleedFast && majorStage >= 3 && gold >= 24) rollScore += 24

        if (level >= targetRollLevel && isStandardRollRound(majorStage, minorStage) && rollBudgetGold >= 20) {
            rollScore += 28
        }
        if (playstyleGoal == PlaystyleGoal.REROLL_3_STAR && level == targetRollLevel && gold >= 50) {
            if (primaryCarryOdds?.canSafelyChase3Star != false) {
                rollScore += 32
            } else {
                rollScore -= 18
            }
        }
        if (primaryCarryOdds != null && primaryCarryOdds.hitInBudgetChancePercent >= 65.0 && level >= targetRollLevel) {
            rollScore += 12
        }
        if (primaryCarryOdds != null && primaryCarryOdds.remainingPool <= 2) {
            rollScore -= 28
        }
        if (majorStage <= 2 && hp >= 70) rollScore -= 30
        if (queueMode == MatchQueueMode.RANKED && hp <= 40 && gold >= 20) {
            rollScore += 10 // Ranked protects Top 4 aggressively when low HP
        }

        val hpBleedRisk = when {
            hp <= 28 -> "Nguy hiểm ($hp máu)"
            hp <= 45 || recentHpDelta <= -18 -> "Cảnh báo tụt máu"
            hp <= 70 -> "Trung bình"
            else -> "An toàn ($hp máu)"
        }

        val nextSpikeStage = when {
            level < 6 -> "3-2 (Cấp 6)"
            targetRollLevel <= 6 -> "3-2 / 3-5 (Roll cấp 6)"
            targetRollLevel == 7 -> "4-1 (Cấp 7)"
            level < 8 -> "4-2 (Cấp 8)"
            else -> "5-1 (Cấp 9)"
        }

        return ThreeRoundSimulation(
            projectedGoldHold3Rounds = goldAfterHold3,
            projectedGoldPushXp3Rounds = goldAfterPush3,
            rollBudgetGold = rollBudgetGold,
            recommendedRollFloorGold = recommendedFloorGold,
            econScore = econScore.coerceIn(0, 100),
            pushXpScore = pushXpScore.coerceIn(0, 100),
            rollScore = rollScore.coerceIn(0, 100),
            hpBleedRisk = hpBleedRisk,
            nextSpikeStage = nextSpikeStage
        )
    }

    private fun chooseBestDirective(
        stage: String,
        majorStage: Int,
        gold: Int,
        level: Int,
        hp: Int,
        unslammed: Int,
        effectiveRollLevel: Int,
        contestedOpponents: Int,
        primaryCarryOdds: CarryRollOdds?,
        suggestedPivot: CompViabilityScore?,
        simulation: ThreeRoundSimulation,
        isHighElo: Boolean,
        queueMode: MatchQueueMode,
        playstyleGoal: PlaystyleGoal
    ): Quadruple<TacticalActionType, Int, String, String> {
        // Priority 1: Severe contested lobby -> immediate pivot recommendation
        if (suggestedPivot != null &&
            (contestedOpponents >= 2 || (primaryCarryOdds != null && primaryCarryOdds.remainingPool <= 3))
        ) {
            val pivotName = suggestedPivot.comp.compName
            val headline = "Xoay sang $pivotName (trống bài, điểm ${suggestedPivot.totalScore})"
            val rationale = "Có $contestedOpponents nhà tranh bài hiện tại" +
                (primaryCarryOdds?.let { ", ${it.championName} chỉ còn ${it.remainingPool}/${it.totalPoolSize} con" } ?: "") +
                ". $pivotName đang trống và tỷ lệ Top 4 cao hơn."
            return Quadruple(TacticalActionType.PIVOT_COMP, 91, headline, rationale)
        }

        // Priority 2: Emergency low HP with unspent gold
        if (hp <= 30 && gold >= 16) {
            val hitNote = primaryCarryOdds?.let {
                " (${it.hitInBudgetChancePercent.roundToInt()}% ra ${it.championName})"
            }.orEmpty()
            val headline = "Máu thấp ($hp) — xả roll về ${simulation.recommendedRollFloorGold}g ổn định ngay$hitNote"
            val rationale = "Không được chết mang theo ${gold}g. Xả tối đa ${simulation.rollBudgetGold}g tìm khung 2★ giữ Top 4."
            return Quadruple(TacticalActionType.ROLL_STABILIZE, 94, headline, rationale)
        }

        // Priority 3: High unslammed item drag in Ranked / High-Elo
        if (unslammed >= 3 && majorStage >= 2 && (isHighElo || queueMode == MatchQueueMode.RANKED || hp <= 65)) {
            val headline = "Ghép ngay đồ từ $unslammed mảnh đang dư để giữ máu"
            val rationale = "Giữ quá nhiều mảnh đồ ở Stage $stage gây tụt máu oan. Ghép 1–2 đồ đa dụng cho carry/tank ngay."
            return Quadruple(TacticalActionType.SLAM_ITEMS, 85, headline, rationale)
        }

        // Priority 4: Reroll 3* discipline check
        if (playstyleGoal == PlaystyleGoal.REROLL_3_STAR &&
            level == effectiveRollLevel &&
            gold >= 50 &&
            primaryCarryOdds != null
        ) {
            if (!primaryCarryOdds.canSafelyChase3Star) {
                val headline = "Đừng săn 3★ ${primaryCarryOdds.championName} (còn ${primaryCarryOdds.remainingPool}), đẩy cấp giữ 2★"
                val rationale = "Đối thủ đang giữ ${primaryCarryOdds.opponentCopies} bản sao — tỷ lệ ra 3★ lỗ vàng, đẩy cấp lên 8–9 an toàn hơn."
                return Quadruple(TacticalActionType.PUSH_LEVEL_XP, 88, headline, rationale)
            }
            val headline = "Slow-roll trên 50g tìm ${primaryCarryOdds.championName} 3★ (${primaryCarryOdds.refreshHitChancePercent}%/lượt)"
            val rationale = "Bể còn ${primaryCarryOdds.remainingPool}/${primaryCarryOdds.totalPoolSize} con, trung bình ~${primaryCarryOdds.expectedGoldPerCopy}g/con. Giữ tối thiểu 50g lấy lợi tức."
            return Quadruple(TacticalActionType.SLOW_ROLL_50, 87, headline, rationale)
        }

        // Priority 5: Pick winner among 3-round simulated macro lines
        val bestScore = maxOf(simulation.econScore, simulation.pushXpScore, simulation.rollScore)
        return when {
            simulation.rollScore == bestScore -> {
                val carryInfo = primaryCarryOdds?.let {
                    "${it.championName}: ${it.hitInBudgetChancePercent.roundToInt()}% ra với ${simulation.rollBudgetGold}g"
                } ?: "Xả về mốc ${simulation.recommendedRollFloorGold}g"
                Quadruple(
                    TacticalActionType.ROLL_STABILIZE,
                    bestScore.coerceIn(65, 92),
                    "Xả roll về ${simulation.recommendedRollFloorGold}g chốt khung cấp $level",
                    "$carryInfo • Bể còn ${primaryCarryOdds?.remainingPool ?: "--"} bản sao • Tránh tụt máu Stage $stage."
                )
            }
            simulation.pushXpScore == bestScore -> {
                Quadruple(
                    TacticalActionType.PUSH_LEVEL_XP,
                    bestScore.coerceIn(65, 90),
                    "Đẩy cấp hướng tới Lv$effectiveRollLevel (3 vòng còn ~${simulation.projectedGoldPushXp3Rounds}g)",
                    "Giữ nhịp độ lobby, mở khóa tỷ lệ tướng cao ở ${simulation.nextSpikeStage}."
                )
            }
            else -> {
                Quadruple(
                    TacticalActionType.ECON_INTEREST,
                    bestScore.coerceIn(65, 90),
                    "Giữ lợi tức tối đa (3 vòng đạt ~${simulation.projectedGoldHold3Rounds}g)",
                    "Máu ${simulation.hpBleedRisk}. Không roll vội, tích tiền chuẩn bị mốc ${simulation.nextSpikeStage}."
                )
            }
        }
    }

    private fun estimateTop4Probability(
        majorStage: Int,
        gold: Int,
        level: Int,
        hp: Int,
        unslammed: Int,
        contestedOpponents: Int,
        primaryCarryOdds: CarryRollOdds?
    ): Int {
        val hpBenchmark = when (majorStage) {
            1, 2 -> 80
            3 -> 65
            4 -> 48
            else -> 32
        }
        val goldBenchmark = when (majorStage) {
            1, 2 -> 20
            3 -> 40
            4 -> 35
            else -> 20
        }
        val levelBenchmark = estimateBaselineLevel(majorStage, 2)

        var prob = 52
        prob += ((hp - hpBenchmark) * 0.45).roundToInt().coerceIn(-24, 18)
        prob += ((gold - goldBenchmark) * 0.35).roundToInt().coerceIn(-12, 14)
        prob += ((level - levelBenchmark) * 7).coerceIn(-14, 14)
        prob -= when (contestedOpponents) {
            0 -> -6 // Uncontested bonus!
            1 -> 3
            2 -> 12
            else -> 20
        }
        if (unslammed >= 4) prob -= 7
        if (primaryCarryOdds != null && primaryCarryOdds.remainingPool <= 2) prob -= 10
        return prob.coerceIn(12, 95)
    }

    private fun computeRollFloorGold(
        hp: Int,
        majorStage: Int,
        minorStage: Int,
        level: Int,
        targetRollLevel: Int,
        playstyleGoal: PlaystyleGoal,
        isHighElo: Boolean,
        queueMode: MatchQueueMode
    ): Int = when {
        hp <= 22 -> 0
        hp <= 32 -> 10
        hp <= 45 && majorStage >= 4 -> 20
        playstyleGoal == PlaystyleGoal.REROLL_3_STAR && level == targetRollLevel && hp > 45 -> 50
        majorStage >= 4 && minorStage >= 2 && level >= targetRollLevel -> 20
        !isHighElo && queueMode == MatchQueueMode.NORMAL && hp > 50 -> 50
        else -> 30
    }

    private fun projectGoldAfterRounds(startGold: Int, rounds: Int, xpSpendPerRound: Int): Int {
        var g = startGold.coerceAtLeast(0)
        repeat(rounds.coerceAtLeast(0)) {
            val interest = (g / 10).coerceIn(0, 5)
            g = (g + BASE_ROUND_INCOME + interest - xpSpendPerRound).coerceAtLeast(0)
        }
        return g
    }

    private fun parseStage(stage: String): Pair<Int, Int> {
        val parts = stage.trim().split("-", ":")
        val major = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(1, 7) ?: 2
        val minor = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 7) ?: 1
        return major to minor
    }

    private fun estimateBaselineLevel(majorStage: Int, minorStage: Int): Int = when {
        majorStage <= 1 -> 3
        majorStage == 2 && minorStage <= 4 -> 4
        majorStage == 2 -> 5
        majorStage == 3 && minorStage <= 1 -> 5
        majorStage == 3 -> 6
        majorStage == 4 && minorStage <= 1 -> 7
        majorStage == 4 -> 8
        majorStage == 5 -> 8
        else -> 9
    }

    private fun estimateBaselineGold(majorStage: Int): Int = when (majorStage) {
        1 -> 8
        2 -> 20
        3 -> 40
        else -> 30
    }

    private fun defaultTargetRollLevel(playstyleGoal: PlaystyleGoal): Int = when (playstyleGoal) {
        PlaystyleGoal.SAFE_2_STAR -> 8
        PlaystyleGoal.REROLL_3_STAR -> 6
        PlaystyleGoal.ADAPTIVE_FLEX -> 8
    }

    private fun isStandardLevelUpRound(major: Int, minor: Int): Boolean =
        (major == 2 && (minor == 1 || minor == 5)) ||
            (major == 3 && minor == 2) ||
            (major == 4 && (minor == 1 || minor == 2)) ||
            (major == 5 && minor == 1)

    private fun isStandardRollRound(major: Int, minor: Int): Boolean =
        (major == 3 && (minor == 2 || minor == 5)) ||
            (major == 4 && (minor == 1 || minor == 2 || minor == 5)) ||
            (major >= 5 && minor == 1)

    private fun inferCostFromRollLevel(rollLevel: Int): Int = when {
        rollLevel <= 5 -> 1
        rollLevel == 6 -> 2
        rollLevel == 7 -> 3
        rollLevel == 8 -> 4
        else -> 5
    }

    private data class Quadruple<A, B, C, D>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D
    )

    companion object {
        private const val BASE_ROUND_INCOME: Int = 5

        // Official TFT Shop Odds table by Level (1..10) for Champion Cost 1..5
        private val SHOP_ODDS_BY_LEVEL: Array<DoubleArray> = arrayOf(
            doubleArrayOf(1.00, 0.00, 0.00, 0.00, 0.00), // Lv 1
            doubleArrayOf(1.00, 0.00, 0.00, 0.00, 0.00), // Lv 2
            doubleArrayOf(0.75, 0.25, 0.00, 0.00, 0.00), // Lv 3
            doubleArrayOf(0.55, 0.30, 0.15, 0.00, 0.00), // Lv 4
            doubleArrayOf(0.45, 0.33, 0.20, 0.02, 0.00), // Lv 5
            doubleArrayOf(0.30, 0.40, 0.25, 0.05, 0.00), // Lv 6
            doubleArrayOf(0.19, 0.30, 0.40, 0.10, 0.01), // Lv 7
            doubleArrayOf(0.17, 0.24, 0.32, 0.24, 0.03), // Lv 8
            doubleArrayOf(0.15, 0.18, 0.25, 0.30, 0.12), // Lv 9
            doubleArrayOf(0.05, 0.10, 0.20, 0.40, 0.25)  // Lv 10
        )

        fun shopOddForCost(level: Int, cost: Int): Double {
            val row = SHOP_ODDS_BY_LEVEL[(level - 1).coerceIn(0, SHOP_ODDS_BY_LEVEL.lastIndex)]
            return row[(cost - 1).coerceIn(0, 4)]
        }

        fun defaultPoolSizeForCost(cost: Int): Int = when (cost) {
            1 -> 30
            2 -> 25
            3 -> 18
            4 -> 10
            else -> 9
        }

        private fun defaultDistinctUnitsForCost(cost: Int): Int = when (cost) {
            1 -> 13
            2 -> 13
            3 -> 13
            4 -> 12
            else -> 8
        }
    }
}
