package com.tftcoach.app.domain.vision

import com.tftcoach.app.data.local.entity.RoundSnapshotEntity
import com.tftcoach.app.data.local.model.BenchUnitSnapshot
import com.tftcoach.app.data.local.model.BoardUnitSnapshot
import kotlinx.serialization.Serializable

/**
 * High-level TFT round phase inferred from HUD timer, stage pattern, and visual indicator strip.
 */
@Serializable
enum class GamePhase {
    UNKNOWN,
    PLANNING,
    COMBAT,
    CAROUSEL,
    AUGMENT
}

/**
 * Parsed state of one of the 5 TFT Shop cards.
 */
@Serializable
data class ShopSlotObservation(
    val slotIndex: Int,
    val rawText: String = "",
    val matchedChampionId: String? = null,
    val matchedChampionName: String? = null,
    val cost: Int? = null,
    val confidence: Float = 0f,
    val isEmptyOrPurchased: Boolean = false
) {
    val isRecognized: Boolean
        get() = !isEmptyOrPurchased && !matchedChampionId.isNullOrBlank() && !matchedChampionName.isNullOrBlank()
}

/**
 * Lightweight histogram/occupancy observation for a single slot on the left item bench.
 */
@Serializable
data class ItemBenchSlotObservation(
    val slotIndex: Int,
    val isOccupied: Boolean,
    val matchedItemId: String? = null,
    val matchedItemName: String? = null,
    val isComponent: Boolean = true,
    val confidence: Float = 0f
)

/**
 * Complete Read-Only frame analysis produced by [VisionEngine] from percentage-based HUD ROIs.
 * Feeds directly into FastBrainEngine (< 50ms local alerts) and DeepBrainEngine (combat pre-fetching).
 */
@Serializable
data class GameFrameObservation(
    val timestampMillis: Long,
    val stage: String? = null,
    val gold: Int? = null,
    val level: Int? = null,
    val hp: Int? = null,
    val prepRemainingSeconds: Int? = null,
    val phase: GamePhase = GamePhase.UNKNOWN,
    val viewedPlayerName: String? = null,
    val shopSlots: List<ShopSlotObservation> = emptyList(),
    val itemBenchSlots: List<ItemBenchSlotObservation> = emptyList(),
    val occupiedItemBenchCount: Int = 0,
    val unslammedComponentCount: Int = 0,
    val processingTimeMs: Long = 0L
) {
    fun recognizedShopChampionIds(): List<String> =
        shopSlots.mapNotNull { slot -> slot.matchedChampionId.takeIf { slot.isRecognized } }

    fun recognizedShopChampionNames(): List<String> =
        shopSlots.mapNotNull { slot -> slot.matchedChampionName.takeIf { slot.isRecognized } }

    /**
     * Current TFT interest bracket (10/20/30/40/50) or null if gold < 10 or unreadable.
     */
    fun interestBracket(): Int? {
        val currentGold = gold ?: return null
        if (currentGold < 10) return null
        return ((currentGold / 10).coerceAtMost(5)) * 10
    }

    /**
     * Converts this live HUD observation into a Room-safe [RoundSnapshotEntity] for persistence.
     * Returns null if mandatory match/stage fields are missing.
     */
    fun toRoundSnapshotEntity(
        matchId: String,
        board: List<BoardUnitSnapshot> = emptyList(),
        bench: List<BenchUnitSnapshot> = emptyList(),
        fallbackLevel: Int = 1,
        fallbackHp: Int = 100,
        contestedCount: Int = 0
    ): RoundSnapshotEntity? {
        val safeMatchId = matchId.trim()
        val safeStage = stage?.trim().orEmpty()
        if (safeMatchId.isEmpty() || safeStage.isEmpty()) return null

        val resolvedItems = itemBenchSlots
            .filter { it.isOccupied }
            .mapIndexed { idx, slot ->
                slot.matchedItemName?.takeIf { it.isNotBlank() }
                    ?: "UnidentifiedItem#${slot.slotIndex + 1}_${idx + 1}"
            }

        return RoundSnapshotEntity(
            matchId = safeMatchId,
            stage = safeStage,
            gold = (gold ?: 0).coerceAtLeast(0),
            level = (level ?: fallbackLevel).coerceIn(1, 11),
            hp = (hp ?: fallbackHp).coerceIn(0, 150),
            board = board,
            bench = bench,
            items = resolvedItems,
            contestedCount = contestedCount.coerceAtLeast(0)
        )
    }
}

/**
 * Result of analyzing a single opponent's arena captured via Semi-Auto Scouting.
 */
@Serializable
data class ScoutedOpponentBoard(
    val opponentName: String,
    val normalizedOpponentKey: String,
    val stage: String? = null,
    val timestampMillis: Long,
    val detectedTraits: List<String> = emptyList(),
    val detectedChampions: List<BoardUnitSnapshot> = emptyList(),
    val contestedCopiesByChampion: Map<String, Int> = emptyMap(),
    val boardVisualHash: Long = 0L,
    val processingTimeMs: Long = 0L
)

/**
 * Aggregated lobby contested-pool counts computed across all recently scouted opponents.
 */
@Serializable
data class ContestedPoolSummary(
    val totalContestedOpponents: Int = 0,
    val totalContestedCopies: Int = 0,
    val copiesByChampionId: Map<String, Int> = emptyMap(),
    val remainingPoolByChampionId: Map<String, Int> = emptyMap(),
    val scoutedBoards: Map<String, ScoutedOpponentBoard> = emptyMap(),
    val updatedAtMillis: Long = 0L
)

/**
 * Events emitted by [com.tftcoach.app.service.ScreenCaptureService] for Phase 4 engines & Phase 5 UI.
 */
sealed interface CaptureEvent {
    data class FrameAnalyzed(
        val observation: GameFrameObservation,
        val isPhaseTransitionToCombat: Boolean,
        val isStageChanged: Boolean
    ) : CaptureEvent

    data class OpponentScouted(
        val opponentBoard: ScoutedOpponentBoard,
        val contestedSummary: ContestedPoolSummary
    ) : CaptureEvent

    data class ScoutingSessionFinished(
        val scoutedOpponentsCount: Int,
        val contestedSummary: ContestedPoolSummary,
        val timestampMillis: Long
    ) : CaptureEvent
}

/**
 * Lifecycle & operational status of [com.tftcoach.app.service.ScreenCaptureService].
 */
sealed interface ScreenCaptureState {
    data object Idle : ScreenCaptureState

    data class Running(
        val isCoachingActive: Boolean,
        val isScoutingMode: Boolean,
        val captureWidth: Int,
        val captureHeight: Int,
        val lastFrameTimestampMillis: Long = 0L
    ) : ScreenCaptureState

    data class Error(val message: String) : ScreenCaptureState

    data object Stopped : ScreenCaptureState
}
