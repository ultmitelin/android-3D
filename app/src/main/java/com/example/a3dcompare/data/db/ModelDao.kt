package com.example.a3dcompare.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ModelDao {

    @Query("SELECT * FROM models ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ModelEntity>>

    /** 搜索 + 分类过滤（category 传 null 表示全部；query 为空串表示不过滤）。 */
    @Query(
        """
        SELECT * FROM models
        WHERE (:category IS NULL OR category = :category)
          AND (:query = '' OR displayName LIKE '%' || :query || '%' OR tags LIKE '%' || :query || '%')
        ORDER BY createdAt DESC
        """
    )
    fun observeFiltered(query: String, category: String?): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): ModelEntity?

    @Query("SELECT * FROM models WHERE id = :id LIMIT 1")
    fun observeById(id: String): Flow<ModelEntity?>

    @Query("SELECT * FROM models WHERE lastOpenedAt IS NOT NULL ORDER BY lastOpenedAt DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models ORDER BY createdAt DESC LIMIT :limit")
    fun observeNewest(limit: Int): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models")
    suspend fun listAll(): List<ModelEntity>

    @Query("SELECT COUNT(*) FROM models")
    fun observeCount(): Flow<Int>

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM models")
    fun observeTotalBytes(): Flow<Long>

    @Query("SELECT DISTINCT category FROM models WHERE category != '' ORDER BY category")
    fun observeCategories(): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ModelEntity)

    @Update
    suspend fun update(entity: ModelEntity)

    @Query("UPDATE models SET lastOpenedAt = :timestamp WHERE id = :id")
    suspend fun markOpened(id: String, timestamp: Long)

    @Query("UPDATE models SET favorite = :favorite, updatedAt = :timestamp WHERE id = :id")
    suspend fun setFavorite(id: String, favorite: Boolean, timestamp: Long)

    @Query("UPDATE models SET category = :category, updatedAt = :timestamp WHERE id = :id")
    suspend fun setCategory(id: String, category: String, timestamp: Long)

    @Query("UPDATE models SET orientation = :orientation, updatedAt = :timestamp WHERE id = :id")
    suspend fun setOrientation(id: String, orientation: String?, timestamp: Long)

    @Query("DELETE FROM models WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM models")
    suspend fun deleteAll()
}
