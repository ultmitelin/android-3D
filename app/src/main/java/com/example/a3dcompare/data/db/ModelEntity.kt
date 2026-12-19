package com.example.a3dcompare.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 模型元数据表。
 *
 * 只存元数据，模型二进制放在应用私有目录 filesDir/models/ 下（见 ModelFileStore），
 * 两者通过 [storedFileName] 关联；删除时由仓库层保证「先删文件、再删记录」的一致性。
 */
@Entity(
    tableName = "models",
    indices = [
        Index(value = ["createdAt"]),
        Index(value = ["lastOpenedAt"]),
        Index(value = ["category"]),
        Index(value = ["source"])
    ]
)
data class ModelEntity(
    @PrimaryKey val id: String,
    /** 用户可见名称，可含中文 / 空格 / 特殊字符 */
    val displayName: String,
    /** 私有目录中的真实文件名，恒为 ASCII（UUID + 扩展名），避免 URL 编码问题 */
    val storedFileName: String,
    /** "glb" 或 "gltf" */
    val format: String,
    val sizeBytes: Long,
    /** ModelSource 枚举名 */
    val source: String,
    val category: String,
    /** 逗号分隔的标签，便于简单检索 */
    val tags: String,
    val createdAt: Long,
    val updatedAt: Long,
    val lastOpenedAt: Long?,
    /** 在线来源（Showcase / AI 生成）留痕，便于重新下载 */
    val originUrl: String?,
    /** 附加说明，例如 AI 生成用的提示词、导入告警 */
    val note: String?,
    val favorite: Boolean,
    /** 导入时发现的潜在问题（如 .gltf 依赖外部 .bin），非空时 UI 需要提示 */
    val importWarning: String?,
    /**
     * 引擎渲染用的朝向修正值（model-viewer 的 orientation 属性，如 `0deg 0deg 90deg`）。
     *
     * 历史数据为 NULL，表示不旋转；写入前必须经过
     * [com.example.a3dcompare.data.model.ModelOrientation.sanitize] 校验。
     */
    val orientation: String?
)
