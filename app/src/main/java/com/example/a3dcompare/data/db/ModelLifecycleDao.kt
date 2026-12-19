package com.example.a3dcompare.data.db

import androidx.room.Dao
import androidx.room.Query

/**
 * 模型生命周期相关的跨表查询。
 *
 * 为什么单独一个 DAO：
 *  · `ModelDao` 只应关心 models 表自身的增删改查；
 *  · 但「能不能删这个模型」的判据在 `product_model_relations` 里（商品侧的表），
 *    把它写成**单条 SQL** 才能让判断与删除在 SQLite 内部原子完成 —— 这也是本设计
 *    不需要新事务框架就避免「先删文件再发现还有引用」的关键。
 */
@Dao
interface ModelLifecycleDao {

    /** 当前仍指向该模型的关联行数量（商品级 + SKU 级都算）。 */
    @Query("SELECT COUNT(*) FROM product_model_relations WHERE modelId = :modelId")
    suspend fun countReferences(modelId: String): Int

    /**
     * 原子删除：仅当没有任何商品 / SKU 引用该模型时才删除记录。
     *
     * @return 受影响行数：1 = 已删除；0 = 仍有引用（或记录已不存在），调用方**不得**删除文件。
     */
    @Query(
        """
        DELETE FROM models
        WHERE id = :id
          AND NOT EXISTS (
                SELECT 1 FROM product_model_relations WHERE modelId = :id
          )
        """
    )
    suspend fun deleteIfUnreferenced(id: String): Int
}
