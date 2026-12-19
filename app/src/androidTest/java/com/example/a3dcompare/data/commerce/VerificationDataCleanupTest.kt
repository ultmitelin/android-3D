package com.example.a3dcompare.data.commerce

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.a3dcompare.AppContainer
import com.example.a3dcompare.CompareApplication
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 清理 [VerificationDataSeederTest] 播种的验收数据。
 *
 * 只删除标题以 `[验证]` 开头的商品，用户自己的数据一条都不碰；
 * 商品删除会级联清掉它的 SKU / 素材 / 标准参数 / 模型关联，
 * **不会**动模型库记录与模型文件（由 ModelRepository 独占管理）。
 *
 * ```
 * ./gradlew app:connectedDebugAndroidTest \
 *   -Pandroid.testInstrumentationRunnerArguments.class=com.example.a3dcompare.data.commerce.VerificationDataCleanupTest
 * ```
 */
@RunWith(AndroidJUnit4::class)
class VerificationDataCleanupTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private val container: AppContainer
        get() = (context.applicationContext as CompareApplication).container

    @Test
    fun cleanUp() = runBlocking {
        val repository = container.commerceRepository
        val targets = repository.observeProducts().first()
            .filter { it.title.startsWith(VerificationDataSeederTest.PREFIX) }

        targets.forEach { repository.deleteProduct(it.id) }

        val remaining = repository.observeProducts().first()
            .count { it.title.startsWith(VerificationDataSeederTest.PREFIX) }
        assertTrue("验收数据应已全部清理，剩余 $remaining 条", remaining == 0)

        println("已清理 ${targets.size} 件验收商品")
    }
}
