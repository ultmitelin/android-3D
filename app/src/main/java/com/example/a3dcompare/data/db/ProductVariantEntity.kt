package com.example.a3dcompare.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 商品 SKU 表。
 *
 * 归属关系用外键 + `ON DELETE CASCADE` 表达：删除商品时 SKU 自动清理，
 * 但**不会**反向影响模型库。
 */
@Entity(
    tableName = "product_variants",
    foreignKeys = [
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["productId"]),
        // 同一商品下平台 SKU ID 唯一；NULL 不受唯一约束（手工录入的 SKU 无平台 ID）
        Index(value = ["productId", "externalSkuId"], unique = true)
    ]
)
data class ProductVariantEntity(
    @PrimaryKey val id: String,
    val productId: String,
    val externalSkuId: String?,
    /** 规格属性，JSON 对象文本（如 {"颜色":"曜石黑","尺寸":"M"}），见 `ProductAttributes` */
    val attributes: String,
    /** 最小货币单位（分）；null 表示沿用商品价 */
    val priceMinor: Long?,
    /** StockStatus 枚举名 */
    val stockStatus: String,
    val createdAt: Long,
    val updatedAt: Long
)
