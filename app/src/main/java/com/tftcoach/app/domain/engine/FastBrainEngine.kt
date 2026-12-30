package com.tftcoach.app.domain.engine

import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.data.local.entity.MetaCompEntity
import com.tftcoach.app.domain.vision.GameFrameObservation
import com.tftcoach.app.domain.vision.GamePhase
import com.tftcoach.app.domain.vision.TftOcrParser
import com.tftcoach.app.service.StreamingTTSManager

/**
 * Deterministic local rule categories executed by [FastBrainEngine] in < 50ms with zero network I/O.
 */
enum class FastAlertType {
    TARGET_CHAMPION_IN_SHOP,
    INTEREST_THRESHOLD_REACHED,
    UNSLAMMED_ITEMS_LOW_TIMER,
    CONTESTED_PIVOT_WARNING,
    LOW_HP_STABILIZE
}

/**
 * Playback priority mapping directly to [StreamingTTSManager.speakUrgent] (QUEUE_FLUSH) vs
 * [StreamingTTSManager.speakQueued] (QUEUE_ADD).
 */
enum class AlertPriority {
    URGENT_INTERRUPT,
    NORMAL_QUEUED
}

/**
 * Immutable local tactical alert emitted by [FastBrainEngine].
 */
data class FastBrainAlert(
    val type: FastAlertType,
    val priority: AlertPriority,
    val spokenMessage: String,
    val dedupKey: String,
    val timestampMillis: Long,
    val evaluationTimeMs: Long = 0L
)

/**
 * "Não Nhanh" — Ultra-low-latency local Kotlin tactical engine (< 50ms, zero API calls).
 *
 * Enforces five deterministic hard rules:
 * 1. Immediate urgent alert (`QUEUE_FLUSH`) whenever any of the 5 shop slots contains a champion
 *    belonging to the active target composition.
 * 2. Interest bracket reminder when crossing 10 / 20 / 30 / 40 / 50 gold thresholds.
 * 3. High-Elo item-slam alert (`QUEUE_FLUSH`) when < 8 seconds of planning remain and the player
 *    still has >= 2 uncombined item components sitting on the item bench.
 * 4. Instant counter-scout pivot warning when >= 2 opponents contest the target comp and a clear
 *    uncontested pivot is available.
 * 5. Emergency low-HP stabilization alert when HP <= 30 with >= 24 unspent gold during Planning.
 */
class FastBrainEngine(
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()

    // Canonical champion ID -> human display name for target comp units
    private val targetChampionsById = LinkedHashMap<String, String>()
    private val targetChampionNamesByCanonical = LinkedHashMap<String, String>()

    // Anti-spam deduplication state
    private var lastShopAlertKey: String? = null
    private var lastShopAlertTimestampMs: Long = 0L
    private var lastObservedGoldBracket: Int = 0
    private var lastInterestStage: String? = null
    private var lastAnnouncedInterestBracketInStage: Int = 0
    private var lastLowTimerItemAlertStage: String? = null
    private var lastLowTimerItemAlertMs: Long = 0L
    private var lastPivotAlertKey: String? = null
    private var lastPivotAlertMs: Long = 0L
    private var lastLowHpAlertStage: String? = null

    /**
     * Configures the target champion list from a selected [MetaCompEntity] and Room DB catalog.
     */
    fun setTargetComp(
        metaComp: MetaCompEntity?,
        championCatalog: List<ChampionEntity>
    ) {
        synchronized(lock) {
            targetChampionsById.clear()
            targetChampionNamesByCanonical.clear()
            lastShopAlertKey = null
            lastPivotAlertKey = null

            if (metaComp == null) return
            val catalogById = championCatalog.associateBy { it.id }
            val catalogByCanonical = championCatalog.associateBy { TftOcrParser.canonicalAlphaNum(it.name) }

            for (rawEntry in metaComp.coreChampions) {
                val trimmed = rawEntry.trim()
                if (trimmed.isEmpty()) continue
                val entity = catalogById[trimmed]
                    ?: catalogByCanonical[TftOcrParser.canonicalAlphaNum(trimmed)]
                if (entity != null) {
                    targetChampionsById[entity.id] = entity.name
                    targetChampionNamesByCanonical[TftOcrParser.canonicalAlphaNum(entity.name)] = entity.name
                } else {
                    targetChampionsById[trimmed] = trimmed.removePrefix("TFT_").replace('_', ' ')
                    targetChampionNamesByCanonical[TftOcrParser.canonicalAlphaNum(trimmed)] =
                        trimmed.removePrefix("TFT_").replace('_', ' ')
                }
            }
        }
    }

    /**
     * Directly sets tracked target champion IDs and display names (e.g. custom user targets).
     */
    fun setTargetChampions(championsById: Map<String, String>) {
        synchronized(lock) {
            targetChampionsById.clear()
            targetChampionNamesByCanonical.clear()
            lastShopAlertKey = null
            lastPivotAlertKey = null
            for ((id, name) in championsById) {
                val cleanId = id.trim()
                val cleanName = name.trim()
                if (cleanId.isNotEmpty() && cleanName.isNotEmpty()) {
                    targetChampionsById[cleanId] = cleanName
                    targetChampionNamesByCanonical[TftOcrParser.canonicalAlphaNum(cleanName)] = cleanName
                }
            }
        }
    }

    fun currentTargetChampionIds(): Set<String> = synchronized(lock) {
        targetChampionsById.keys.toSet()
    }

    /**
     * Evaluates all local hard rules synchronously in < 5ms (budget < 50ms).
     */
    fun evaluate(
        observation: GameFrameObservation,
        isHighEloMode: Boolean,
        tacticalPlan: TacticalPlanSnapshot? = null
    ): List<FastBrainAlert> {
        val startNs = System.nanoTime()
        val now = clockMillis()
        val alerts = mutableListOf<FastBrainAlert>()

        synchronized(lock) {
            // Rule 1: Target composition champion spotted in the 5 shop slots
            evaluateTargetShopRuleLocked(observation, now)?.let(alerts::add)

            // Rule 2: Gold interest threshold (10 / 20 / 30 / 40 / 50)
            evaluateInterestRuleLocked(observation, now)?.let(alerts::add)

            // Rule 3: High-Elo unslammed item components with < 8 seconds of prep remaining
            if (isHighEloMode) {
                evaluateLowTimerItemsRuleLocked(observation, now)?.let(alerts::add)
            }

            // Rule 4: Instant counter-scout pivot warning from live TacticalSimulationEngine
            if (tacticalPlan != null) {
                evaluateContestedPivotRuleLocked(observation, tacticalPlan, now)?.let(alerts::add)
                evaluateLowHpStabilizeRuleLocked(observation, tacticalPlan, now)?.let(alerts::add)
            }
        }

        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
        return alerts.map { it.copy(evaluationTimeMs = elapsedMs) }
    }

    /**
     * Routes generated local alerts directly into [StreamingTTSManager].
     * Urgent alerts preempt ongoing speech via `QUEUE_FLUSH` for instant reaction.
     */
    fun dispatchAlerts(
        alerts: List<FastBrainAlert>,
        ttsManager: StreamingTTSManager
    ) {
        if (alerts.isEmpty()) return
        val urgent = alerts.filter { it.priority == AlertPriority.URGENT_INTERRUPT }
        val normal = alerts.filter { it.priority == AlertPriority.NORMAL_QUEUED }

        if (urgent.isNotEmpty()) {
            val combinedUrgent = urgent.joinToString(" ") { it.spokenMessage }
            ttsManager.speakUrgent(combinedUrgent)
        }
        normal.forEach { alert ->
            ttsManager.speakQueued(alert.spokenMessage)
        }
    }

    fun resetForNewMatch() {
        synchronized(lock) {
            lastShopAlertKey = null
            lastShopAlertTimestampMs = 0L
            lastObservedGoldBracket = 0
            lastInterestStage = null
            lastAnnouncedInterestBracketInStage = 0
            lastLowTimerItemAlertStage = null
            lastLowTimerItemAlertMs = 0L
            lastPivotAlertKey = null
            lastPivotAlertMs = 0L
            lastLowHpAlertStage = null
        }
    }

    private fun evaluateTargetShopRuleLocked(
        observation: GameFrameObservation,
        nowMillis: Long
    ): FastBrainAlert? {
        if (targetChampionsById.isEmpty() || observation.shopSlots.isEmpty()) return null

        val matchedHits = mutableListOf<Pair<Int, String>>()
        for (slot in observation.shopSlots) {
            if (!slot.isRecognized) continue
            val id = slot.matchedChampionId
            val name = slot.matchedChampionName
            val matchedDisplayName = when {
                id != null && targetChampionsById.containsKey(id) -> targetChampionsById[id]
                name != null -> targetChampionNamesByCanonical[TftOcrParser.canonicalAlphaNum(name)]
                else -> null
            }
            if (matchedDisplayName != null) {
                matchedHits.add(slot.slotIndex to matchedDisplayName)
            }
        }

        if (matchedHits.isEmpty()) {
            lastShopAlertKey = null
            return null
        }

        val stagePart = observation.stage ?: "unknown"
        val signature = matchedHits.joinToString(",") { "${it.first}:${it.second}" }
        val dedupKey = "shop:$stagePart:$signature"

        val sameShopWithinCooldown = dedupKey == lastShopAlertKey &&
            (nowMillis - lastShopAlertTimestampMs) < SHOP_REPEAT_COOLDOWN_MS
        if (sameShopWithinCooldown) return null

        lastShopAlertKey = dedupKey
        lastShopAlertTimestampMs = nowMillis

        val uniqueNames = matchedHits.map { it.second }.distinct()
        val message = when (uniqueNames.size) {
            1 -> "Có ${uniqueNames[0]} trong cửa hàng, mua ngay!"
            2 -> "Có ${uniqueNames[0]} và ${uniqueNames[1]} trong cửa hàng, mua ngay!"
            else -> "Có ${uniqueNames.take(3).joinToString(", ")} trong cửa hàng, mua ngay!"
        }

        return FastBrainAlert(
            type = FastAlertType.TARGET_CHAMPION_IN_SHOP,
            priority = AlertPriority.URGENT_INTERRUPT,
            spokenMessage = message,
            dedupKey = dedupKey,
            timestampMillis = nowMillis
        )
    }

    private fun evaluateInterestRuleLocked(
        observation: GameFrameObservation,
        nowMillis: Long
    ): FastBrainAlert? {
        val gold = observation.gold ?: return null
        val bracket = observation.interestBracket() ?: 0
        val stage = observation.stage ?: "unknown"

        if (stage != lastInterestStage) {
            lastInterestStage = stage
            lastAnnouncedInterestBracketInStage = 0
        }

        val previousBracket = lastObservedGoldBracket
        lastObservedGoldBracket = bracket

        if (bracket < 10) return null
        // Fire when crossing upward into a higher 10/20/30/40/50 interest tier not yet announced this stage
        if (bracket <= previousBracket || bracket <= lastAnnouncedInterestBracketInStage) {
            return null
        }

        lastAnnouncedInterestBracketInStage = bracket
        val message = if (bracket == 50) {
            "Đủ mốc 50 vàng lợi tức tối đa, giữ tiền nhé."
        } else {
            "Đủ mốc $bracket vàng lợi tức."
        }

        return FastBrainAlert(
            type = FastAlertType.INTEREST_THRESHOLD_REACHED,
            priority = AlertPriority.NORMAL_QUEUED,
            spokenMessage = message,
            dedupKey = "interest:$stage:$bracket",
            timestampMillis = nowMillis
        )
    }

    private fun evaluateLowTimerItemsRuleLocked(
        observation: GameFrameObservation,
        nowMillis: Long
    ): FastBrainAlert? {
        if (observation.phase != GamePhase.PLANNING) return null
        val remainingSeconds = observation.prepRemainingSeconds ?: return null
        if (remainingSeconds !in 1..LOW_TIMER_THRESHOLD_SECONDS) return null
        if (observation.unslammedComponentCount < MIN_UNSLAMMED_COMPONENTS_FOR_ALERT) return null

        val stage = observation.stage ?: "unknown"
        if (stage == lastLowTimerItemAlertStage &&
            (nowMillis - lastLowTimerItemAlertMs) < LOW_TIMER_REPEAT_COOLDOWN_MS
        ) {
            return null
        }

        lastLowTimerItemAlertStage = stage
        lastLowTimerItemAlertMs = nowMillis

        val message = "Còn $remainingSeconds giây chuẩn bị mà vẫn dư ${observation.unslammedComponentCount} mảnh đồ, ghép giữ máu ngay!"
        return FastBrainAlert(
            type = FastAlertType.UNSLAMMED_ITEMS_LOW_TIMER,
            priority = AlertPriority.URGENT_INTERRUPT,
            spokenMessage = message,
            dedupKey = "unslammed:$stage",
            timestampMillis = nowMillis
        )
    }

    private fun evaluateContestedPivotRuleLocked(
        observation: GameFrameObservation,
        plan: TacticalPlanSnapshot,
        nowMillis: Long
    ): FastBrainAlert? {
        if (plan.recommendedAction != TacticalActionType.PIVOT_COMP) return null
        val pivot = plan.suggestedPivot ?: return null
        val stage = observation.stage ?: "unknown"
        val key = "pivot:$stage:${pivot.comp.compId}"
        if (key == lastPivotAlertKey && (nowMillis - lastPivotAlertMs) < PIVOT_REPEAT_COOLDOWN_MS) {
            return null
        }

        lastPivotAlertKey = key
        lastPivotAlertMs = nowMillis
        return FastBrainAlert(
            type = FastAlertType.CONTESTED_PIVOT_WARNING,
            priority = AlertPriority.URGENT_INTERRUPT,
            spokenMessage = "Tranh bài nặng rồi, xoay sang ${pivot.comp.compName} đang trống ngay!",
            dedupKey = key,
            timestampMillis = nowMillis
        )
    }

    private fun evaluateLowHpStabilizeRuleLocked(
        observation: GameFrameObservation,
        plan: TacticalPlanSnapshot,
        nowMillis: Long
    ): FastBrainAlert? {
        if (observation.phase != GamePhase.PLANNING) return null
        val hp = observation.hp ?: return null
        val gold = observation.gold ?: return null
        if (hp > CRITICAL_HP_THRESHOLD || gold < MIN_UNSPENT_GOLD_LOW_HP) return null

        val stage = observation.stage ?: "unknown"
        if (stage == lastLowHpAlertStage) return null

        lastLowHpAlertStage = stage
        val floor = plan.simulation.recommendedRollFloorGold
        return FastBrainAlert(
            type = FastAlertType.LOW_HP_STABILIZE,
            priority = AlertPriority.URGENT_INTERRUPT,
            spokenMessage = "Máu chỉ còn $hp mà dư $gold vàng, xả roll về $floor vàng giữ Top 4 ngay!",
            dedupKey = "lowhp:$stage",
            timestampMillis = nowMillis
        )
    }

    companion object {
        const val LOW_TIMER_THRESHOLD_SECONDS: Int = 8
        const val MIN_UNSLAMMED_COMPONENTS_FOR_ALERT: Int = 2
        const val CRITICAL_HP_THRESHOLD: Int = 30
        const val MIN_UNSPENT_GOLD_LOW_HP: Int = 24
        private const val SHOP_REPEAT_COOLDOWN_MS: Long = 12_000L
        private const val LOW_TIMER_REPEAT_COOLDOWN_MS: Long = 20_000L
        private const val PIVOT_REPEAT_COOLDOWN_MS: Long = 45_000L
    }
}
