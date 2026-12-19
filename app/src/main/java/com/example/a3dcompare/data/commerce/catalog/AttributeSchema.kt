package com.example.a3dcompare.data.commerce.catalog

/**
 * 商品参数标准化的**纯 Kotlin 模型层**。
 *
 * 为什么单独成包：Schema 是「业务词汇表」，不是 UI 也不是存储细节。
 * 这里不 import 任何 Android / Room / Compose 类型，因此所有映射与换算都是
 * 可直接 JVM 单测的纯函数，也方便以后新增手机 / 电脑 / 相机品类。
 */

/** 标准参数的数据类型。决定解析方式与比较方式。 */
enum class AttributeValueType {
    TEXT,
    NUMBER,
    BOOLEAN,
    ENUM
}

/** 物理量纲。只有同量纲之间才允许换算（g↔kg、mm↔cm）。 */
enum class AttributeDimension { NONE, MASS, LENGTH }

/**
 * 支持的单位。
 *
 * [factorToBase] 是「1 个该单位 = 多少个基准单位」：质量基准是 g，长度基准是 mm。
 * 用 Double 常量做因子、用 BigDecimal 做实际运算，兼顾简洁与精度。
 */
enum class AttributeUnit(
    val symbol: String,
    val dimension: AttributeDimension,
    val factorToBase: Double
) {
    NONE("", AttributeDimension.NONE, 1.0),
    GRAM("g", AttributeDimension.MASS, 1.0),
    KILOGRAM("kg", AttributeDimension.MASS, 1_000.0),
    MILLIMETER("mm", AttributeDimension.LENGTH, 1.0),
    CENTIMETER("cm", AttributeDimension.LENGTH, 10.0);

    /** 是否是一个真实可换算的计量单位（[NONE] 只表示「无单位」）。 */
    val isMeasurable: Boolean get() = dimension != AttributeDimension.NONE

    companion object {
        /** 文本 -> 单位。中英文都收，且大小写不敏感。 */
        private val bySymbol: Map<String, AttributeUnit> = buildMap {
            put("g", GRAM)
            put("gram", GRAM)
            put("grams", GRAM)
            put("克", GRAM)
            put("kg", KILOGRAM)
            put("kgs", KILOGRAM)
            put("kilogram", KILOGRAM)
            put("kilograms", KILOGRAM)
            put("公斤", KILOGRAM)
            put("千克", KILOGRAM)
            put("mm", MILLIMETER)
            put("毫米", MILLIMETER)
            put("cm", CENTIMETER)
            put("厘米", CENTIMETER)
        }

        /** 识别失败返回 null（调用方据此判定「不支持的单位」，绝不擅自换算）。 */
        fun fromSymbol(raw: String?): AttributeUnit? {
            val key = raw?.trim()?.lowercase().orEmpty()
            if (key.isEmpty()) {
                return null
            }
            return bySymbol[key]
        }

        /** 某量纲下推荐给用户填写的单位（编辑页提示用）。 */
        fun measurableUnitsOf(dimension: AttributeDimension): List<AttributeUnit> =
            entries.filter { it.dimension == dimension && it.isMeasurable }
    }
}

/** 比较方式。决定「两边值是否算相同」。 */
enum class AttributeCompareMode {
    /** 字符串完全相等（忽略首尾空格）。 */
    EXACT,

    /** 文本忽略大小写相等。 */
    TEXT_CASE_INSENSITIVE,

    /** 数值比较，按标准单位对齐后比较（带极小容差抵消浮点误差）。 */
    NUMERIC,

    /** 枚举按规范 ID 比较（不同别名指向同一选项时才相等）。 */
    ENUM
}

/** 别名语言，仅用于展示与排查，不参与匹配逻辑。 */
enum class AttributeLanguage { ZH, EN, OTHER }

/** 一个原始字段名（别名）。 */
data class AttributeAlias(
    val name: String,
    val language: AttributeLanguage = AttributeLanguage.OTHER
)

/** ENUM 类型的一个可选项。 */
data class AttributeOption(
    val id: String,
    val label: String,
    val aliases: List<String> = emptyList()
)

/**
 * 一个标准参数的定义。
 *
 * 注意 [required] 只表达「这个字段在业务上是否有意义」，**不会**用来给缺失值填充默认值：
 * 没有数据就显示「暂无数据」，绝不推测。
 */
data class AttributeDefinition(
    val id: String,
    val label: String,
    val englishName: String,
    val valueType: AttributeValueType,
    val standardUnit: AttributeUnit = AttributeUnit.NONE,
    /** 允许换算到 [standardUnit] 的单位（不含 [standardUnit] 本身）。 */
    val acceptedUnits: List<AttributeUnit> = emptyList(),
    val aliases: List<AttributeAlias> = emptyList(),
    val options: List<AttributeOption> = emptyList(),
    val required: Boolean = false,
    val compareMode: AttributeCompareMode = AttributeCompareMode.EXACT,
    /** 升序显示；同号时保持定义顺序。 */
    val displayOrder: Int = 0
) {
    /** 全部可接受的来源单位（含标准单位本身）。 */
    val allAcceptedUnits: List<AttributeUnit>
        get() = (listOf(standardUnit) + acceptedUnits).filter { it.isMeasurable }.distinct()

    /** 该参数是否有可换算的数值单位。 */
    val hasUnits: Boolean get() = standardUnit.isMeasurable

    fun optionById(optionId: String): AttributeOption? = options.firstOrNull { it.id == optionId }

    /** 编辑页的输入提示，例如「例如 210 g」。 */
    val inputHint: String
        get() = when (valueType) {
            AttributeValueType.NUMBER -> if (hasUnits) {
                "例如 210 ${standardUnit.symbol}"
            } else {
                "填写数字"
            }

            AttributeValueType.BOOLEAN -> "是 / 否"
            AttributeValueType.ENUM -> options.joinToString(" / ") { it.label }
            AttributeValueType.TEXT -> "填写文本"
        }
}

/**
 * 一个商品类别（Category）的全部标准参数。
 *
 * 内部预建两张索引：
 *  · [byId]：标准 ID -> 定义（存储回填、比较对齐用）；
 *  · [byAlias]：规范化别名 -> 定义（原始字段名映射用，精确匹配、不做模糊）。
 */
data class CategoryDefinition(
    val id: String,
    val label: String,
    val englishName: String,
    val attributes: List<AttributeDefinition>
) {
    private val byId: Map<String, AttributeDefinition> = attributes.associateBy { it.id }

    private val byAlias: Map<String, AttributeDefinition> = buildMap {
        attributes.forEach { definition ->
            // 标准名与英文名本身也是合法别名，避免用户填「单只重量」却匹配不上
            put(AttributeNames.normalize(definition.label), definition)
            put(AttributeNames.normalize(definition.englishName), definition)
            put(AttributeNames.normalize(definition.id), definition)
            definition.aliases.forEach { alias ->
                putIfAbsent(AttributeNames.normalize(alias.name), definition)
            }
        }
    }

    /** 按显示顺序排列的参数列表（比较页的行顺序）。 */
    val orderedAttributes: List<AttributeDefinition>
        get() = attributes.sortedWith(compareBy({ it.displayOrder }, { attributes.indexOf(it) }))

    fun attribute(parameterId: String): AttributeDefinition? = byId[parameterId]

    /**
     * 原始字段名 -> 标准参数。**只做规范化后的精确匹配**，匹配不上返回 null，
     * 由上层保留原始名称展示（绝不模糊匹配、绝不猜）。
     */
    fun resolve(rawAttributeName: String): AttributeDefinition? {
        val key = AttributeNames.normalize(rawAttributeName)
        if (key.isEmpty()) {
            return null
        }
        return byAlias[key]
    }
}

/**
 * 参数名规范化。
 *
 * 只做「无歧义」的处理：去首尾空白、大小写折叠、去掉中间的空格 / 下划线 / 连字符。
 * 刻意**不做**去标点、分词、编辑距离等模糊匹配 —— 那会把「鞋跟落差」和「前掌厚度」
 * 之类的不同参数错误合并，代价远大于收益。
 */
object AttributeNames {

    private val SEPARATOR = Regex("[\\s\\u00A0\\u3000_\\-]+")

    fun normalize(raw: String?): String =
        raw?.trim()?.lowercase()?.replace(SEPARATOR, "") ?: ""
}
