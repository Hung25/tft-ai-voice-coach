package com.tftcoach.app.data.remote.sync

import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.data.local.entity.ItemEntity
import com.tftcoach.app.data.local.entity.MetaCompEntity
import com.tftcoach.app.data.local.model.CompTier
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Remote JSON schema for `tft_patch_data.json` hosted on CommunityDragon / GitHub Raw.
 * Image assets are intentionally excluded so APK and disk footprint stay ultra-lightweight.
 */
@Serializable
data class TftPatchPayload(
    @SerialName("patch_version")
    val patchVersion: String,
    @SerialName("champions")
    val champions: List<ChampionDto> = emptyList(),
    @SerialName("items")
    val items: List<ItemDto> = emptyList(),
    @SerialName("meta_comps")
    val metaComps: List<MetaCompDto> = emptyList()
)

@Serializable
data class ChampionDto(
    @SerialName("id")
    val id: String,
    @SerialName("name")
    val name: String,
    @SerialName("cost")
    val cost: Int,
    @SerialName("traits")
    val traits: List<String> = emptyList(),
    @SerialName("skill_desc")
    val skillDesc: String = "",
    @SerialName("mana_start")
    val manaStart: Int = 0,
    @SerialName("mana_max")
    val manaMax: Int = 0,
    @SerialName("pool_size")
    val poolSize: Int? = null
) {
    fun toEntity(): ChampionEntity {
        val safeCost = cost.coerceIn(1, 6)
        val resolvedPool = poolSize?.takeIf { it > 0 } ?: ChampionEntity.defaultPoolSizeForCost(safeCost)
        return ChampionEntity(
            id = id.trim(),
            name = name.trim(),
            cost = safeCost,
            traits = traits.map { it.trim() }.filter { it.isNotEmpty() },
            skillDesc = skillDesc.trim(),
            manaStart = manaStart.coerceAtLeast(0),
            manaMax = manaMax.coerceAtLeast(0),
            poolSize = resolvedPool
        )
    }
}

@Serializable
data class ItemDto(
    @SerialName("id")
    val id: String,
    @SerialName("name")
    val name: String,
    @SerialName("recipe")
    val recipe: List<String> = emptyList(),
    @SerialName("stats_desc")
    val statsDesc: String = "",
    @SerialName("is_component")
    val isComponent: Boolean = false
) {
    fun toEntity(): ItemEntity = ItemEntity(
        id = id.trim(),
        name = name.trim(),
        recipe = if (isComponent) emptyList() else recipe.map { it.trim() }.filter { it.isNotEmpty() },
        statsDesc = statsDesc.trim(),
        isComponent = isComponent
    )
}

@Serializable
data class MetaCompDto(
    @SerialName("comp_id")
    val compId: String,
    @SerialName("comp_name")
    val compName: String,
    @SerialName("tier")
    val tier: String = "B",
    @SerialName("core_champions")
    val coreChampions: List<String> = emptyList(),
    @SerialName("bis_items")
    val bisItems: Map<String, List<String>> = emptyMap(),
    @SerialName("roll_level")
    val rollLevel: Int = 8,
    @SerialName("avg_placement")
    val avgPlacement: Double = 4.5
) {
    fun toEntity(patchVersion: String): MetaCompEntity = MetaCompEntity(
        compId = compId.trim(),
        patchVersion = patchVersion.trim(),
        compName = compName.trim(),
        tier = CompTier.fromString(tier),
        coreChampions = coreChampions.map { it.trim() }.filter { it.isNotEmpty() },
        bisItems = bisItems.mapKeys { it.key.trim() }
            .mapValues { entry -> entry.value.map { it.trim() }.filter { it.isNotEmpty() } }
            .filterKeys { it.isNotEmpty() },
        rollLevel = rollLevel.coerceIn(4, 10),
        avgPlacement = avgPlacement.coerceIn(1.0, 8.0)
    )
}
