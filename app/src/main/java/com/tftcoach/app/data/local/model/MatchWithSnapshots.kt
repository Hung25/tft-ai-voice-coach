package com.tftcoach.app.data.local.model

import androidx.room.Embedded
import androidx.room.Relation
import com.tftcoach.app.data.local.entity.MatchHistoryEntity
import com.tftcoach.app.data.local.entity.RoundSnapshotEntity

/**
 * Relational projection joining a match record with all of its round snapshots.
 * Always queried inside a Room [@Transaction] to guarantee snapshot isolation.
 */
data class MatchWithSnapshots(
    @Embedded
    val match: MatchHistoryEntity,

    @Relation(
        parentColumn = "match_id",
        entityColumn = "match_id"
    )
    val snapshots: List<RoundSnapshotEntity>
) {
    /**
     * Returns snapshots ordered chronologically by TFT stage (e.g. 2-1 -> 3-2 -> 4-2),
     * breaking ties by insertion auto-increment ID.
     */
    fun orderedSnapshots(): List<RoundSnapshotEntity> =
        snapshots.sortedWith(
            compareBy<RoundSnapshotEntity> { StageOrder.parseSortKey(it.stage) }
                .thenBy { it.snapshotId }
        )
}
