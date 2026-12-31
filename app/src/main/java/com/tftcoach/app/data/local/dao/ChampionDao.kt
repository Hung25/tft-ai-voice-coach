package com.tftcoach.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.tftcoach.app.data.local.entity.ChampionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ChampionDao {

    @Query("SELECT * FROM champions ORDER BY cost ASC, name ASC")
    fun observeAll(): Flow<List<ChampionEntity>>

    @Query("SELECT * FROM champions ORDER BY cost ASC, name ASC")
    suspend fun getAll(): List<ChampionEntity>

    @Query("SELECT * FROM champions WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ChampionEntity?

    @Query("SELECT * FROM champions WHERE LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun findByNameIgnoreCase(name: String): ChampionEntity?

    @Query("SELECT * FROM champions WHERE cost = :cost ORDER BY name ASC")
    suspend fun getByCost(cost: Int): List<ChampionEntity>

    @Query("SELECT * FROM champions WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<ChampionEntity>

    @Query("SELECT COUNT(*) FROM champions")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM champions")
    fun observeCount(): Flow<Int>

    @Upsert
    suspend fun upsertAll(champions: List<ChampionEntity>)

    @Query("DELETE FROM champions")
    suspend fun clearAll()
}
