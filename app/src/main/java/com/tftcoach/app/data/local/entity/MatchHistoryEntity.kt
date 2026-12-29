package com.tftcoach.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.tftcoach.app.data.local.model.RankTier

/**
 * Table 4: Player TFT match history used for tracking results and triggering post-game reflection.
 * [finalPlacement] is 0 while a match is still in progress, or 1..8 once completed.
 */
@Entity(
    tableName = "match_history",
    indices = [
        Index(value = ["timestamp"]),
        Index(value = ["is_analyzed", "final_placement"]),
        Index(value = ["patch_version"])
    ]
)
data class MatchHistoryEntity(
    @PrimaryKey
    @ColumnInfo(name = "match_id")
    val matchId: String,

    @ColumnInfo(name = "timestamp")
    val timestamp: Long,

    @ColumnInfo(name = "patch_version")
    val patchVersion: String,

    @ColumnInfo(name = "user_rank")
    val userRank: RankTier,

    @ColumnInfo(name = "final_placement")
    val finalPlacement: Int,

    @ColumnInfo(name = "comp_played")
    val compPlayed: String,

    @ColumnInfo(name = "is_analyzed")
    val isAnalyzed: Boolean = false
) {
    val isLossEligibleForReflection: Boolean
        get() = finalPlacement in 5..8 && !isAnalyzed

    fun validateForWrite() {
        require(matchId.isNotBlank()) { "Match match_id must not be blank" }
        require(timestamp > 0L) { "Match timestamp must be positive" }
        require(patchVersion.isNotBlank()) { "Match patch_version must not be blank" }
        require(finalPlacement in 0..8) { "Match final_placement must be 0 (ongoing) or 1..8, got $finalPlacement" }
    }
}
