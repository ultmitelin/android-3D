package com.example.a3dcompare.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase

/**
 * 只包含 **v3 结构** 的历史数据库，用于在设备上复现「商品参数标准化」升级前的真实库。
 *
 * 为什么要把商品四张表原样复制一份而不是复用现有实体：
 *  · v4 给 `products` 加了 `category` 列，直接复用会让 Room 生成 v4 结构，
 *    `room_master_table.identity_hash` 与线上 v3 对不上，迁移测试就失去意义；
 *  · 外键必须指向这里的 legacy 实体，否则生成的 DDL 与外键名不同，同样会导致 hash 不一致。
 *
 * 这份代码只在测试里使用，生产代码不依赖它；一旦 v5 再改表结构，
 * 这里需要同步新增一份 `LegacyV4Database`。
 */
@Database(
    entities = [
        ModelEntity::class,
        LegacyV3ProductEntity::class,
        LegacyV3ProductVariantEntity::class,
        LegacyV3ProductAssetEntity::class,
        LegacyV3ProductModelRelationEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class LegacyV3Database : RoomDatabase() {

    abstract fun commerceDao(): LegacyV3CommerceDao

    /** 直接复用生产环境的 [ModelDao]（v3 与 v4 的 models 表结构一致）。 */
    abstract fun modelDao(): ModelDao
}

/** v3 的 `products`：**没有** `category` 列。 */
@Entity(
    tableName = "products",
    indices = [
        Index(value = ["platform", "externalProductId"], unique = true),
        Index(value = ["brand"]),
        Index(value = ["createdAt"]),
        Index(value = ["updatedAt"])
    ]
)
data class LegacyV3ProductEntity(
    @PrimaryKey val id: String,
    val platform: String,
    val externalProductId: String?,
    val title: String,
    val brand: String?,
    val description: String?,
    val priceMinor: Long?,
    val currency: String,
    val purchaseUrl: String?,
    val tags: String,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(
    tableName = "product_variants",
    foreignKeys = [
        ForeignKey(
            entity = LegacyV3ProductEntity::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["productId"]),
        Index(value = ["productId", "externalSkuId"], unique = true)
    ]
)
data class LegacyV3ProductVariantEntity(
    @PrimaryKey val id: String,
    val productId: String,
    val externalSkuId: String?,
    val attributes: String,
    val priceMinor: Long?,
    val stockStatus: String,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(
    tableName = "product_assets",
    foreignKeys = [
        ForeignKey(
            entity = LegacyV3ProductEntity::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = LegacyV3ProductVariantEntity::class,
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
data class LegacyV3ProductAssetEntity(
    @PrimaryKey val id: String,
    val productId: String,
    val variantId: String?,
    val assetType: String,
    val assetUrl: String?,
    val localPath: String?,
    val license: String?,
    val source: String?,
    val createdAt: Long
)

@Entity(
    tableName = "product_model_relations",
    foreignKeys = [
        ForeignKey(
            entity = LegacyV3ProductEntity::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = ModelEntity::class,
            parentColumns = ["id"],
            childColumns = ["modelId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["productId"]),
        Index(value = ["modelId"]),
        Index(value = ["productId", "modelId", "variantId"], unique = true)
    ]
)
data class LegacyV3ProductModelRelationEntity(
    @PrimaryKey val id: String,
    val productId: String,
    val modelId: String,
    val variantId: String,
    val isPrimary: Boolean,
    val createdAt: Long
)

/** 只够写入/读取 v3 数据的极简 DAO，用于准备迁移前的数据库状态。 */
@Dao
interface LegacyV3CommerceDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertProduct(entity: LegacyV3ProductEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertVariant(entity: LegacyV3ProductVariantEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAsset(entity: LegacyV3ProductAssetEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRelation(entity: LegacyV3ProductModelRelationEntity)

    @Query("SELECT * FROM products WHERE id = :id LIMIT 1")
    suspend fun findProduct(id: String): LegacyV3ProductEntity?
}
