package com.tftcoach.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.tftcoach.app.data.local.model.BenchUnitSnapshot
import com.tftcoach.app.data.local.model.BoardUnitSnapshot

/**
 * Table 5: Per-round game state snapshots linked strictly to [MatchHistoryEntity].
 * ForeignKey with ON DELETE CASCADE guarantees zero orphan snapshots.
 */
@Entity(
    tableName = "round_snapshots",
    foreignKeys = [
        ForeignKey(
            entity = MatchHistoryEntity::class,
            parentColumns = ["match_id"],
            childColumns = ["match_id"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["match_id"]),
        Index(value = ["match_id", "stage"])
    ]
)
data class RoundSnapshotEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "snapshot_id")
    val snapshotId: Long = 0L,

    @ColumnInfo(name = "match_id")
    val matchId: String,

    @ColumnInfo(name = "stage")
    val stage: String,

    @ColumnInfo(name = "gold")
    val gold: Int,

    @ColumnInfo(name = "level")
    val level: Int,

    @ColumnInfo(name = "hp")
    val hp: Int,

    @ColumnInfo(name = "board_json")
    val board: List<BoardUnitSnapshot>,

    @ColumnInfo(name = "bench_json")
    val bench: List<BenchUnitSnapshot>,

    @ColumnInfo(name = "items_json")
    val items: List<String>,

    @ColumnInfo(name = "contested_count")
    val contestedCount: Int = 0
) {
    fun validateForWrite() {
        require(matchId.isNotBlank()) { "RoundSnapshot match_id must not be blank" }
        require(stage.isNotBlank()) { "RoundSnapshot stage must not be blank" }
        require(gold >= 0) { "RoundSnapshot gold must be non-negative, got $gold" }
        require(level in 1..11) { "RoundSnapshot level must be in 1..11, got $level" }
        require(hp in 0..150) { "RoundSnapshot hp must be in 0..150, got $hp" }
        require(contestedCount >= 0) { "RoundSnapshot contested_count must be non-negative, got $contestedCount" }
    }
}
