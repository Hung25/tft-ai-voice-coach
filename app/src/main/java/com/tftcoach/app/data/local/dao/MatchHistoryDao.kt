package com.tftcoach.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.tftcoach.app.data.local.entity.MatchHistoryEntity
import com.tftcoach.app.data.local.entity.RoundSnapshotEntity
import com.tftcoach.app.data.local.model.MatchWithSnapshots
import kotlinx.coroutines.flow.Flow

@Dao
interface MatchHistoryDao {

    @Query("SELECT * FROM match_history ORDER BY timestamp DESC")
    fun observeAllMatches(): Flow<List<MatchHistoryEntity>>

    @Transaction
    @Query("SELECT * FROM match_history ORDER BY timestamp DESC")
    fun observeAllMatchesWithSnapshots(): Flow<List<MatchWithSnapshots>>

    @Query("SELECT * FROM match_history WHERE match_id = :matchId LIMIT 1")
    suspend fun getMatchById(matchId: String): MatchHistoryEntity?

    @Transaction
    @Query("SELECT * FROM match_history WHERE match_id = :matchId LIMIT 1")
    suspend fun getMatchWithSnapshots(matchId: String): MatchWithSnapshots?

    @Query(
        """
        SELECT * FROM match_history
        WHERE is_analyzed = 0 AND final_placement BETWEEN 5 AND 8
        ORDER BY timestamp DESC
        LIMIT :limit
        """
    )
    suspend fun getUnanalyzedLosses(limit: Int = 5): List<MatchHistoryEntity>

    @Query("SELECT COUNT(*) FROM match_history WHERE is_analyzed = 0 AND final_placement BETWEEN 5 AND 8")
    fun observeUnanalyzedLossCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM match_history")
    suspend fun count(): Int

    @Upsert
    suspend fun upsertMatch(match: MatchHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSnapshotsInternal(snapshots: List<RoundSnapshotEntity>): List<Long>

    @Query(
        """
        UPDATE match_history
        SET final_placement = :finalPlacement, comp_played = :compPlayed
        WHERE match_id = :matchId
        """
    )
    suspend fun updateMatchCompletion(matchId: String, finalPlacement: Int, compPlayed: String): Int

    @Query("UPDATE match_history SET is_analyzed = 1 WHERE match_id = :matchId")
    suspend fun markMatchAnalyzed(matchId: String): Int

    @Query("DELETE FROM match_history WHERE match_id = :matchId")
    suspend fun deleteMatchById(matchId: String): Int

    @Query(
        """
        DELETE FROM match_history
        WHERE match_id NOT IN (
            SELECT match_id FROM match_history
            ORDER BY timestamp DESC
            LIMIT :keepLatestCount
        )
        """
    )
    suspend fun pruneOldMatches(keepLatestCount: Int): Int

    /**
     * Atomically inserts a match header and its child round snapshots, verifying foreign key
     * alignment so orphan snapshots can never be written.
     */
    @Transaction
    suspend fun insertMatchWithSnapshots(
        match: MatchHistoryEntity,
        snapshots: List<RoundSnapshotEntity>
    ): List<Long> {
        match.validateForWrite()
        snapshots.forEach { snapshot ->
            snapshot.validateForWrite()
            require(snapshot.matchId == match.matchId) {
                "Snapshot match_id '${snapshot.matchId}' does not match parent match_id '${match.matchId}'"
            }
        }
        upsertMatch(match)
        return if (snapshots.isNotEmpty()) {
            insertSnapshotsInternal(snapshots)
        } else {
            emptyList()
        }
    }

    /**
     * Atomically records match completion (placement 1..8, final comp) and optional final snapshot.
     */
    @Transaction
    suspend fun finalizeMatch(
        matchId: String,
        finalPlacement: Int,
        compPlayed: String,
        finalSnapshot: RoundSnapshotEntity? = null
    ) {
        require(matchId.isNotBlank()) { "matchId must not be blank" }
        require(finalPlacement in 1..8) { "finalPlacement must be in 1..8, got $finalPlacement" }

        val existing = getMatchById(matchId)
            ?: throw IllegalStateException("Cannot finalize missing match '$matchId'")

        val resolvedComp = compPlayed.trim().ifEmpty { existing.compPlayed }
        updateMatchCompletion(matchId, finalPlacement, resolvedComp)

        if (finalSnapshot != null) {
            finalSnapshot.validateForWrite()
            require(finalSnapshot.matchId == matchId) {
                "Final snapshot match_id '${finalSnapshot.matchId}' does not match '$matchId'"
            }
            insertSnapshotsInternal(listOf(finalSnapshot))
        }
    }
}
