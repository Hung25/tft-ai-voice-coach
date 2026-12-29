package com.tftcoach.app.service

import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.domain.vision.CaptureEvent
import com.tftcoach.app.domain.vision.ContestedPoolSummary
import com.tftcoach.app.domain.vision.LightweightVisualMatcher
import com.tftcoach.app.domain.vision.ScoutedOpponentBoard
import com.tftcoach.app.domain.vision.TftOcrParser

/**
 * Decision produced by [SemiAutoScoutTracker] when evaluating a viewed board header.
 */
sealed interface ScoutSwitchDecision {
    data object NoChange : ScoutSwitchDecision

    data class CaptureOpponentBoard(
        val opponentName: String,
        val normalizedKey: String
    ) : ScoutSwitchDecision

    data class ReturnedToOwnBoard(
        val scoutedOpponentsInSession: Int
    ) : ScoutSwitchDecision
}

/**
 * Thread-safe state machine driving Semi-Auto Scouting and lobby contested-pool accounting.
 *
 * Flow:
 * 1. When the player taps through opponent boards during combat (or holds the Scout button),
 *    [shouldRunNameOcr] checks perceptual dHash64 deltas (< 0.2ms) to avoid unnecessary OCR.
 * 2. On visual change, [evaluateViewedBoard] compares the OCR-read player name against the
 *    user's own tactician name (with 1-char OCR jitter tolerance) and per-opponent debounce.
 * 3. When a new opponent board is analyzed in background, [recordScoutedBoard] updates the
 *    bounded 7-opponent lobby map and recomputes `contested_count` & remaining bag pool sizes.
 */
class SemiAutoScoutTracker(
    private val visualMatcher: LightweightVisualMatcher = LightweightVisualMatcher(),
    private val ocrParser: TftOcrParser = TftOcrParser(),
    private val dHashChangeThreshold: Int = LightweightVisualMatcher.BOARD_SWITCH_DHASH_THRESHOLD,
    private val opponentRescoutCooldownMs: Long = DEFAULT_OPPONENT_RESCOUT_COOLDOWN_MS
) {
    private val lock = Any()

    private var ownPlayerName: String? = null
    private var lastViewedPlayerName: String? = null
    private var hasVisualBaseline: Boolean = false
    private var lastHeaderHash: Long = 0L
    private var lastLobbyHash: Long = 0L
    private var inScoutingSession: Boolean = false
    private var scoutedCountInSession: Int = 0

    // Preserves update recency so eviction removes the stalest opponent if > 7 keys appear
    private val scoutedBoards = LinkedHashMap<String, ScoutedOpponentBoard>(MAX_LOBBY_OPPONENTS + 1, 0.75f, true)
    private val lastScoutTimestampByKey = HashMap<String, Long>(MAX_LOBBY_OPPONENTS + 1)
    private var latestSummary: ContestedPoolSummary = ContestedPoolSummary()

    fun setOwnPlayerName(playerName: String?) {
        synchronized(lock) {
            ownPlayerName = ocrParser.normalizePlayerName(playerName)
        }
    }

    fun getOwnPlayerName(): String? = synchronized(lock) { ownPlayerName }

    /**
     * Auto-learns the user's own tactician name from the first stable Planning frame when not
     * manually configured.
     */
    fun learnOwnPlayerNameIfUnset(observedName: String?) {
        val normalized = ocrParser.normalizePlayerName(observedName) ?: return
        synchronized(lock) {
            if (ownPlayerName == null) {
                ownPlayerName = normalized
                lastViewedPlayerName = normalized
            }
        }
    }

    /**
     * Fast < 0.2ms perceptual hash gate before invoking ML Kit OCR on the player name ROI.
     */
    fun shouldRunNameOcr(
        headerHash: Long,
        lobbyHash: Long,
        forceProbe: Boolean = false
    ): Boolean = synchronized(lock) {
        if (forceProbe || !hasVisualBaseline) {
            hasVisualBaseline = true
            lastHeaderHash = headerHash
            lastLobbyHash = lobbyHash
            return@synchronized true
        }

        val headerDelta = visualMatcher.hammingDistance(headerHash, lastHeaderHash)
        val lobbyDelta = visualMatcher.hammingDistance(lobbyHash, lastLobbyHash)
        if (headerDelta >= dHashChangeThreshold || lobbyDelta >= dHashChangeThreshold) {
            lastHeaderHash = headerHash
            lastLobbyHash = lobbyHash
            true
        } else {
            false
        }
    }

    /**
     * Determines whether [observedPlayerName] indicates a switch to a different opponent's board,
     * a return to the user's own board, or no meaningful change.
     */
    fun evaluateViewedBoard(
        observedPlayerName: String?,
        nowMillis: Long
    ): ScoutSwitchDecision {
        val normalized = ocrParser.normalizePlayerName(observedPlayerName)
            ?: return ScoutSwitchDecision.NoChange

        synchronized(lock) {
            val own = ownPlayerName
            if (own != null && ocrParser.areLikelySamePlayerName(normalized, own)) {
                lastViewedPlayerName = own
                if (inScoutingSession) {
                    val finishedCount = scoutedCountInSession
                    inScoutingSession = false
                    scoutedCountInSession = 0
                    return ScoutSwitchDecision.ReturnedToOwnBoard(finishedCount)
                }
                return ScoutSwitchDecision.NoChange
            }

            val rawKey = ocrParser.playerNameKey(normalized)
            if (rawKey.isEmpty()) return ScoutSwitchDecision.NoChange

            val sameAsCurrent = lastViewedPlayerName != null &&
                ocrParser.areLikelySamePlayerName(normalized, lastViewedPlayerName)
            if (sameAsCurrent) {
                // Still viewing the exact same opponent board (including 1-char OCR jitter)
                return ScoutSwitchDecision.NoChange
            }

            val canonicalKey = findMatchingOpponentKeyLocked(normalized) ?: rawKey
            val lastCaptureMs = lastScoutTimestampByKey[canonicalKey] ?: 0L
            val withinCooldown = lastCaptureMs > 0L && (nowMillis - lastCaptureMs) < opponentRescoutCooldownMs

            if (withinCooldown) {
                // Player flicked back onto an opponent already captured < cooldown ago; update cursor without re-OCR
                lastViewedPlayerName = scoutedBoards[canonicalKey]?.opponentName ?: normalized
                inScoutingSession = true
                return ScoutSwitchDecision.NoChange
            }

            val canonicalDisplayName = scoutedBoards[canonicalKey]?.opponentName ?: normalized
            lastViewedPlayerName = canonicalDisplayName
            inScoutingSession = true
            lastScoutTimestampByKey[canonicalKey] = nowMillis
            return ScoutSwitchDecision.CaptureOpponentBoard(
                opponentName = canonicalDisplayName,
                normalizedKey = canonicalKey
            )
        }
    }

    private fun findMatchingOpponentKeyLocked(candidateName: String): String? {
        for ((existingKey, existingBoard) in scoutedBoards) {
            if (ocrParser.areLikelySamePlayerName(candidateName, existingBoard.opponentName)) {
                return existingKey
            }
        }
        return null
    }

    /**
     * Records a freshly analyzed opponent board and recomputes exact contested champion copies
     * and remaining shared champion pool counts across all scouted opponents.
     */
    fun recordScoutedBoard(
        board: ScoutedOpponentBoard,
        catalog: List<ChampionEntity>,
        trackedChampionIds: Set<String> = emptySet(),
        ownCopiesByChampion: Map<String, Int> = emptyMap(),
        nowMillis: Long = board.timestampMillis
    ): ContestedPoolSummary = synchronized(lock) {
        scoutedBoards[board.normalizedOpponentKey] = board
        while (scoutedBoards.size > MAX_LOBBY_OPPONENTS) {
            val eldestKey = scoutedBoards.entries.firstOrNull()?.key ?: break
            scoutedBoards.remove(eldestKey)
            lastScoutTimestampByKey.remove(eldestKey)
        }
        scoutedCountInSession++
        latestSummary = recomputeSummaryLocked(
            catalog = catalog,
            trackedChampionIds = trackedChampionIds,
            ownCopiesByChampion = ownCopiesByChampion,
            nowMillis = nowMillis
        )
        latestSummary
    }

    /**
     * Recomputes contested counts immediately when the user's tracked/target comp changes
     * without waiting for another scouting pass.
     */
    fun recomputeWithTrackedChampions(
        catalog: List<ChampionEntity>,
        trackedChampionIds: Set<String>,
        ownCopiesByChampion: Map<String, Int> = emptyMap(),
        nowMillis: Long = System.currentTimeMillis()
    ): ContestedPoolSummary = synchronized(lock) {
        latestSummary = recomputeSummaryLocked(
            catalog = catalog,
            trackedChampionIds = trackedChampionIds,
            ownCopiesByChampion = ownCopiesByChampion,
            nowMillis = nowMillis
        )
        latestSummary
    }

    /**
     * Explicitly finalizes an active scouting session (e.g. when the user releases Hold-to-Scout
     * or when Combat ends) so DeepBrainEngine can trigger post-scout pre-fetching.
     */
    fun finishScoutingSessionIfActive(nowMillis: Long): CaptureEvent.ScoutingSessionFinished? =
        synchronized(lock) {
            if (!inScoutingSession || scoutedCountInSession <= 0) {
                inScoutingSession = false
                scoutedCountInSession = 0
                return@synchronized null
            }
            val count = scoutedCountInSession
            inScoutingSession = false
            scoutedCountInSession = 0
            CaptureEvent.ScoutingSessionFinished(
                scoutedOpponentsCount = count,
                contestedSummary = latestSummary,
                timestampMillis = nowMillis
            )
        }

    fun currentSummary(): ContestedPoolSummary = synchronized(lock) { latestSummary }

    fun resetForNewMatch(preserveOwnName: Boolean = false) {
        synchronized(lock) {
            if (!preserveOwnName) {
                ownPlayerName = null
            }
            lastViewedPlayerName = null
            hasVisualBaseline = false
            lastHeaderHash = 0L
            lastLobbyHash = 0L
            inScoutingSession = false
            scoutedCountInSession = 0
            scoutedBoards.clear()
            lastScoutTimestampByKey.clear()
            latestSummary = ContestedPoolSummary()
        }
    }

    private fun recomputeSummaryLocked(
        catalog: List<ChampionEntity>,
        trackedChampionIds: Set<String>,
        ownCopiesByChampion: Map<String, Int>,
        nowMillis: Long
    ): ContestedPoolSummary {
        val copiesByChampion = linkedMapOf<String, Int>()
        for (board in scoutedBoards.values) {
            for ((champId, copies) in board.contestedCopiesByChampion) {
                if (copies > 0) {
                    copiesByChampion[champId] = (copiesByChampion[champId] ?: 0) + copies
                }
            }
        }

        val poolByChampId = catalog.associate { it.id to it.poolSize }
        val relevantChampionIds = LinkedHashSet<String>(copiesByChampion.keys.size + trackedChampionIds.size)
        relevantChampionIds.addAll(copiesByChampion.keys)
        relevantChampionIds.addAll(trackedChampionIds)

        val remainingPool = linkedMapOf<String, Int>()
        for (champId in relevantChampionIds) {
            val totalPool = poolByChampId[champId] ?: DEFAULT_FALLBACK_POOL_SIZE
            val opponentCopies = copiesByChampion[champId] ?: 0
            val ownCopies = (ownCopiesByChampion[champId] ?: 0).coerceAtLeast(0)
            remainingPool[champId] = (totalPool - opponentCopies - ownCopies).coerceAtLeast(0)
        }

        val totalContestedOpponents: Int
        val totalContestedCopies: Int
        if (trackedChampionIds.isNotEmpty()) {
            totalContestedOpponents = scoutedBoards.values.count { opponent ->
                opponent.contestedCopiesByChampion.any { (champId, copies) ->
                    copies > 0 && champId in trackedChampionIds
                }
            }
            totalContestedCopies = trackedChampionIds.sumOf { copiesByChampion[it] ?: 0 }
        } else {
            totalContestedOpponents = scoutedBoards.values.count { it.contestedCopiesByChampion.isNotEmpty() }
            totalContestedCopies = copiesByChampion.values.sum()
        }

        return ContestedPoolSummary(
            totalContestedOpponents = totalContestedOpponents,
            totalContestedCopies = totalContestedCopies,
            copiesByChampionId = copiesByChampion.toMap(),
            remainingPoolByChampionId = remainingPool.toMap(),
            scoutedBoards = scoutedBoards.toMap(),
            updatedAtMillis = nowMillis
        )
    }

    companion object {
        const val MAX_LOBBY_OPPONENTS: Int = 7
        const val DEFAULT_OPPONENT_RESCOUT_COOLDOWN_MS: Long = 2_000L
        private const val DEFAULT_FALLBACK_POOL_SIZE: Int = 10
    }
}
