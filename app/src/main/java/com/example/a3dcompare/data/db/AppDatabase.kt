package com.example.a3dcompare.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 应用数据库。
 *
 * 版本历史：
 *  · v1：模型元数据（名称 / 文件 / 大小 / 来源 / 分类 / 标签 / 时间 / 收藏）
 *  · v2：新增 orientation —— 承载原始网页引擎 PRESET 中的朝向修正值
 *        （部分第三方生成模型如 Tripo 需要额外 90° 偏航）。
 *  · v3：新增 Commerce 商品业务四张表（products / product_variants /
 *        product_assets / product_model_relations）。**只加表，不改 models**。
 *  · v4：商品参数标准化 —— `products` 新增 `category` 列（可空，null = 未分类），
 *        并新增 `product_parameters` 表存用户**显式填写**的标准参数。
 *        仍然不碰 `models`。
 *
 * 迁移策略：使用显式 Migration，不做 destructive migration —— 模型库是用户资产，
 * 升级不能丢数据。v2 -> v3 / v3 -> v4 的迁移只有 ALTER TABLE ADD COLUMN /
 * CREATE TABLE / CREATE INDEX，因此历史记录全部保留；
 * `category` 是新增可空列，老商品自动为 null（未分类），无需回填。
 */
@Database(
    entities = [
        ModelEntity::class,
        ProductEntity::class,
        ProductVariantEntity::class,
        ProductAssetEntity::class,
        ProductModelRelationEntity::class,
        ProductParameterEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun modelDao(): ModelDao

    /**
     * 跨表生命周期查询（引用计数 + 带引用保护的原子删除）。
     *
     * 仅新增 DAO，不改变任何表结构，因此无需新增迁移。
     */
    abstract fun modelLifecycleDao(): ModelLifecycleDao

    abstract fun commerceDao(): CommerceDao

    companion object {
        private const val DB_NAME = "3dcompare.db"

        /** v1 -> v2：补充朝向我修正值；历史数据默认 NULL（不旋转）。 */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE models ADD COLUMN orientation TEXT")
            }
        }

        /**
         * v2 -> v3：新增商品业务表。
         *
         * 断言：
         *  · 不改动 models 表结构 -> 模型库数据零风险；
         *  · 外键 `product_model_relations.modelId -> models.id ON DELETE CASCADE`
         *    与 `...productId -> products.id ON DELETE CASCADE`：
         *    删商品只掉关联行，删模型也只会掉关联行，模型文件始终由 ModelRepository 管理；
         *  · 唯一索引 `(platform, externalProductId)` 让「同平台同一商品重复入库」在数据库层就被挡住。
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `products` (
                        `id` TEXT NOT NULL,
                        `platform` TEXT NOT NULL,
                        `externalProductId` TEXT,
                        `title` TEXT NOT NULL,
                        `brand` TEXT,
                        `description` TEXT,
                        `priceMinor` INTEGER,
                        `currency` TEXT NOT NULL,
                        `purchaseUrl` TEXT,
                        `tags` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_products_platform_externalProductId` " +
                        "ON `products` (`platform`, `externalProductId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_products_brand` ON `products` (`brand`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_products_createdAt` ON `products` (`createdAt`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_products_updatedAt` ON `products` (`updatedAt`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `product_variants` (
                        `id` TEXT NOT NULL,
                        `productId` TEXT NOT NULL,
                        `externalSkuId` TEXT,
                        `attributes` TEXT NOT NULL,
                        `priceMinor` INTEGER,
                        `stockStatus` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`productId`) REFERENCES `products`(`id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_product_variants_productId` " +
                        "ON `product_variants` (`productId`)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_product_variants_productId_externalSkuId` " +
                        "ON `product_variants` (`productId`, `externalSkuId`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `product_assets` (
                        `id` TEXT NOT NULL,
                        `productId` TEXT NOT NULL,
                        `variantId` TEXT,
                        `assetType` TEXT NOT NULL,
                        `assetUrl` TEXT,
                        `localPath` TEXT,
                        `license` TEXT,
                        `source` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`productId`) REFERENCES `products`(`id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`variantId`) REFERENCES `product_variants`(`id`)
                            ON UPDATE NO ACTION ON DELETE SET NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_product_assets_productId` " +
                        "ON `product_assets` (`productId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_product_assets_variantId` " +
                        "ON `product_assets` (`variantId`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `product_model_relations` (
                        `id` TEXT NOT NULL,
                        `productId` TEXT NOT NULL,
                        `modelId` TEXT NOT NULL,
                        `variantId` TEXT NOT NULL,
                        `isPrimary` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`productId`) REFERENCES `products`(`id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`modelId`) REFERENCES `models`(`id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_product_model_relations_productId` " +
                        "ON `product_model_relations` (`productId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_product_model_relations_modelId` " +
                        "ON `product_model_relations` (`modelId`)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS " +
                        "`index_product_model_relations_productId_modelId_variantId` " +
                        "ON `product_model_relations` (`productId`, `modelId`, `variantId`)"
                )
            }
        }

        /**
         * v3 -> v4：商品参数标准化。
         *
         * 断言（均在 `AppDatabaseMigrationTest` 里断言）：
         *  · `products` 只新增一列可空 `category`，历史行动都不动，老商品迁移后为 null；
         *  · `product_parameters` 新建，唯一索引 `(productId, parameterId)` 防重；
         *  · 依然不触碰 `models` 表与模型文件。
         *
         * 为什么不做 `UPDATE products SET category = ...`：不允许把任何商品当成跑鞋，
         * 类别只能由用户自己选。
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `products` ADD COLUMN `category` TEXT")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `product_parameters` (
                        `id` TEXT NOT NULL,
                        `productId` TEXT NOT NULL,
                        `parameterId` TEXT NOT NULL,
                        `rawValue` TEXT NOT NULL,
                        `numericValue` REAL,
                        `unit` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`productId`) REFERENCES `products`(`id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_product_parameters_productId` " +
                        "ON `product_parameters` (`productId`)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS " +
                        "`index_product_parameters_productId_parameterId` " +
                        "ON `product_parameters` (`productId`, `parameterId`)"
                )
            }
        }

        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DB_NAME
                )
                    // 只注册显式迁移，绝不 fallbackToDestructiveMigration：模型库是用户资产
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
