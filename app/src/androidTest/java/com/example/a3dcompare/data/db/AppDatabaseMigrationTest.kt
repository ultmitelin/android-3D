package com.example.a3dcompare.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 只包含 v2 结构的「历史数据库」，用来在设备上复现升级前的真实库。
 *
 * 为什么要自己定义而不是手写 CREATE TABLE：Room 打开数据库时会校验
 * `room_master_table.identity_hash`，手写 DDL 对不上会直接抛
 * "Room cannot verify the data integrity"。这里让 Room 自己按 v2 的
 * [ModelEntity] 生成库，identity hash 与线上 v2 完全一致。
 */
@Database(entities = [ModelEntity::class], version = 2, exportSchema = false)
abstract class LegacyV2Database : RoomDatabase() {
    abstract fun modelDao(): ModelDao
}

/**
 * v2 -> v3 迁移测试（**需要真机 / 模拟器**：`./gradlew app:connectedDebugAndroidTest`）。
 *
 * 断言：
 *  1. 迁移后历史模型记录逐字段保留（模型库是用户资产）；
 *  2. 商品四张表创建成功，`product_model_relations` 能外键引用历史模型；
 *  3. 删除商品只级联 commerce 侧数据，models 表一行不少（模型文件由 ModelRepository 管理，不在此路径）。
 */
@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dbName = "3dcompare-migration-test.db"

    @Test
    fun migrate2To3_keepsModelsAndCreatesCommerceTables() = runBlocking {
        context.deleteDatabase(dbName)
        createLegacyDatabase()

        val database = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3)
            .build()

        try {
            val models = database.modelDao().listAll()
            assertEquals(1, models.size)
            val legacy = models.first()
            assertEquals("legacy-model", legacy.id)
            assertEquals("历史模型", legacy.displayName)
            assertEquals("legacy.glb", legacy.storedFileName)
            assertEquals(2048L, legacy.sizeBytes)
            assertEquals("内置", legacy.category)

            val commerceDao = database.commerceDao()
            commerceDao.insertProduct(
                ProductEntity(
                    id = "product-1",
                    platform = "TAOBAO",
                    externalProductId = "10086",
                    title = "降噪耳机",
                    brand = "某品牌",
                    description = null,
                    priceMinor = 129_900L,
                    currency = "CNY",
                    purchaseUrl = "https://item.taobao.com/item.htm?id=10086",
                    tags = "耳机,降噪",
                    createdAt = 1L,
                    updatedAt = 1L
                )
            )
            commerceDao.insertRelation(
                ProductModelRelationEntity(
                    id = "relation-1",
                    productId = "product-1",
                    modelId = legacy.id,
                    variantId = "",
                    isPrimary = true,
                    createdAt = 2L
                )
            )

            assertEquals(1, commerceDao.countRelationsForModel(legacy.id))
            assertEquals(1, commerceDao.observeModelsForProduct("product-1").first().size)
        } finally {
            database.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun deletingProduct_keepsModelRows() = runBlocking {
        context.deleteDatabase(dbName)
        createLegacyDatabase()

        val database = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3)
            .build()

        try {
            val commerceDao = database.commerceDao()
            commerceDao.insertProduct(sampleProduct("product-1"))
            commerceDao.insertRelation(
                ProductModelRelationEntity(
                    id = "relation-1",
                    productId = "product-1",
                    modelId = "legacy-model",
                    variantId = "",
                    isPrimary = true,
                    createdAt = 2L
                )
            )

            commerceDao.deleteProductCascade("product-1")

            assertTrue("商品应被删除", commerceDao.findProductById("product-1") == null)
            assertEquals("关联行应被删除", 0, commerceDao.countRelationsForModel("legacy-model"))
            // 关键：模型记录不在删除路径上
            assertNotNull(database.modelDao().findById("legacy-model"))
            assertEquals(1, database.modelDao().listAll().size)
        } finally {
            database.close()
            context.deleteDatabase(dbName)
        }
    }

    /* --------------------------- v3 -> v4 --------------------------- */

    /**
     * 商品参数标准化迁移：`products` 加 `category` 列 + 新建 `product_parameters` 表。
     *
     * 断言：
     *  1. 历史商品逐字段保留，`category` 为 NULL（未分类，而不是被默认成跑鞋）；
     *  2. 历史 SKU / 素材 / 关联一行不少；
     *  3. 新表可写可读，唯一索引生效；
     *  4. 删除商品时参数随商品一起级联，模型记录不受影响。
     */
    @Test
    fun migrate3To4_keepsProductsAndAddsParametersTable() = runBlocking {
        context.deleteDatabase(dbName)
        createLegacyV3Database()

        val database = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4
            )
            .build()

        try {
            val commerceDao = database.commerceDao()
            val product = commerceDao.findProductById("product-v3")
            assertNotNull("历史商品必须保留", product)
            assertEquals("升级前的跑鞋", product!!.title)
            assertEquals(129_900L, product.priceMinor)
            assertNull("老商品不能被自动归为任何类别", product.category)

            assertEquals(1, commerceDao.listVariants("product-v3").size)
            assertEquals(1, commerceDao.listAssets("product-v3").size)
            assertEquals(1, commerceDao.countRelationsForModel("legacy-model"))
            assertNotNull(database.modelDao().findById("legacy-model"))

            // 新表可用，且唯一索引阻止同一商品重复写同一个参数
            commerceDao.insertParameter(
                ProductParameterEntity(
                    id = "param-1",
                    productId = "product-v3",
                    parameterId = "weight",
                    rawValue = "0.21 kg",
                    numericValue = 210.0,
                    unit = "g",
                    createdAt = 10L,
                    updatedAt = 10L
                )
            )
            assertEquals(1, commerceDao.listParameters("product-v3").size)
            val duplicated = runCatching {
                commerceDao.insertParameter(
                    ProductParameterEntity(
                        id = "param-2",
                        productId = "product-v3",
                        parameterId = "weight",
                        rawValue = "0.30 kg",
                        numericValue = 300.0,
                        unit = "g",
                        createdAt = 11L,
                        updatedAt = 11L
                    )
                )
            }
            assertTrue("同一商品同一参数必须唯一", duplicated.isFailure)

            // 删除商品：参数与关联一起走，模型保留
            commerceDao.deleteProductCascade("product-v3")
            assertNull(commerceDao.findProductById("product-v3"))
            assertTrue(commerceDao.listParameters("product-v3").isEmpty())
            assertEquals(0, commerceDao.countRelationsForModel("legacy-model"))
            assertNotNull(database.modelDao().findById("legacy-model"))
        } finally {
            database.close()
            context.deleteDatabase(dbName)
        }
    }

    /* ------------------------------------------------------------------ */

    /** 准备一个真实的 v3 库（商品四张表 + 模型表，无 `category`、无 `product_parameters`）。 */
    private suspend fun createLegacyV3Database() {
        val legacy = Room.databaseBuilder(context, LegacyV3Database::class.java, dbName).build()
        try {
            val dao = legacy.commerceDao()
            dao.insertProduct(
                LegacyV3ProductEntity(
                    id = "product-v3",
                    platform = "TAOBAO",
                    externalProductId = "10086",
                    title = "升级前的跑鞋",
                    brand = "某品牌",
                    description = null,
                    priceMinor = 129_900L,
                    currency = "CNY",
                    purchaseUrl = null,
                    tags = "跑鞋",
                    createdAt = 1L,
                    updatedAt = 1L
                )
            )
            dao.insertVariant(
                LegacyV3ProductVariantEntity(
                    id = "variant-v3",
                    productId = "product-v3",
                    externalSkuId = "sku-v3",
                    attributes = """{"中底材料":"PEBA"}""",
                    priceMinor = 129_900L,
                    stockStatus = "IN_STOCK",
                    createdAt = 2L,
                    updatedAt = 2L
                )
            )
            dao.insertAsset(
                LegacyV3ProductAssetEntity(
                    id = "asset-v3",
                    productId = "product-v3",
                    variantId = null,
                    assetType = "MAIN_IMAGE",
                    assetUrl = null,
                    localPath = "filesDir/product_images/v3.jpg",
                    license = null,
                    source = "相册导入",
                    createdAt = 3L
                )
            )
            dao.insertRelation(
                LegacyV3ProductModelRelationEntity(
                    id = "relation-v3",
                    productId = "product-v3",
                    modelId = "legacy-model",
                    variantId = "",
                    isPrimary = true,
                    createdAt = 4L
                )
            )
            // 关联表的外键需要模型先存在
            legacy.modelDao().upsert(legacyModel())
        } finally {
            legacy.close()
        }
    }

    private fun legacyModel() = ModelEntity(
        id = "legacy-model",
        displayName = "历史模型",
        storedFileName = "legacy.glb",
        format = "glb",
        sizeBytes = 2048L,
        source = "BUNDLED",
        category = "内置",
        tags = "示例,历史",
        createdAt = 100L,
        updatedAt = 100L,
        lastOpenedAt = null,
        originUrl = null,
        note = "升级前写入",
        favorite = false,
        importWarning = null,
        orientation = "0deg 0deg 90deg"
    )

    private suspend fun createLegacyDatabase() {
        val legacy = Room.databaseBuilder(context, LegacyV2Database::class.java, dbName).build()
        try {
            legacy.modelDao().upsert(
                ModelEntity(
                    id = "legacy-model",
                    displayName = "历史模型",
                    storedFileName = "legacy.glb",
                    format = "glb",
                    sizeBytes = 2048L,
                    source = "BUNDLED",
                    category = "内置",
                    tags = "示例,历史",
                    createdAt = 100L,
                    updatedAt = 100L,
                    lastOpenedAt = null,
                    originUrl = null,
                    note = "升级前写入",
                    favorite = false,
                    importWarning = null,
                    orientation = "0deg 0deg 90deg"
                )
            )
        } finally {
            legacy.close()
        }
    }

    private fun sampleProduct(id: String) = ProductEntity(
        id = id,
        platform = "JD",
        externalProductId = null,
        title = "桌面音箱",
        brand = null,
        description = null,
        priceMinor = null,
        currency = "CNY",
        purchaseUrl = null,
        tags = "",
        createdAt = 1L,
        updatedAt = 1L
    )
}

