package com.tftcoach.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Table 1: TFT Champion metadata synchronized from patch JSON (no images bundled in APK).
 */
@Entity(
    tableName = "champions",
    indices = [
        Index(value = ["name"]),
        Index(value = ["cost"])
    ]
)
data class ChampionEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "name")
    val name: String,

    @ColumnInfo(name = "cost")
    val cost: Int,

    @ColumnInfo(name = "traits_json")
    val traits: List<String>,

    @ColumnInfo(name = "skill_desc")
    val skillDesc: String,

    @ColumnInfo(name = "mana_start")
    val manaStart: Int,

    @ColumnInfo(name = "mana_max")
    val manaMax: Int,

    @ColumnInfo(name = "pool_size")
    val poolSize: Int
) {
    fun validateForWrite() {
        require(id.isNotBlank()) { "Champion id must not be blank" }
        require(name.isNotBlank()) { "Champion name must not be blank" }
        require(cost in 1..6) { "Champion cost must be in 1..6, got $cost" }
        require(manaStart >= 0 && manaMax >= 0) { "Mana values must be non-negative" }
        require(poolSize > 0) { "Champion pool_size must be positive, got $poolSize" }
    }

    companion object {
        /**
         * Standard modern TFT bag sizes by champion cost tier.
         */
        fun defaultPoolSizeForCost(cost: Int): Int = when (cost) {
            1 -> 30
            2 -> 25
            3 -> 18
            4 -> 10
            5 -> 9
            else -> 9
        }
    }
}
