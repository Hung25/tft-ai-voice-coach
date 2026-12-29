package com.tftcoach.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.data.local.entity.ItemEntity
import com.tftcoach.app.data.local.entity.MetaCompEntity

/**
 * Coordinates atomic multi-table patch synchronization so Room DB is never left half-updated
 * if network sync or validation fails mid-operation.
 */
@Dao
interface TftMetaTransactionDao {

    @Query("DELETE FROM champions")
    suspend fun clearChampions()

    @Query("DELETE FROM items")
    suspend fun clearItems()

    @Query("DELETE FROM meta_comps WHERE patch_version = :patchVersion")
    suspend fun clearMetaCompsForPatch(patchVersion: String)

    @Upsert
    suspend fun upsertChampions(champions: List<ChampionEntity>)

    @Upsert
    suspend fun upsertItems(items: List<ItemEntity>)

    @Upsert
    suspend fun upsertMetaComps(metaComps: List<MetaCompEntity>)

    @Transaction
    suspend fun replacePatchMetaData(
        patchVersion: String,
        champions: List<ChampionEntity>,
        items: List<ItemEntity>,
        metaComps: List<MetaCompEntity>
    ) {
        require(patchVersion.isNotBlank()) { "patchVersion must not be blank" }
        require(champions.isNotEmpty()) { "Patch sync must include at least one champion" }
        require(items.isNotEmpty()) { "Patch sync must include at least one item" }

        champions.forEach { it.validateForWrite() }
        items.forEach { it.validateForWrite() }
        metaComps.forEach { comp ->
            comp.validateForWrite()
            require(comp.patchVersion == patchVersion) {
                "MetaComp '${comp.compId}' patch '${comp.patchVersion}' does not match target patch '$patchVersion'"
            }
        }

        clearChampions()
        clearItems()
        clearMetaCompsForPatch(patchVersion)

        upsertChampions(champions)
        upsertItems(items)
        if (metaComps.isNotEmpty()) {
            upsertMetaComps(metaComps)
        }
    }
}
