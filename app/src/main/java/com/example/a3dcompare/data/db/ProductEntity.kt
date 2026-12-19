package com.example.a3dcompare.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 商品表（Commerce 业务的主体）。
 *
 * 与 [ModelEntity] 的关系：**没有** 外键——一个商品可以关联 0..n 个模型，
 * 关联关系单独放在 [ProductModelRelationEntity] 里，这样删除商品不会波及模型库。
 *
 * 价格一律以「最小货币单位」存整数（人民币即「分」），避免 Double 累加误差；
 * 展示时由 `CommerceRules.priceText` 转成 `¥1,299.00`。
 */
@Entity(
    tableName = "products",
    indices = [
        // 同一平台下外部商品 ID 唯一：用于「同一商品重复抓取」的幂等判断。
        // SQLite 的唯一索引允许多个 NULL，因此手工创建（无外部 ID）的商品不受限制。
        Index(value = ["platform", "externalProductId"], unique = true),
        Index(value = ["brand"]),
        Index(value = ["createdAt"]),
        Index(value = ["updatedAt"])
    ]
)
data class ProductEntity(
    @PrimaryKey val id: String,
    /** CommercePlatform 枚举名（taobao / jd / pinduoduo …） */
    val platform: String,
    /** 平台侧商品 ID；手工录入时为 null */
    val externalProductId: String?,
    val title: String,
    val brand: String?,
    val description: String?,
    /** 最小货币单位（人民币为「分」）；未知价格时为 null */
    val priceMinor: Long?,
    /** ISO 4217 代码，默认 CNY */
    val currency: String,
    val purchaseUrl: String?,
    /** 逗号分隔的标签，搜索时一起参与 LIKE 匹配 */
    val tags: String,
    val createdAt: Long,
    val updatedAt: Long,
    /**
     * 商品类别 ID（v4 新增，见 `CategoryRegistry`）。
     *
     * null = 未分类。v3 及以前的老商品迁移后自然是 null，不需要任何回填，
     * 因此「升级不修改用户已有数据」在存储层就是成立的。
     */
    val category: String? = null
)
