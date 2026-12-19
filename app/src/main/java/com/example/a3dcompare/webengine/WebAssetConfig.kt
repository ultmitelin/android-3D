package com.example.a3dcompare.webengine

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import com.example.a3dcompare.data.files.ModelFileStore
import java.io.File
import java.io.FileInputStream

/**
 * WebView 本地资源映射。
 *
 * 虚拟域名：https://appassets.androidplatform.net
 *
 * 映射规则（按注册顺序匹配，更具体的前缀必须先注册）：
 *  1. /models/…                    -> filesDir/models/…        （App 模型库，主要路径）
 *  2. /assets/web3d/web3D/models/…  -> filesDir/web3d-models/…  （旧版兼容路径）
 *  3. /assets/…                    -> APK assets/…            （HTML/JS/CSS/图片）
 *
 * 关于文件命名：模型在私有目录中恒为 ASCII 文件名（见 ModelFileStore），
 * 因此这里的 URL 不会有中文/空格/`+` 的编码歧义；handler 仍做一次解码与
 * 路径穿越校验，作为纵深防御。
 */
object WebAssetConfig {

    const val DOMAIN = "appassets.androidplatform.net"

    /** 对比引擎页面（App 专属，复用 web3D/libs 下的本地依赖）。 */
    const val ENTRY_PATH = "/assets/web3d/web3D/app/index.html"

    const val ENTRY_URL = "https://$DOMAIN$ENTRY_PATH"

    /** 允许加载的页面前缀：所有 appassets 页面。 */
    const val ALLOWED_URL_PREFIX = "https://$DOMAIN/"

    /** 桥接接口只允许注入到 App 页面。 */
    const val APP_PAGE_PREFIX = "https://$DOMAIN/assets/web3d/web3D/app/"

    private const val MODELS_PREFIX = ModelFileStore.MODEL_PATH_PREFIX
    private const val LEGACY_MODELS_PREFIX = "/assets/web3d/web3D/models/"
    private const val MODELS_DIR_NAME = ModelFileStore.DIR_NAME
    private const val LEGACY_MODELS_DIR_NAME = "web3d-models"

    /** 模型私有根目录（不存在则创建）。 */
    fun modelsRoot(context: Context): File =
        File(context.filesDir, MODELS_DIR_NAME).apply { if (!exists()) mkdirs() }

    /** 旧版模型目录，保留映射以免旧数据不可用。 */
    fun legacyModelsRoot(context: Context): File =
        File(context.filesDir, LEGACY_MODELS_DIR_NAME).apply { if (!exists()) mkdirs() }

    fun create(context: Context): WebViewAssetLoader {
        val appContext = context.applicationContext
        return WebViewAssetLoader.Builder()
            .setDomain(DOMAIN)
            .addPathHandler(MODELS_PREFIX, DirectoryPathHandler(modelsRoot(appContext)))
            .addPathHandler(LEGACY_MODELS_PREFIX, DirectoryPathHandler(legacyModelsRoot(appContext)))
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(appContext))
            .build()
    }
}

/**
 * 只读目录处理器：把 WebView 请求映射到应用私有目录中的文件。
 *
 * 安全要点：
 *  · canonicalPath 校验，任何 `..` 逃逸一律 403；
 *  · 文件不存在返回 null，让 WebViewAssetLoader 继续尝试后续 handler（例如 assets 中的图片）；
 *  · 显式声明 Content-Type，避免 model-viewer 因 MIME 不符而拒绝解析。
 */
class DirectoryPathHandler(
    private val root: File,
    private val cacheControl: String = "no-cache"
) : WebViewAssetLoader.PathHandler {

    private val rootCanonical: String by lazy { root.canonicalPath + File.separator }

    override fun handle(path: String): WebResourceResponse? {
        val relative = decode(path)
        if (relative.isBlank()) {
            return null
        }
        if (relative.contains("..")) {
            return forbidden()
        }

        val target = File(root, relative)
        val canonical = try {
            target.canonicalPath
        } catch (error: java.io.IOException) {
            return forbidden()
        }
        if (!canonical.startsWith(rootCanonical)) {
            return forbidden()
        }
        if (!target.isFile) {
            return null
        }

        return try {
            WebResourceResponse(
                mimeFor(target.name),
                if (isTextual(target.name)) "utf-8" else null,
                200,
                "OK",
                mapOf("Cache-Control" to cacheControl),
                FileInputStream(target)
            )
        } catch (error: Exception) {
            null
        }
    }

    /** WebViewAssetLoader 通常已解码，这里对残留百分号编码再做一次安全解码。 */
    private fun decode(path: String): String {
        if (!path.contains('%')) {
            return path
        }
        return try {
            Uri.decode(path)
        } catch (error: Exception) {
            path
        }
    }

    private fun forbidden(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), null)

    private fun isTextual(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext == "gltf" || ext == "json"
    }

    private fun mimeFor(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "glb" -> "model/gltf-binary"
            "gltf" -> "model/gltf+json"
            "bin" -> "application/octet-stream"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "ktx2" -> "image/ktx2"
            "hdr" -> "image/vnd.radiance"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: "application/octet-stream"
        }
    }
}
