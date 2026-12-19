package com.example.a3dcompare.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 商品 ↔ 模型 的多对多关联表。
 *
 * 设计要点：
 *  · 多对多：一个商品可关联多个模型（主图模型 / 多角度模型），一个模型也可被多个商品复用；
 *  · 可选落到 SKU：不同颜色/配置的 SKU 可以各自绑定自己的模型；
 *  · 只存关联，不碰文件：删除商品或解除关联只删这一行，模型记录与
 *    `filesDir/models/` 下的二进制由 ModelRepository 独占管理，永远不会被这里误删。
 *
 * [variantId] 用空串而不是 NULL 表示「商品级关联」：SQLite 的唯一索引把 NULL 视为互不相等，
 * 用 NULL 去重会失效（同一商品可以重复插入同一条商品级关联）。哨兵值见
 * `CommerceDefaults.PRODUCT_LEVEL_SCOPE`。
 */
@Entity(
    tableName = "product_model_relations",
    foreignKeys = [
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.CASCADE
        ),
        // 模型被删除时自动清理关联行；反过来删商品不会动 models 表
        ForeignKey(
            entity = ModelEntity::class,
            parentColumns = ["id"],
            childColumns = ["modelId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["productId"]),
        // 「一个模型被哪些商品引用」是高频反查
        Index(value = ["modelId"]),
        Index(value = ["productId", "modelId", "variantId"], unique = true)
    ]
)
data class ProductModelRelationEntity(
    @PrimaryKey val id: String,
    val productId: String,
    val modelId: String,
    /** 空串 = 商品级关联；非空 = 该 SKU 专属模型 */
    val variantId: String,
    /** 是否为该商品的主展示模型（对比页默认取它） */
    val isPrimary: Boolean,
    val createdAt: Long
)
