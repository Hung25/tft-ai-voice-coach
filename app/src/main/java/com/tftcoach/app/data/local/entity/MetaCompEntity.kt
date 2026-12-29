package com.tftcoach.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.tftcoach.app.data.local.model.CompTier

/**
 * Table 3: Patch meta compositions with core units, Best-in-Slot items, and roll levels.
 */
@Entity(
    tableName = "meta_comps",
    indices = [
        Index(value = ["patch_version", "tier", "avg_placement"]),
        Index(value = ["comp_name"])
    ]
)
data class MetaCompEntity(
    @PrimaryKey
    @ColumnInfo(name = "comp_id")
    val compId: String,

    @ColumnInfo(name = "patch_version")
    val patchVersion: String,

    @ColumnInfo(name = "comp_name")
    val compName: String,

    @ColumnInfo(name = "tier")
    val tier: CompTier,

    @ColumnInfo(name = "core_champions_json")
    val coreChampions: List<String>,

    @ColumnInfo(name = "bis_items_json")
    val bisItems: Map<String, List<String>>,

    @ColumnInfo(name = "roll_level")
    val rollLevel: Int,

    @ColumnInfo(name = "avg_placement")
    val avgPlacement: Double
) {
    fun validateForWrite() {
        require(compId.isNotBlank()) { "MetaComp comp_id must not be blank" }
        require(patchVersion.isNotBlank()) { "MetaComp patch_version must not be blank" }
        require(compName.isNotBlank()) { "MetaComp comp_name must not be blank" }
        require(coreChampions.isNotEmpty()) { "MetaComp '$compId' must define at least one core champion" }
        require(rollLevel in 4..10) { "MetaComp roll_level must be in 4..10, got $rollLevel" }
        require(avgPlacement in 1.0..8.0) { "MetaComp avg_placement must be in 1.0..8.0, got $avgPlacement" }
    }
}
