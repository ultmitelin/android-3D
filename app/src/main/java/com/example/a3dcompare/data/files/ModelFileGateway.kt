package com.example.a3dcompare.data.files

import android.net.Uri
import com.example.a3dcompare.data.model.ModelFormat
import java.io.File
import java.io.InputStream

/**
 * 模型仓库实际依赖的文件能力。
 *
 * 存在原因：`ModelFileStore` 需要 Android `Context`，在没有 Robolectric 的纯 JVM 单测里
 * 无法构造。把仓库依赖收窄成这个接口后，删除保护、回滚、孤儿清理等关键逻辑
 * 就可以用内存实现完整验证，而不是靠 Mock 掩盖真实行为。
 *
 * 生产实现恒为 [ModelFileStore]，目录结构不变。
 */
interface ModelFileGateway {

    fun fileOf(storedFileName: String): File

    fun formatOf(uri: Uri): ModelFormat?

    fun copyFromUri(uri: Uri, format: ModelFormat): ModelFileStore.StoredCopy

    fun writeBytes(
        bytes: ByteArray,
        format: ModelFormat,
        hintName: String? = null
    ): ModelFileStore.StoredCopy

    fun copyFromStream(
        input: InputStream,
        format: ModelFormat,
        hintName: String? = null
    ): ModelFileStore.StoredCopy

    fun adopt(file: File, format: ModelFormat, hintName: String? = null): ModelFileStore.StoredCopy

    /** 删除单个模型文件；文件本来就不存在也算成功。 */
    fun delete(storedFileName: String): Boolean

    fun listStoredNames(): Set<String>

    fun sizeOf(storedFileName: String): Long

    fun buildModelUrl(storedFileName: String): String

    fun directorySizeBytes(): Long

    /**
     * 把模型文件导出到系统的「下载」目录（不弹文件选择器）。
     *
     * Android 10+ 走 MediaStore.Downloads：应用插入自己创建的条目不需要任何存储权限，
     * 也避开了部分 OEM 文件选择器返回的 Uri 缺少写入授权的问题。
     *
     * @return 成功时带可读的保存路径；失败返回可直接展示给用户的原因。
     */
    fun saveToDownloads(
        storedFileName: String,
        displayName: String,
        mimeType: String
    ): ModelExportSave = ModelExportSave.Failure("当前环境不支持导出")
}

/** 导出到「下载」目录的结果。 */
sealed interface ModelExportSave {
    /** [relativePath] 形如 `Download/3DCompare/模型.glb`，用于给用户提示。 */
    data class Success(val relativePath: String) : ModelExportSave

    data class Failure(val error: String) : ModelExportSave
}
