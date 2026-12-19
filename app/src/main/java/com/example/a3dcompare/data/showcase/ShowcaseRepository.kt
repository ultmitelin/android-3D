package com.example.a3dcompare.data.showcase

import android.content.Context
import com.example.a3dcompare.data.model.ModelRepository
import com.example.a3dcompare.data.model.ModelSaveResult
import com.example.a3dcompare.data.model.ModelSource
import com.example.a3dcompare.data.settings.SettingsRepository
import com.example.a3dcompare.network.DownloadResult
import com.example.a3dcompare.network.ModelDownloader
import com.example.a3dcompare.network.RemoteUrl
import com.example.a3dcompare.network.SourceConnectivityChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 一条在线示例模型。
 *
 * [path] 是相对 showcaseBaseUrl 的路径；完整地址由 [ShowcaseRepository.urlFor] 拼装，
 * base URL 可在「个人中心 → 在线示例源」中修改，便于换 CDN 或自建静态站。
 */
data class ShowcaseItem(
    val id: String,
    val title: String,
    val category: String,
    val path: String,
    val description: String,
    val approxSizeMb: Int,
    /**
     * 引擎朝向修正值（已规范化，形如 `0deg 0deg 90deg`）；null 表示不旋转。
     *
     * 对应原网页引擎 PRESET 中每个分组的 orientations 数组：部分第三方生成模型
     * （典型如 Tripo）默认朝向有 90° 偏差，需要跟模型一起携带。
     */
    val orientation: String? = null
)

/**
 * 在线示例目录。
 *
 * 为什么需要它：工程里 1.3 GB 的真实模型不能打进 APK，首次安装后如果既没有导入文件、
 * 也没有网络，模型库会是空的。示例目录提供了「按需下载」的真实模型来源，
 * 且**永远不会在启动时批量加载**——只有用户点击某一项时才下载其中一个文件。
 *
 * 目录本身是 APK 内的小 JSON（assets/showcase/catalog.json），不含任何模型二进制。
 * 下载失败会把 HTTP 状态、内容类型不符等具体原因原样返回给 UI，不会伪装成功。
 */
class ShowcaseRepository(
    private val context: Context,
    private val settings: SettingsRepository,
    private val downloader: ModelDownloader,
    private val modelRepository: ModelRepository,
    private val connectivity: SourceConnectivityChecker
) {

    /** 读取内置目录；解析失败返回可读错误。 */
    suspend fun catalog(): Result<List<ShowcaseItem>> = withContext(Dispatchers.IO) {
        try {
            val raw = context.assets.open(CATALOG_ASSET)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            Result.success(parse(raw))
        } catch (error: Exception) {
            Result.failure(IllegalStateException("读取示例目录失败：${error.message}"))
        }
    }

    fun parse(raw: String): List<ShowcaseItem> = ShowcaseCatalogParser.parse(raw)

    /**
     * 当前 base URL 下的完整地址。
     *
     * 走 [RemoteUrl.join] 而不是字符串拼接：路径里可能出现中文、空格、`+`、`#`
     * （例如精选组的中文文件名），必须交给 HttpUrl 规范化，否则 `#` 会截断路径。
     */
    fun urlFor(item: ShowcaseItem, baseUrl: String = settings.current().showcaseBaseUrl): String {
        return RemoteUrl.join(baseUrl, item.path)
            ?: "${baseUrl.trim().trimEnd('/')}/${item.path.trim().trimStart('/')}"
    }

    /**
     * 下载并入库。
     *
     * 流程：cacheDir 下载（内容嗅探决定扩展名）→ 校验 → 移入 filesDir/models → 写数据库；
     * 任一步失败都会清理临时文件，不留下孤儿数据。
     */
    suspend fun install(
        item: ShowcaseItem,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }
    ): ModelSaveResult = withContext(Dispatchers.IO) {
        val url = urlFor(item)
        val download = downloader.downloadModel(
            url = url,
            targetDir = context.cacheDir,
            baseName = "showcase-${item.id}"
        ) { downloaded, total -> onProgress(downloaded, total) }

        when (download) {
            is DownloadResult.Failure -> ModelSaveResult.Failure(
                buildString {
                    append(download.message)
                    download.hint?.let { append("。").append(it) }
                    append("（地址：").append(url).append("）")
                }
            )

            is DownloadResult.Success -> modelRepository.saveDownloadedFile(
                file = download.file,
                displayName = item.title,
                source = ModelSource.SHOWCASE,
                originUrl = download.finalUrl.ifBlank { url },
                note = item.description,
                category = item.category,
                orientation = item.orientation
            )
        }
    }

    /**
     * 自检：用目录里的第一个条目验证「Base URL + 路径」是否真的能下载到模型。
     *
     * 只验 Base URL 没有意义——GitHub Pages 之类的静态站目录列表通常 404，
     * 但具体文件是存在的。因此这里验的是一个真实条目的完整 URL。
     */
    suspend fun probeSample(): SourceConnectivityChecker.Report {
        val items = catalog().getOrElse { error ->
            return SourceConnectivityChecker.Report(
                reachable = false,
                message = "无法读取内置示例目录：${error.message}"
            )
        }
        val sample = items.firstOrNull()
            ?: return SourceConnectivityChecker.Report(false, "示例目录为空，没有可测试的条目")

        val url = urlFor(sample)
        val report = connectivity.check(url)
        return report.copy(
            message = "${report.message}\n测试条目：${sample.title}\n地址：$url"
        )
    }

    companion object {
        private const val CATALOG_ASSET = "showcase/catalog.json"
    }
}
