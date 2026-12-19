package com.example.a3dcompare.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 商品标准参数表（v4 新增）。
 *
 * 只存**用户明确填写**的标准参数，从不自动从 SKU 原始属性回填：
 *  · [rawValue] 是用户输入的原文（如 `0.21 kg`），永远保留，用于追溯；
 *  · [numericValue] / [unit] 是标准化结果的缓存（标准单位下的数值），
 *    方便以后做区间筛选或排序，读不到也不影响比较（比较时会重新解析 [rawValue]）。
 *
 * 唯一索引 `(productId, parameterId)` 表示「一个商品的同一个标准参数只有一条取值」，
 * 从存储层杜绝重复，映射冲突只能在**原始属性**层面发生。
 */
@Entity(
    tableName = "product_parameters",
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
        Index(value = ["productId", "parameterId"], unique = true)
    ]
)
data class ProductParameterEntity(
    @PrimaryKey val id: String,
    val productId: String,
    /** 标准参数 ID（如 `weight`），对应 CategoryDefinition 里的定义。 */
    val parameterId: String,
    /** 用户输入的原文，永不改写。 */
    val rawValue: String,
    /** 标准化后的数值（标准单位下）；非数值参数或未标准化时为 null。 */
    val numericValue: Double?,
    /** 标准化后的单位符号（如 `g` / `mm`）；无单位时为 null。 */
    val unit: String?,
    val createdAt: Long,
    val updatedAt: Long
)
