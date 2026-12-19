package com.example.a3dcompare.data.commerce.catalog

/**
 * 品类注册表。
 *
 * 第一阶段只有「跑鞋」。新增品类（手机 / 电脑 / 相机）只需在这里注册一个新的
 * [CategoryDefinition]：比较页与编辑页都按注册表驱动，不需要改 UI 代码。
 *
 * 「未分类」不是注册表里的一个类别（它是 NULL 语义），见 [CategorySelection]。
 */
object CategoryRegistry {

    /** 跑鞋类别 ID，落库值，**不可修改**（改了老数据就读不出来了）。 */
    const val RUNNING_SHOES = "running_shoes"

    val runningShoes: CategoryDefinition = CategoryDefinition(
        id = RUNNING_SHOES,
        label = "跑鞋",
        englishName = "Running Shoes",
        attributes = listOf(
            AttributeDefinition(
                id = "weight",
                label = "单只重量",
                englishName = "Weight",
                valueType = AttributeValueType.NUMBER,
                standardUnit = AttributeUnit.GRAM,
                acceptedUnits = listOf(AttributeUnit.KILOGRAM),
                aliases = listOf(
                    AttributeAlias("单只重量", AttributeLanguage.ZH),
                    AttributeAlias("重量", AttributeLanguage.ZH),
                    AttributeAlias("单只克重", AttributeLanguage.ZH),
                    AttributeAlias("克重", AttributeLanguage.ZH),
                    AttributeAlias("鞋重", AttributeLanguage.ZH),
                    AttributeAlias("Weight", AttributeLanguage.EN),
                    AttributeAlias("Shoe Weight", AttributeLanguage.EN),
                    AttributeAlias("Unit Weight", AttributeLanguage.EN)
                ),
                compareMode = AttributeCompareMode.NUMERIC,
                displayOrder = 10
            ),
            AttributeDefinition(
                id = "midsole_material",
                label = "中底材料",
                englishName = "Midsole",
                valueType = AttributeValueType.TEXT,
                aliases = listOf(
                    AttributeAlias("中底材料", AttributeLanguage.ZH),
                    AttributeAlias("中底", AttributeLanguage.ZH),
                    AttributeAlias("中底科技", AttributeLanguage.ZH),
                    AttributeAlias("中底材质", AttributeLanguage.ZH),
                    AttributeAlias("Midsole", AttributeLanguage.EN),
                    AttributeAlias("Midsole Material", AttributeLanguage.EN),
                    AttributeAlias("Midsole Foam", AttributeLanguage.EN)
                ),
                compareMode = AttributeCompareMode.TEXT_CASE_INSENSITIVE,
                displayOrder = 20
            ),
            AttributeDefinition(
                id = "stack_height_forefoot",
                label = "前掌厚度",
                englishName = "Forefoot Stack Height",
                valueType = AttributeValueType.NUMBER,
                standardUnit = AttributeUnit.MILLIMETER,
                acceptedUnits = listOf(AttributeUnit.CENTIMETER),
                aliases = listOf(
                    AttributeAlias("前掌厚度", AttributeLanguage.ZH),
                    AttributeAlias("前掌高度", AttributeLanguage.ZH),
                    AttributeAlias("前掌堆叠", AttributeLanguage.ZH),
                    AttributeAlias("Forefoot Stack", AttributeLanguage.EN),
                    AttributeAlias("Forefoot Stack Height", AttributeLanguage.EN),
                    AttributeAlias("Forefoot Height", AttributeLanguage.EN)
                ),
                compareMode = AttributeCompareMode.NUMERIC,
                displayOrder = 30
            ),
            AttributeDefinition(
                id = "stack_height_heel",
                label = "后跟厚度",
                englishName = "Heel Stack Height",
                valueType = AttributeValueType.NUMBER,
                standardUnit = AttributeUnit.MILLIMETER,
                acceptedUnits = listOf(AttributeUnit.CENTIMETER),
                aliases = listOf(
                    AttributeAlias("后跟厚度", AttributeLanguage.ZH),
                    AttributeAlias("后跟高度", AttributeLanguage.ZH),
                    AttributeAlias("后掌厚度", AttributeLanguage.ZH),
                    AttributeAlias("后掌高度", AttributeLanguage.ZH),
                    AttributeAlias("Heel Stack", AttributeLanguage.EN),
                    AttributeAlias("Heel Stack Height", AttributeLanguage.EN),
                    AttributeAlias("Heel Height", AttributeLanguage.EN)
                ),
                compareMode = AttributeCompareMode.NUMERIC,
                displayOrder = 40
            ),
            AttributeDefinition(
                id = "heel_drop",
                label = "鞋跟落差",
                englishName = "Heel Drop",
                valueType = AttributeValueType.NUMBER,
                standardUnit = AttributeUnit.MILLIMETER,
                acceptedUnits = listOf(AttributeUnit.CENTIMETER),
                aliases = listOf(
                    AttributeAlias("鞋跟落差", AttributeLanguage.ZH),
                    AttributeAlias("落差", AttributeLanguage.ZH),
                    AttributeAlias("前后落差", AttributeLanguage.ZH),
                    AttributeAlias("跟差", AttributeLanguage.ZH),
                    AttributeAlias("Drop", AttributeLanguage.EN),
                    AttributeAlias("Heel Drop", AttributeLanguage.EN),
                    AttributeAlias("Offset", AttributeLanguage.EN)
                ),
                compareMode = AttributeCompareMode.NUMERIC,
                displayOrder = 50
            ),
            AttributeDefinition(
                id = "upper_material",
                label = "鞋面材料",
                englishName = "Upper",
                valueType = AttributeValueType.TEXT,
                aliases = listOf(
                    AttributeAlias("鞋面材料", AttributeLanguage.ZH),
                    AttributeAlias("鞋面", AttributeLanguage.ZH),
                    AttributeAlias("鞋面材质", AttributeLanguage.ZH),
                    AttributeAlias("Upper", AttributeLanguage.EN),
                    AttributeAlias("Upper Material", AttributeLanguage.EN)
                ),
                compareMode = AttributeCompareMode.TEXT_CASE_INSENSITIVE,
                displayOrder = 60
            ),
            AttributeDefinition(
                id = "outsole_material",
                label = "外底材料",
                englishName = "Outsole",
                valueType = AttributeValueType.TEXT,
                aliases = listOf(
                    AttributeAlias("外底材料", AttributeLanguage.ZH),
                    AttributeAlias("外底", AttributeLanguage.ZH),
                    AttributeAlias("大底", AttributeLanguage.ZH),
                    AttributeAlias("大底材料", AttributeLanguage.ZH),
                    AttributeAlias("外底材质", AttributeLanguage.ZH),
                    AttributeAlias("Outsole", AttributeLanguage.EN),
                    AttributeAlias("Outsole Material", AttributeLanguage.EN)
                ),
                compareMode = AttributeCompareMode.TEXT_CASE_INSENSITIVE,
                displayOrder = 70
            ),
            AttributeDefinition(
                id = "carbon_plate",
                label = "碳板",
                englishName = "Carbon Plate",
                valueType = AttributeValueType.BOOLEAN,
                aliases = listOf(
                    AttributeAlias("碳板", AttributeLanguage.ZH),
                    AttributeAlias("是否碳板", AttributeLanguage.ZH),
                    AttributeAlias("碳纤维板", AttributeLanguage.ZH),
                    AttributeAlias("Carbon Plate", AttributeLanguage.EN),
                    AttributeAlias("Carbon Plate?", AttributeLanguage.EN),
                    AttributeAlias("Has Carbon Plate", AttributeLanguage.EN)
                ),
                compareMode = AttributeCompareMode.EXACT,
                displayOrder = 80
            ),
            AttributeDefinition(
                id = "shoe_type",
                label = "鞋款类型",
                englishName = "Shoe Type",
                valueType = AttributeValueType.ENUM,
                aliases = listOf(
                    AttributeAlias("鞋款类型", AttributeLanguage.ZH),
                    AttributeAlias("类型", AttributeLanguage.ZH),
                    AttributeAlias("定位", AttributeLanguage.ZH),
                    AttributeAlias("Shoe Type", AttributeLanguage.EN),
                    AttributeAlias("Type", AttributeLanguage.EN),
                    AttributeAlias("Category", AttributeLanguage.EN)
                ),
                options = listOf(
                    AttributeOption(
                        id = "race",
                        label = "竞速",
                        aliases = listOf("竞速", "比赛", "赛事", "race", "racing", "competition")
                    ),
                    AttributeOption(
                        id = "daily_trainer",
                        label = "日常训练",
                        aliases = listOf("日常训练", "训练", "慢跑", "daily", "daily trainer", "trainer")
                    ),
                    AttributeOption(
                        id = "trail",
                        label = "越野",
                        aliases = listOf("越野", "越野跑", "trail", "trail running")
                    ),
                    AttributeOption(
                        id = "stability",
                        label = "稳定支撑",
                        aliases = listOf("稳定", "稳定支撑", "支撑", "stability", "support")
                    ),
                    AttributeOption(
                        id = "neutral",
                        label = "缓震",
                        aliases = listOf("缓震", "中性", "neutral", "cushioned")
                    )
                ),
                compareMode = AttributeCompareMode.ENUM,
                displayOrder = 90
            )
        )
    )

    /** 全部已注册类别，顺序即编辑页的展示顺序。 */
    val all: List<CategoryDefinition> = listOf(runningShoes)

    fun category(categoryId: String?): CategoryDefinition? {
        val key = categoryId?.trim().orEmpty()
        if (key.isEmpty()) {
            return null
        }
        return all.firstOrNull { it.id == key }
    }

    /** 编辑页 / 详情页展示用：类别 ID -> 中文名；null 或未知返回「未分类」。 */
    fun labelOf(categoryId: String?): String =
        category(categoryId)?.label ?: CategorySelection.UNCATEGORIZED_LABEL
}

/**
 * 「未分类」的表达方式。
 *
 * 用 NULL 落库而不是空串或魔法字符串：老商品天然就是 NULL，迁移后无需回填，
 * 也就没有「批量改老数据」的风险。
 */
object CategorySelection {

    const val UNCATEGORIZED_LABEL = "未分类"

    /** 编辑页选项：第一项固定是「未分类」。 */
    val options: List<Pair<String?, String>> =
        listOf<Pair<String?, String>>(null to UNCATEGORIZED_LABEL) +
            CategoryRegistry.all.map { it.id to it.label }

    /** 落库前的规范化：未知 / 空 -> null。 */
    fun sanitize(categoryId: String?): String? = CategoryRegistry.category(categoryId)?.id
}
