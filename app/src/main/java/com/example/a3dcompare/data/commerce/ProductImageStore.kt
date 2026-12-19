package com.example.a3dcompare.data.commerce

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * 商品图片的本地存储。
 *
 * 为什么单独建一个目录而不复用 `filesDir/models/`：
 *  · 模型库的目录由 ModelFileStore 独占，混入图片会破坏它的「记录 ⊆ 文件」对账逻辑；
 *  · 图片的生命周期属于商品（随素材删除），与模型文件生命周期无关。
 *
 * 与 [com.example.a3dcompare.data.files.ModelFileStore] 保持同样的关键约定：
 * 落盘文件名恒为 ASCII（UUID + 扩展名），避免中文/空格在后续 `file://` 或
 * 图片加载时出现编码问题；原始文件名只在返回值里回传给 UI 做提示。
 *
 * 这是「最小可用」实现：不生成缩略图、不做压缩，解码尺寸在 UI 层按需采样。
 */
class ProductImageStore(context: Context) {

    private val appContext = context.applicationContext

    private val directory: File
        get() = File(appContext.filesDir, DIRECTORY_NAME).apply { if (!exists()) mkdirs() }

    /** 导入结果。[storedPath] 是绝对路径，直接写进 ProductAsset.localPath。 */
    data class Imported(val storedPath: String, val displayName: String, val sizeBytes: Long)

    sealed interface ImportResult {
        data class Success(val imported: Imported) : ImportResult
        data class Failure(val message: String) : ImportResult
    }

    /**
     * 把系统文件选择器返回的图片拷贝到私有目录。
     *
     * 限制 16MB：商品图不需要这么大，超过基本都是选错文件（比如整段视频）。
     */
    suspend fun importFromUri(uri: Uri): ImportResult = withContext(Dispatchers.IO) {
        val mime = appContext.contentResolver.getType(uri).orEmpty()
        val extension = resolveExtension(uri, mime)
            ?: return@withContext ImportResult.Failure("不支持的文件类型，请选择 jpg / png / webp 图片")

        val displayName = queryDisplayName(uri) ?: "商品图片"
        val target = File(directory, "${UUID.randomUUID()}.$extension")

        try {
            val size = appContext.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return@withContext ImportResult.Failure("无法读取所选图片")

            if (size <= 0L) {
                target.delete()
                return@withContext ImportResult.Failure("所选图片内容为空")
            }
            if (size > MAX_BYTES) {
                target.delete()
                return@withContext ImportResult.Failure("图片过大（上限 16MB）")
            }
            ImportResult.Success(
                Imported(storedPath = target.absolutePath, displayName = displayName, sizeBytes = size)
            )
        } catch (error: Exception) {
            // 拷贝失败要清掉半截文件，避免留下孤儿
            target.delete()
            ImportResult.Failure("导入图片失败：${error.message ?: error::class.java.simpleName}")
        }
    }

    /**
     * 删除一张已导入的图片。
     *
     * 只允许删除本目录内的文件：`localPath` 是数据库里的字符串，理论上可能被改成任意值，
     * 这里用路径前缀校验防止误删别的文件（例如模型库里的 .glb）。
     */
    suspend fun delete(storedPath: String?): Boolean = withContext(Dispatchers.IO) {
        val path = storedPath?.takeIf { it.isNotBlank() } ?: return@withContext false
        val file = File(path)
        if (!file.absolutePath.startsWith(directory.absolutePath + File.separator)) {
            return@withContext false
        }
        !file.exists() || file.delete()
    }

    private fun resolveExtension(uri: Uri, mime: String): String? {
        val fromMime = when (mime.lowercase()) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> null
        }
        if (fromMime != null) return fromMime

        // 有些选择器不给 MIME，退化成看扩展名
        val name = queryDisplayName(uri)?.lowercase().orEmpty()
        return when {
            name.endsWith(".jpg") || name.endsWith(".jpeg") -> "jpg"
            name.endsWith(".png") -> "png"
            name.endsWith(".webp") -> "webp"
            else -> null
        }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }
    }.getOrNull()

    private companion object {
        const val DIRECTORY_NAME = "product_images"
        const val MAX_BYTES = 16L * 1024 * 1024
    }
}
