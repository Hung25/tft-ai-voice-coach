package com.tftcoach.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.tftcoach.app.data.local.entity.MetaCompEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MetaCompDao {

    @Query(
        """
        SELECT * FROM meta_comps
        WHERE patch_version = :patchVersion
        ORDER BY
            CASE tier
                WHEN 'S' THEN 0
                WHEN 'A' THEN 1
                ELSE 2
            END ASC,
            avg_placement ASC
        """
    )
    fun observeByPatch(patchVersion: String): Flow<List<MetaCompEntity>>

    @Query(
        """
        SELECT * FROM meta_comps
        ORDER BY
            patch_version DESC,
            CASE tier
                WHEN 'S' THEN 0
                WHEN 'A' THEN 1
                ELSE 2
            END ASC,
            avg_placement ASC
        """
    )
    fun observeAll(): Flow<List<MetaCompEntity>>

    @Query(
        """
        SELECT * FROM meta_comps
        WHERE patch_version = :patchVersion
        ORDER BY
            CASE tier
                WHEN 'S' THEN 0
                WHEN 'A' THEN 1
                ELSE 2
            END ASC,
            avg_placement ASC
        LIMIT :limit
        """
    )
    suspend fun getTopCompsByPatch(patchVersion: String, limit: Int = 10): List<MetaCompEntity>

    @Query("SELECT * FROM meta_comps WHERE comp_id = :compId LIMIT 1")
    suspend fun getById(compId: String): MetaCompEntity?

    @Query("SELECT patch_version FROM meta_comps ORDER BY patch_version DESC LIMIT 1")
    suspend fun getLatestPatchVersion(): String?

    @Query("SELECT COUNT(*) FROM meta_comps")
    suspend fun count(): Int

    @Upsert
    suspend fun upsertAll(comps: List<MetaCompEntity>)

    @Query("DELETE FROM meta_comps WHERE patch_version = :patchVersion")
    suspend fun deleteByPatch(patchVersion: String)

    @Query("DELETE FROM meta_comps")
    suspend fun clearAll()
}
