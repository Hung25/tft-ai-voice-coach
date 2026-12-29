package com.tftcoach.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.tftcoach.app.data.local.entity.RoundSnapshotEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface RoundSnapshotDao {

    @Query("SELECT * FROM round_snapshots WHERE match_id = :matchId ORDER BY snapshot_id ASC")
    fun observeByMatchId(matchId: String): Flow<List<RoundSnapshotEntity>>

    @Query("SELECT * FROM round_snapshots WHERE match_id = :matchId ORDER BY snapshot_id ASC")
    suspend fun getByMatchId(matchId: String): List<RoundSnapshotEntity>

    @Query("SELECT * FROM round_snapshots WHERE match_id = :matchId ORDER BY snapshot_id DESC LIMIT 1")
    suspend fun getLatestForMatch(matchId: String): RoundSnapshotEntity?

    @Query("SELECT * FROM round_snapshots WHERE match_id = :matchId AND stage = :stage ORDER BY snapshot_id DESC LIMIT 1")
    suspend fun getByMatchAndStage(matchId: String, stage: String): RoundSnapshotEntity?

    @Query("SELECT COUNT(*) FROM round_snapshots WHERE match_id = :matchId")
    suspend fun countForMatch(matchId: String): Int

    @Query("SELECT COUNT(*) FROM round_snapshots")
    suspend fun countAll(): Int

    @Query("SELECT EXISTS(SELECT 1 FROM match_history WHERE match_id = :matchId)")
    suspend fun parentMatchExists(matchId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSnapshot(snapshot: RoundSnapshotEntity): Long

    /**
     * Validates snapshot fields and parent match existence inside a transaction before inserting,
     * complementing SQLite's FOREIGN KEY constraint with a clear domain error.
     */
    @Transaction
    suspend fun insertSnapshotVerified(snapshot: RoundSnapshotEntity): Long {
        snapshot.validateForWrite()
        if (!parentMatchExists(snapshot.matchId)) {
            throw IllegalStateException(
                "Cannot insert RoundSnapshot: parent match '${snapshot.matchId}' does not exist"
            )
        }
        return insertSnapshot(snapshot)
    }
}
