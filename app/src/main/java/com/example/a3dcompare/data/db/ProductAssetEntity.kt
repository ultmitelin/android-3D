package com.example.a3dcompare.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 商品素材表：主图 / 详情图 / 视频 / 平台提供的 3D 资源等。
 *
 * [assetUrl]（远端）与 [localPath]（本地缓存/内置）至少有一个，由仓库层校验。
 * 注意：**本地 3D 模型不走这张表**，模型与商品的绑定关系在
 * [ProductModelRelationEntity]，避免同一份模型文件被复制成多份。
 */
@Entity(
    tableName = "product_assets",
    foreignKeys = [
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.CASCADE
        ),
        // SKU 被删除时素材保留在商品级（variantId 置空），不要连坐删图
        ForeignKey(
            entity = ProductVariantEntity::class,
            parentColumns = ["id"],
            childColumns = ["variantId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["productId"]),
        Index(value = ["variantId"])
    ]
)
data class ProductAssetEntity(
    @PrimaryKey val id: String,
    val productId: String,
    /** 归属到具体 SKU；null 表示商品级素材 */
    val variantId: String?,
    /** ProductAssetType 枚举名 */
    val assetType: String,
    val assetUrl: String?,
    val localPath: String?,
    /** 素材授权说明（平台协议 / CC BY / 自有） */
    val license: String?,
    /** 素材来源（平台名、抓取任务 ID、用户上传等） */
    val source: String?,
    val createdAt: Long
)
