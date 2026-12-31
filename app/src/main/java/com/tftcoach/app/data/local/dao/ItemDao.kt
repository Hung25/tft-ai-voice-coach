package com.tftcoach.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.tftcoach.app.data.local.entity.ItemEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ItemDao {

    @Query("SELECT * FROM items ORDER BY is_component DESC, name ASC")
    fun observeAll(): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items ORDER BY is_component DESC, name ASC")
    suspend fun getAll(): List<ItemEntity>

    @Query("SELECT * FROM items WHERE is_component = 1 ORDER BY name ASC")
    suspend fun getComponents(): List<ItemEntity>

    @Query("SELECT * FROM items WHERE is_component = 0 ORDER BY name ASC")
    suspend fun getCompletedItems(): List<ItemEntity>

    @Query("SELECT * FROM items WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ItemEntity?

    @Query("SELECT * FROM items WHERE LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun findByNameIgnoreCase(name: String): ItemEntity?

    @Query("SELECT COUNT(*) FROM items")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM items")
    fun observeCount(): Flow<Int>

    @Upsert
    suspend fun upsertAll(items: List<ItemEntity>)

    @Query("DELETE FROM items")
    suspend fun clearAll()
}
