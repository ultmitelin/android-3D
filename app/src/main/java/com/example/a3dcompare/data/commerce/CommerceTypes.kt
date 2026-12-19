package com.example.a3dcompare.data.commerce

import com.example.a3dcompare.data.model.ModelRecord

/**
 * 电商平台。
 *
 * 本轮只做本地数据建模，尚未接入任何平台开放接口；[label] 用于 UI 徽标展示，
 * 枚举名落库（和 [com.example.a3dcompare.data.model.ModelSource] 一样的策略：
 * 存名字不存序号，新增枚举值不会打乱历史数据）。
 */
enum class CommercePlatform(val label: String) {
    TAOBAO("淘宝"),
    JD("京东"),
    PINDUODUO("拼多多"),
    DOUYIN("抖音商城"),
    /** 手工录入 / 尚未归属平台 */
    MANUAL("手工录入"),
    OTHER("其它");

    companion object {
        fun fromName(value: String?): CommercePlatform =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: MANUAL
    }
}

/** SKU 库存状态。平台侧返回的文案千差万别，统一归一到这几档。 */
enum class StockStatus(val label: String) {
    IN_STOCK("有货"),
    LOW_STOCK("库存紧张"),
    OUT_OF_STOCK("无货"),
    PREORDER("预售"),
    UNKNOWN("未知");

    companion object {
        fun fromName(value: String?): StockStatus =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: UNKNOWN
    }
}

/** 商品素材类型。 */
enum class ProductAssetType(val label: String) {
    MAIN_IMAGE("主图"),
    GALLERY_IMAGE("详情图"),
    SPEC_IMAGE("参数图"),
    VIDEO("视频"),

    /** 平台提供的 3D 资源（尚未下载到本地） */
    MODEL_3D("3D 素材"),
    OTHER("其它");

    companion object {
        fun fromName(value: String?): ProductAssetType =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: OTHER
    }
}

/**
 * 领域模型：商品。
 *
 * 价格用最小货币单位（人民币「分」）存整数，避免浮点误差；[currency] 为 ISO 4217 代码。
 */
data class Product(
    val id: String,
    val platform: CommercePlatform,
    /** 平台侧商品 ID；手工录入为 null */
    val externalProductId: String?,
    val title: String,
    val brand: String?,
    val description: String?,
    val priceMinor: Long?,
    val currency: String,
    val purchaseUrl: String?,
    val tags: List<String>,
    val createdAt: Long,
    val updatedAt: Long,
    /**
     * 商品类别 ID（如 `running_shoes`）；null = 未分类。
     *
     * 类别决定比较页使用哪套标准参数（见 `CategoryRegistry`），
     * 以及编辑页展示哪些标准参数字段。
     */
    val category: String? = null
) {
    val hasPrice: Boolean get() = priceMinor != null

    val hasCategory: Boolean get() = category != null
}

/** 领域模型：SKU。[attributes] 已从 JSON 解码成有序键值对。 */
data class ProductVariant(
    val id: String,
    val productId: String,
    val externalSkuId: String?,
    val attributes: Map<String, String>,
    val priceMinor: Long?,
    val stockStatus: StockStatus,
    val createdAt: Long,
    val updatedAt: Long
) {
    /** 「曜石黑 / M」这种紧凑描述，列表与下拉选择都用它。 */
    val attributesText: String
        get() = attributes.entries.joinToString(" / ") { "${it.key}:${it.value}" }
}

/** 领域模型：商品素材。 */
data class ProductAsset(
    val id: String,
    val productId: String,
    val variantId: String?,
    val assetType: ProductAssetType,
    val assetUrl: String?,
    val localPath: String?,
    val license: String?,
    val source: String?,
    val createdAt: Long
) {
    val isLocal: Boolean get() = !localPath.isNullOrBlank()

    /** 取可展示/可下载的位置：本地优先，其次远端。 */
    val location: String? get() = localPath?.takeIf { it.isNotBlank() } ?: assetUrl
}

/** 领域模型：商品与模型的关联。解除关联只删这一条记录，不触碰模型文件。 */
data class ProductModelLink(
    val id: String,
    val productId: String,
    val modelId: String,
    /** null = 商品级关联；非 null = 该 SKU 专属模型 */
    val variantId: String?,
    val isPrimary: Boolean,
    val createdAt: Long
)

/**
 * 商品显式填写的标准参数（用户输入原文 + 标准化缓存）。
 *
 * 只存「用户真写过」的值：系统从不自动把 SKU 原始属性回填进来，
 * 因此不会凭空产生商品从未声明的参数。
 */
data class ProductParameter(
    val id: String,
    val productId: String,
    /** 标准参数 ID（如 `weight`） */
    val parameterId: String,
    /** 用户输入原文，如 `0.21 kg`；永不改写 */
    val rawValue: String,
    /** 标准化后的数值（标准单位）；非数值或未标准化时为 null */
    val numericValue: Double? = null,
    /** 标准单位符号（如 `g`） */
    val unit: String? = null
)

/**
 * 商品详情聚合。
 *
 * [models] 是关联模型的元数据快照（来自 models 表联查），只读且不复制文件；
 * 任一模型被删除后这里会自动少一项，但商品本身仍然存在。
 *
 * [parameters] 是用户显式填写的标准参数，与 SKU 原始属性是**两套数据**，
 * 互不覆盖。
 */
data class ProductDetail(
    val product: Product,
    val variants: List<ProductVariant> = emptyList(),
    val assets: List<ProductAsset> = emptyList(),
    val links: List<ProductModelLink> = emptyList(),
    val models: List<ModelRecord> = emptyList(),
    val parameters: List<ProductParameter> = emptyList()
) {
    /** 已关联的模型 ID 集合，UI 用来禁用「已关联」按钮。 */
    val linkedModelIds: Set<String> get() = models.map { it.id }.toSet()

    /** 编辑页回填用：parameterId -> 用户输入原文。 */
    val parameterValues: Map<String, String>
        get() = parameters.associate { it.parameterId to it.rawValue }
}

/** 创建/修改商品的输入。校验规则见 [CommerceRules.validate]。 */
data class ProductDraft(
    val platform: CommercePlatform = CommercePlatform.MANUAL,
    val externalProductId: String? = null,
    val title: String = "",
    val brand: String? = null,
    val description: String? = null,
    val priceMinor: Long? = null,
    val currency: String = CommerceRules.DEFAULT_CURRENCY,
    val purchaseUrl: String? = null,
    val tags: List<String> = emptyList(),
    /** 商品类别 ID；null = 未分类。未知值会在写库前被规范化为 null。 */
    val category: String? = null
) {
    companion object {
        /** 用已有商品填充草稿，便于「编辑」对话框复用同一套表单。 */
        fun from(product: Product): ProductDraft = ProductDraft(
            platform = product.platform,
            externalProductId = product.externalProductId,
            title = product.title,
            brand = product.brand,
            description = product.description,
            priceMinor = product.priceMinor,
            currency = product.currency,
            purchaseUrl = product.purchaseUrl,
            tags = product.tags,
            category = product.category
        )
    }
}

/** 新增/修改 SKU 的输入。 */
data class ProductVariantDraft(
    val externalSkuId: String? = null,
    val attributes: Map<String, String> = emptyMap(),
    val priceMinor: Long? = null,
    val stockStatus: StockStatus = StockStatus.UNKNOWN
) {
    companion object {
        fun from(variant: ProductVariant): ProductVariantDraft = ProductVariantDraft(
            externalSkuId = variant.externalSkuId,
            attributes = variant.attributes,
            priceMinor = variant.priceMinor,
            stockStatus = variant.stockStatus
        )
    }
}

/** 新增素材的输入。[assetUrl] 与 [localPath] 至少要有一个。 */
data class ProductAssetDraft(
    val variantId: String? = null,
    val assetType: ProductAssetType = ProductAssetType.MAIN_IMAGE,
    val assetUrl: String? = null,
    val localPath: String? = null,
    val license: String? = null,
    val source: String? = null
)

/**
 * 业务操作结果。
 *
 * 与 [com.example.a3dcompare.data.model.ModelSaveResult] 保持同样的「成功带数据 / 失败带人话」
 * 形态，UI 不需要 try-catch，也不要把 SQLite 异常抛到界面。
 */
sealed interface CommerceResult<out T> {
    data class Success<out T>(val value: T) : CommerceResult<T>
    data class Failure(val message: String) : CommerceResult<Nothing>
}
