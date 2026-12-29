package com.tftcoach.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Table 2: TFT Item & Component definitions and crafting recipes.
 */
@Entity(
    tableName = "items",
    indices = [
        Index(value = ["name"]),
        Index(value = ["is_component"])
    ]
)
data class ItemEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "name")
    val name: String,

    @ColumnInfo(name = "recipe_json")
    val recipe: List<String>,

    @ColumnInfo(name = "stats_desc")
    val statsDesc: String,

    @ColumnInfo(name = "is_component")
    val isComponent: Boolean
) {
    fun validateForWrite() {
        require(id.isNotBlank()) { "Item id must not be blank" }
        require(name.isNotBlank()) { "Item name must not be blank" }
        if (isComponent) {
            require(recipe.isEmpty()) { "Base component item '$id' must have an empty recipe" }
        }
    }
}
