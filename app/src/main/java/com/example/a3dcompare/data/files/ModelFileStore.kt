package com.example.a3dcompare.data.files

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import com.example.a3dcompare.data.model.ModelFormat
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID

/**
 * 模型文件的唯一落盘入口。
 *
 * 约定：
 *  · 所有模型都放在 `filesDir/models/`，文件名恒为 `<UUID>.<ext>`，仅含 ASCII；
 *    用户原始文件名只作为「显示名」存入 Room，不参与路径拼装 —— 这样中文、空格、
 *    '+'、'#'、'%' 等字符既不会造成 URL 编码歧义，也不会带来路径穿越风险。
 *  · 写入先落到 `.part` 临时文件，校验通过后再原子重命名，避免半截文件进入模型库。
 *  · WebView 侧通过 [buildModelUrl] 拿到 `https://appassets.androidplatform.net/models/…`，
 *    由 WebAssetConfig 的 PathHandler 映射回本目录。
 *
 * 注意：注释里不要出现连续的 `/` 加 `*`，Kotlin 块注释可嵌套，会被当成新的注释起点。
 */
class ModelFileStore(private val context: Context) : ModelFileGateway {

    private val contentResolver get() = context.contentResolver

    /** 模型根目录（不存在则创建）。 */
    val modelsDir: File
        get() = File(context.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    fun newStoredName(format: ModelFormat): String =
        "${UUID.randomUUID()}.${format.extension}"

    override fun fileOf(storedFileName: String): File = File(modelsDir, storedFileName)

    fun exists(storedFileName: String): Boolean = fileOf(storedFileName).isFile

    override fun sizeOf(storedFileName: String): Long = fileOf(storedFileName).length()

    /** 映射到 WebView 虚拟域名的访问地址；文件名是 ASCII，仍做一次编码兜底。 */
    override fun buildModelUrl(storedFileName: String): String {
        val encoded = Uri.encode(storedFileName)
        return "https://$DOMAIN$MODEL_PATH_PREFIX$encoded"
    }

    /**
     * 从 SAF 的 content:// 复制到私有目录。
     *
     * @return 落盘结果；失败时 [StoredCopy.error] 给出可直接展示给用户的原因。
     */
    override fun copyFromUri(uri: Uri, format: ModelFormat): StoredCopy {
        val storedName = newStoredName(format)
        val target = fileOf(storedName)
        val temp = File(modelsDir, "$storedName.part")
        var copied = 0L

        return try {
            val input = contentResolver.openInputStream(uri)
                ?: return StoredCopy.Failure("无法打开所选文件（未授予读取权限？）")

            input.use { source ->
                FileOutputStream(temp).use { output ->
                    copied = source.copyTo(output, DEFAULT_BUFFER)
                }
            }

            if (copied <= 0L) {
                temp.delete()
                return StoredCopy.Failure("所选文件为空")
            }

            if (!temp.renameTo(target)) {
                temp.delete()
                return StoredCopy.Failure("写入私有目录失败")
            }

            StoredCopy.Success(
                storedFileName = storedName,
                sizeBytes = copied,
                displayName = displayNameOf(uri, storedName),
                format = format
            )
        } catch (error: SecurityException) {
            temp.delete()
            StoredCopy.Failure("没有读取该文件的权限：${error.message}")
        } catch (error: Exception) {
            temp.delete()
            StoredCopy.Failure("复制模型失败：${error.message}")
        }
    }

    /** 写入内存中的字节（示例模型 / 内存解码后的数据）。 */
    override fun writeBytes(bytes: ByteArray, format: ModelFormat, hintName: String?): StoredCopy {
        if (bytes.isEmpty()) {
            return StoredCopy.Failure("数据为空")
        }
        val storedName = newStoredName(format)
        val target = fileOf(storedName)
        val temp = File(modelsDir, "$storedName.part")
        return try {
            FileOutputStream(temp).use { it.write(bytes) }
            if (!temp.renameTo(target)) {
                temp.delete()
                return StoredCopy.Failure("写入私有目录失败")
            }
            StoredCopy.Success(
                storedFileName = storedName,
                sizeBytes = bytes.size.toLong(),
                displayName = hintName ?: (storedName),
                format = format
            )
        } catch (error: Exception) {
            temp.delete()
            StoredCopy.Failure("写入模型失败：${error.message}")
        }
    }

    /**
     * 从输入流落盘（内置示例模型用）。
     *
     * 为什么不用 [writeBytes]：内置模型单个 12~17 MB，全部读进内存会造成不必要的
     * 内存峰值，而 APK assets 本来就是可流式读取的。这里沿用「先写 .part 再原子
     * 重命名」的约定，与其它写入路径保持一致。
     *
     * @return 落盘结果；调用方负责关闭 [input]（通常用 `use { }` 包裹）
     */
    override fun copyFromStream(
        input: InputStream,
        format: ModelFormat,
        hintName: String?
    ): StoredCopy {
        val storedName = newStoredName(format)
        val target = fileOf(storedName)
        val temp = File(modelsDir, "$storedName.part")
        return try {
            var copied = 0L
            FileOutputStream(temp).use { output ->
                copied = input.copyTo(output, DEFAULT_BUFFER)
            }
            if (copied <= 0L) {
                temp.delete()
                return StoredCopy.Failure("内置模型内容为空")
            }
            if (!temp.renameTo(target)) {
                temp.delete()
                return StoredCopy.Failure("写入私有目录失败")
            }
            StoredCopy.Success(
                storedFileName = storedName,
                sizeBytes = copied,
                displayName = hintName ?: storedName,
                format = format
            )
        } catch (error: Exception) {
            temp.delete()
            StoredCopy.Failure("写入内置模型失败：${error.message}")
        }
    }

    /**
     * 把一个已存在的临时文件「收编」进模型目录（AI 下载、在线示例下载使用）。
     * 采用 move 语义；跨分区时退化为复制 + 删除。
     */
    override fun adopt(file: File, format: ModelFormat, hintName: String?): StoredCopy {
        if (!file.isFile || file.length() <= 0L) {
            return StoredCopy.Failure("下载内容为空")
        }
        val storedName = newStoredName(format)
        val target = fileOf(storedName)
        return try {
            if (!file.renameTo(target)) {
                file.inputStream().use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output, DEFAULT_BUFFER) }
                }
                file.delete()
            }
            StoredCopy.Success(
                storedFileName = storedName,
                sizeBytes = target.length(),
                displayName = hintName ?: storedName,
                format = format
            )
        } catch (error: Exception) {
            target.delete()
            StoredCopy.Failure("保存下载的模型失败：${error.message}")
        }
    }

    override fun delete(storedFileName: String): Boolean {
        val file = fileOf(storedFileName)
        return !file.exists() || file.delete()
    }

    /** 当前目录下的所有模型文件名（用于孤儿文件扫描）。 */
    override fun listStoredNames(): Set<String> =
        modelsDir.listFiles()
            ?.filter { it.isFile }
            ?.map { it.name }
            ?.toSet()
            ?: emptySet()

    override fun directorySizeBytes(): Long =
        modelsDir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L

    /**
     * 把私有目录里的模型原样写到系统「下载」目录。
     *
     * 用流式复制而不是把整个 GLB 读进内存：模型普遍 10~50 MB，大模型读入 ByteArray
     * 容易在低端机上造成明显的 GC 抖动甚至 OOM。
     *
     * Android 10+ 直接写 MediaStore.Downloads（不需要任何存储权限，也不依赖 OEM
     * 文件选择器返回的 Uri 授权）；Android 9 及以下退到应用专属的外部下载目录，
     * 同样不需要存储权限。
     */
    override fun saveToDownloads(
        storedFileName: String,
        displayName: String,
        mimeType: String
    ): ModelExportSave {
        val file = fileOf(storedFileName)
        if (!file.isFile) {
            return ModelExportSave.Failure("模型文件不存在（可能已被清理）")
        }
        val fileName = sanitizeExportFileName(displayName, file.extension.ifBlank { "glb" })
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(file, fileName, mimeType)
        } else {
            saveViaAppExternalDownloads(file, fileName)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveViaMediaStore(file: File, fileName: String, mimeType: String): ModelExportSave {
        val relativeDir = Environment.DIRECTORY_DOWNLOADS + "/" + EXPORT_SUBDIR
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, relativeDir)
            // 写入期间标记 pending，完成后清掉，避免文件管理器中看到半截文件
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = try {
            contentResolver.insert(collection, values)
        } catch (error: Exception) {
            null
        } ?: return ModelExportSave.Failure("无法在下载目录创建文件")

        return try {
            val output = contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("无法打开下载目录的写入流")
            output.use { target ->
                file.inputStream().use { input ->
                    input.copyTo(target, DEFAULT_BUFFER)
                }
            }
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            contentResolver.update(uri, done, null, null)
            ModelExportSave.Success("$relativeDir/$fileName")
        } catch (error: Exception) {
            // 失败时把刚插入的空条目删掉，不在下载目录里留垃圾
            runCatching { contentResolver.delete(uri, null, null) }
            ModelExportSave.Failure("导出失败：${error.message ?: error::class.java.simpleName}")
        }
    }

    /** Android 9 及以下：没有 MediaStore.Downloads，写到应用专属外部目录（无需权限）。 */
    private fun saveViaAppExternalDownloads(file: File, fileName: String): ModelExportSave {
        val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesFallbackDir()
        val dir = File(baseDir, EXPORT_SUBDIR).apply { if (!exists()) mkdirs() }
        val target = File(dir, fileName)
        return try {
            file.inputStream().use { input ->
                FileOutputStream(target).use { output ->
                    input.copyTo(output, DEFAULT_BUFFER)
                }
            }
            ModelExportSave.Success(target.absolutePath)
        } catch (error: Exception) {
            runCatching { target.delete() }
            ModelExportSave.Failure("导出失败：${error.message ?: error::class.java.simpleName}")
        }
    }

    private fun filesFallbackDir(): File = File(context.filesDir, "export")

    /** 解析 SAF 提供的显示名（可能为空）。 */
    fun displayNameOf(uri: Uri, fallback: String): String {
        var name: String? = null
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0) {
                            name = cursor.getString(index)
                        }
                    }
                }
        } catch (error: Exception) {
            // 某些 provider 不支持查询，回退到 uri 末段
        }

        val resolved = name?.trim()?.takeIf { it.isNotEmpty() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
            ?: fallback
        return resolved
    }

    /** 猜测 SAF 返回的 uri 对应格式；无法判断时返回 null。 */
    override fun formatOf(uri: Uri): ModelFormat? {
        val name = displayNameOf(uri, "")
        ModelFormat.fromFileName(name)?.let { return it }
        val mime = try {
            contentResolver.getType(uri)
        } catch (error: Exception) {
            null
        }
        return when (mime) {
            ModelFormat.GLB.mimeType -> ModelFormat.GLB
            ModelFormat.GLTF.mimeType -> ModelFormat.GLTF
            "application/octet-stream" -> ModelFormat.GLB
            else -> null
        }
    }

    /** 读取文件头部若干字节（供下载/导入前的快速校验）。 */
    fun openStream(storedFileName: String): InputStream? = fileOf(storedFileName).inputStream()

    sealed interface StoredCopy {
        data class Success(
            val storedFileName: String,
            val sizeBytes: Long,
            val displayName: String,
            val format: ModelFormat
        ) : StoredCopy

        data class Failure(val error: String) : StoredCopy
    }

    /**
     * 生成导出用的文件名：显示名可能含 `/ : * ? " < > |` 等文件系统非法字符，
     * 统一替换下划线；已带正确后缀则不重复拼接。
     */
    private fun sanitizeExportFileName(displayName: String, extension: String): String {
        val base = displayName
            .replace(ILLEGAL_FILE_NAME_CHARS, "_")
            .trim()
            .trimEnd('.')
            .ifBlank { "model" }
        val suffix = ".$extension"
        return if (base.endsWith(suffix, ignoreCase = true)) base else base + suffix
    }

    companion object {
        const val DIR_NAME = "models"
        const val DOMAIN = "appassets.androidplatform.net"
        const val MODEL_PATH_PREFIX = "/models/"
        private const val DEFAULT_BUFFER = 64 * 1024
        private const val EXPORT_SUBDIR = "3DCompare"
        private val ILLEGAL_FILE_NAME_CHARS = Regex("[\\\\/:*?\"<>|\\x00-\\x1F]")
    }
}
