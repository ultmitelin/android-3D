package com.example.a3dcompare.data.commerce

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.a3dcompare.AppContainer
import com.example.a3dcompare.CompareApplication
import com.example.a3dcompare.data.commerce.catalog.CategoryRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * **人工验收用的数据播种器**（不是回归测试，别放进 CI）。
 *
 * 作用：一次性往**真实应用数据库**写入清单里的三件商品（A / B / C），
 * 省掉手填 25 个字段的功夫，之后直接在 App 里做手工验证。
 *
 * 为什么用仪器测试而不是手填或 sqlite INSERT：
 *  · 走的是真实的 `CommerceRepository` 写入路径，播种成功本身就证明存储链路没坏；
 *  · 比 sqlite 脚本健壮（不用跟 Room 生成的表结构、WAL 文件打交道）；
 *  · 断言失败会直接指出哪一步没写对，而不是让你在界面上慢慢找。
 *
 * 使用方式（跑一次即可，重复跑会先删掉上次生成的数据，幂等）：
 * ```
 * ./gradlew app:connectedDebugAndroidTest \
 *   -Pandroid.testInstrumentationRunnerArguments.class=com.example.a3dcompare.data.commerce.VerificationDataSeederTest
 * ```
 *
 * 验证完记得跑同目录的 [VerificationDataCleanupTest] 清理，避免污染自己的商品库。
 */
@RunWith(AndroidJUnit4::class)
class VerificationDataSeederTest {

    companion object {
        /** 播种数据的标题前缀：清理时按它识别，绝不误删用户真实商品。 */
        const val PREFIX = "[验证]"

        const val TITLE_A = "${PREFIX}A 品牌 碳板竞速鞋"
        const val TITLE_B = "${PREFIX}B Brand Daily Trainer"
        const val TITLE_C = "${PREFIX}C 未分类商品"
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private val container: AppContainer
        get() = (context.applicationContext as CompareApplication).container

    private val repository: CommerceRepository
        get() = container.commerceRepository

    @Test
    fun seed() = runBlocking {
        clearPrevious()

        val a = createProduct(
            title = TITLE_A,
            brand = "BrandA",
            platform = CommercePlatform.TAOBAO,
            category = CategoryRegistry.RUNNING_SHOES
        )
        setParameters(
            a.id,
            mapOf(
                "weight" to "0.21 kg",
                "midsole_material" to "PEBA",
                "stack_height_forefoot" to "30 mm",
                "stack_height_heel" to "38 mm",
                "heel_drop" to "0.8 cm",
                "upper_material" to "网布",
                "outsole_material" to "橡胶",
                "carbon_plate" to "是",
                "shoe_type" to "竞速"
            )
        )
        addVariant(a.id, "sku-black", "中底材料=PEBA；重量=210g")

        val b = createProduct(
            title = TITLE_B,
            brand = "BrandB",
            platform = CommercePlatform.JD,
            category = CategoryRegistry.RUNNING_SHOES
        )
        setParameters(
            b.id,
            mapOf(
                "weight" to "210 g",
                "midsole_material" to "peba",
                "heel_drop" to "8 mm",
                "carbon_plate" to "否",
                "shoe_type" to "Daily Trainer"
            )
        )

        val c = createProduct(
            title = TITLE_C,
            brand = null,
            platform = CommercePlatform.MANUAL,
            category = null
        )
        addVariant(c.id, "sku-c", "中底材料=EVA；重量=0.25 kg")

        /* ----------------------------- 断言 ----------------------------- */

        val detailA = repository.observeProductDetail(a.id).first()!!
        assertEquals("A 应填满 9 项标准参数", 9, detailA.parameters.size)
        assertEquals(CategoryRegistry.RUNNING_SHOES, detailA.product.category)
        assertEquals(1, detailA.variants.size)
        assertEquals(
            mapOf("中底材料" to "PEBA", "重量" to "210g"),
            detailA.variants.single().attributes
        )
        // 换算结果落在缓存列（比较时仍会重新解析原文，这里只确认写入正确）
        assertEquals(
            210.0,
            detailA.parameters.first { it.parameterId == "weight" }.numericValue!!,
            1e-9
        )
        assertEquals("g", detailA.parameters.first { it.parameterId == "weight" }.unit)
        assertEquals(
            8.0,
            detailA.parameters.first { it.parameterId == "heel_drop" }.numericValue!!,
            1e-9
        )
        // 原文必须保留
        assertEquals("0.8 cm", detailA.parameters.first { it.parameterId == "heel_drop" }.rawValue)
        assertNull(detailA.parameters.first { it.parameterId == "midsole_material" }.numericValue)

        val detailB = repository.observeProductDetail(b.id).first()!!
        assertEquals("B 应填写 5 项", 5, detailB.parameters.size)

        val detailC = repository.observeProductDetail(c.id).first()!!
        assertNull("C 必须保持未分类", detailC.product.category)
        assertTrue("未分类商品不应有任何标准参数", detailC.parameters.isEmpty())
        assertEquals(1, detailC.variants.size)

        println("播种完成：A=${a.id}  B=${b.id}  C=${c.id}")
    }

    /* ------------------------------------------------------------------ */

    private suspend fun clearPrevious() {
        repository.observeProducts().first()
            .filter { it.title.startsWith(PREFIX) }
            .forEach { repository.deleteProduct(it.id) }
    }

    private suspend fun createProduct(
        title: String,
        brand: String?,
        platform: CommercePlatform,
        category: String?
    ): Product {
        val result = repository.createProduct(
            ProductDraft(
                platform = platform,
                title = title,
                brand = brand,
                category = category
            )
        )
        return (result as? CommerceResult.Success)?.value
            ?: error("创建商品失败：$title -> ${(result as CommerceResult.Failure).message}")
    }

    private suspend fun setParameters(productId: String, values: Map<String, String>) {
        values.forEach { (parameterId, rawValue) ->
            val result = repository.setProductParameter(productId, parameterId, rawValue)
            if (result is CommerceResult.Failure) {
                error("写入标准参数失败：$parameterId=$rawValue -> ${result.message}")
            }
        }
    }

    private suspend fun addVariant(productId: String, sku: String, attributesInput: String) {
        val result = repository.addVariant(
            productId,
            ProductVariantDraft(
                externalSkuId = sku,
                attributes = ProductAttributes.parseUserInput(attributesInput),
                stockStatus = StockStatus.IN_STOCK
            )
        )
        if (result is CommerceResult.Failure) {
            error("添加 SKU 失败：$sku -> ${result.message}")
        }
    }
}
