package com.example.a3dcompare

import android.app.Application
import android.content.Context
import com.example.a3dcompare.core.DefaultAppDispatchers
import com.example.a3dcompare.core.NetworkStatus
import com.example.a3dcompare.data.commerce.CommerceModelGateway
import com.example.a3dcompare.data.commerce.CommerceModelReferenceGateway
import com.example.a3dcompare.data.commerce.CommerceRepository
import com.example.a3dcompare.data.commerce.DefaultCommerceRepository
import com.example.a3dcompare.data.commerce.ProductImageStore
import com.example.a3dcompare.data.db.AppDatabase
import com.example.a3dcompare.data.files.ModelFileStore
import com.example.a3dcompare.data.model.DefaultModelRepository
import com.example.a3dcompare.data.model.ModelReferenceGateway
import com.example.a3dcompare.data.model.ModelRepository
import com.example.a3dcompare.data.settings.SettingsRepository
import com.example.a3dcompare.data.showcase.ShowcaseRepository
import com.example.a3dcompare.network.Ai3dServiceFactory
import com.example.a3dcompare.network.AiServiceConfig
import com.example.a3dcompare.network.HttpClients
import com.example.a3dcompare.network.ModelDownloader
import com.example.a3dcompare.network.SourceConnectivityChecker
import com.example.a3dcompare.ui.compare.CompareSelectionStore
import okhttp3.OkHttpClient

/**
 * 轻量依赖容器（手写 Service Locator）。
 *
 * 之所以不引入 Hilt：本工程的依赖图很小，且 AGP 9 + KSP 组合下再叠加注解处理器
 * 会显著增加构建脆弱性。这里通过构造参数注入，测试时可以替换任意实现。
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val settingsRepository: SettingsRepository = SettingsRepository(appContext)

    private val database: AppDatabase = AppDatabase.get(appContext)

    val modelFileStore: ModelFileStore = ModelFileStore(appContext)

    /**
     * 商品业务仓库。
     *
     * 只通过 [CommerceModelGateway] 只读地问模型库，不持有 ModelRepository 的写能力：
     * 删除商品在实现层面就不可能删掉模型文件。
     */
    val commerceRepository: CommerceRepository by lazy {
        DefaultCommerceRepository(
            dao = database.commerceDao(),
            modelGateway = { modelId -> modelRepository.get(modelId) },
            dispatchers = DefaultAppDispatchers
        )
    }

    /**
     * 商品侧引用端口（模型仓库反向依赖它做删除保护）。
     *
     * 用 lazy 打破「模型仓库 ← 引用端口 → 商品仓库 → 模型仓库」的构造循环：
     * 两个仓库都是无状态的，首次真正用到时才互相解析。
     */
    private val modelReferenceGateway: ModelReferenceGateway by lazy {
        CommerceModelReferenceGateway(commerceRepository, DefaultAppDispatchers)
    }

    val modelRepository: ModelRepository by lazy {
        DefaultModelRepository(
            dao = database.modelDao(),
            lifecycleDao = database.modelLifecycleDao(),
            fileStore = modelFileStore,
            dispatchers = DefaultAppDispatchers,
            referenceGateway = modelReferenceGateway,
            // 首次启动播种内置模型时读 assets；拿不到时返回 null，仓库会降级到程序化示例
            assetOpener = { path ->
                try {
                    appContext.assets.open(path)
                } catch (error: Exception) {
                    null
                }
            }
        )
    }

    /** 商品图片本地存储（独立于模型库目录，避免混入模型的对账逻辑）。 */
    val productImageStore: ProductImageStore = ProductImageStore(appContext)

    /**
     * 商品库里「准备比较」的两个商品。
     *
     * 放在容器而不是 Composable 的 remember：切 Tab 时商品页会离开组合，
     * 这份选择必须跨页面存活，对比页也要能读到同一份状态。
     */
    val compareSelection: CompareSelectionStore = CompareSelectionStore()

    val httpClient: OkHttpClient = HttpClients.create()

    /** 仅 HTTP/1.1 的备用客户端，用于 socket 层中断时重试一次。 */
    private val http1Client: OkHttpClient = HttpClients.createHttp1Fallback()

    val networkStatus: NetworkStatus = NetworkStatus(appContext)

    val modelDownloader: ModelDownloader = ModelDownloader(
        client = httpClient,
        http1FallbackClient = http1Client,
        networkStatus = networkStatus
    )

    val sourceConnectivityChecker: SourceConnectivityChecker =
        SourceConnectivityChecker(httpClient)

    val aiServiceFactory: Ai3dServiceFactory = Ai3dServiceFactory(
        configProvider = {
            val settings = settingsRepository.current()
            AiServiceConfig(
                baseUrl = settings.aiBaseUrl,
                apiKey = settings.aiApiKey,
                modelHint = settings.aiModelHint
            )
        },
        client = httpClient
    )

    val showcaseRepository: ShowcaseRepository = ShowcaseRepository(
        context = appContext,
        settings = settingsRepository,
        downloader = modelDownloader,
        modelRepository = modelRepository,
        connectivity = sourceConnectivityChecker
    )

    /**
     * 启动时的播种。
     *
     * 分两步，两步都是幂等的：
     *  1. 模型库为空 → 播种内置真实模型（缺失时降级为程序化几何体）；
     *  2. 已有数据 → 仅补齐缺失的内置模型（老版本升级后也能拿到新加的模型）。
     */
    suspend fun seedIfNeeded(): Int {
        val created = modelRepository.ensureSeeded() +
            modelRepository.ensureBundledImported()
        if (!settingsRepository.current().seededOnFirstLaunch) {
            settingsRepository.update { it.copy(seededOnFirstLaunch = true) }
        }
        return created
    }
}

class CompareApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

/** 在 Composable 中取得容器：Activity / Application 均实现了 Context。 */
fun Context.appContainer(): AppContainer {
    val app = applicationContext as? CompareApplication
        ?: error("Application 未初始化为 CompareApplication")
    return app.container
}
