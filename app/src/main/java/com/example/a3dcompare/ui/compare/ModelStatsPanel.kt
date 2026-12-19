package com.example.a3dcompare.ui.compare

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.a3dcompare.core.Formatters
import com.example.a3dcompare.data.model.ModelStats
import com.example.a3dcompare.webengine.bridge.CompareSlot

/** 无法可靠获取时统一显示这个文案，绝不用 0 或「-」冒充数据。 */
private const val UNAVAILABLE = "暂不可用"

/**
 * 模型参数面板：贴在图片区与工具条下方，A / B 同屏对照。
 *
 * 为什么默认展开：
 *   信息区现在是图片区下方的**一长页**（外层统一纵向滚动），直接铺开完整参数表、
 *   向下滑即可看全部，不用先点「展开对比」；
 *   收起态仍保留（两行速览），想多留空间时可用。
 *   表格本身不再内部滚动，避免与外层长页抢手势。
 *
 * 数据来源是 [CompareUiState.statsA] / [CompareUiState.statsB]，由 Three.js 侧统计后经
 * `modelStats` 事件回传。null 只表示「还没到 / 统计失败」，与「值为 0」严格区分。
 */
@Composable
fun ModelStatsPanel(
    state: CompareUiState,
    modifier: Modifier = Modifier,
    /**
     * 展开态表格的最大高度。
     *
     * null 表示「不在这里限高、也不在这里滚动」——交给外层滚动容器（商品对比模式把
     * 商品面板和模型参数放在同一个可滑动区域里，嵌套滚动会让手势互相抢，所以由外层统一管）。
     */
    statsTableMaxHeight: Dp? = 240.dp
) {
    val hasA = state.modelA != null
    val hasB = state.modelB != null
    if (!hasA && !hasB) {
        return
    }

    var expanded by rememberSaveable { mutableStateOf(true) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "模型参数",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.width(8.dp))
            // 只有「已选了模型但参数还没到」才算分析中；空槽位不该让标题一直转圈
            val pending = ((state.modelA != null) && (state.statsA == null)) ||
                ((state.modelB != null) && (state.statsB == null))
            if (pending) {
                Text(
                    text = "分析中…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = if (expanded) "收起" else "展开对比",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }

        if (expanded) {
            StatsTable(
                state = state,
                modifier = Modifier
                    .then(
                        if (statsTableMaxHeight != null) {
                            Modifier.heightIn(max = statsTableMaxHeight)
                        } else {
                            Modifier
                        }
                    )
                    .then(
                        if (statsTableMaxHeight != null) {
                            Modifier.verticalScroll(rememberScrollState())
                        } else {
                            Modifier
                        }
                    )
                    .padding(bottom = 8.dp)
            )
        } else {
            Column(
                modifier = Modifier.padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                SummaryLine("A", hasA, state.slotA, state.statsA)
                SummaryLine("B", hasB, state.slotB, state.statsB)
            }
        }
    }
}

/* ------------------------------------------------------------------ */
/* 折叠态：速览                                                        */
/* ------------------------------------------------------------------ */

@Composable
private fun SummaryLine(
    label: String,
    present: Boolean,
    slotState: SlotUiState,
    stats: ModelStats?
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = summaryText(present, slotState, stats),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun summaryText(present: Boolean, slotState: SlotUiState, stats: ModelStats?): String =
    when {
        !present -> "未选择模型"
        // 引擎明确回报「没分析到场景」：这不是「还在转圈」，必须说清楚
        stats != null && !stats.available -> "引擎未提供参数"
        stats != null -> buildCompactSummary(stats)
        slotState is SlotUiState.Error -> "参数$UNAVAILABLE"
        else -> "分析中…"
    }

private fun buildCompactSummary(stats: ModelStats): String {
    val parts = mutableListOf<String>()
    stats.triangleCount?.let { parts += "三角 ${Formatters.compactCount(it)}" }
    stats.vertexCount?.let { parts += "顶点 ${Formatters.compactCount(it)}" }
    stats.materialCount?.let { parts += "材质 $it" }
    stats.textureCount?.let { parts += "纹理 $it" }
    if (parts.isEmpty()) {
        return "未取得可用参数"
    }
    return parts.joinToString(" · ")
}

/* ------------------------------------------------------------------ */
/* 展开态：A / B 对照表                                                */
/* ------------------------------------------------------------------ */

@Composable
private fun StatsTable(state: CompareUiState, modifier: Modifier = Modifier) {
    val rows = buildStatsRows(state.statsA, state.statsB)

    Column(modifier = modifier) {
        TableHeader()
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

        val missingA = (state.modelA != null) && (state.statsA == null)
        val missingB = (state.modelB != null) && (state.statsB == null)
        if (missingA || missingB) {
            Text(
                text = buildString {
                    append("正在分析 ")
                    if (missingA) append("A")
                    if (missingA && missingB) append(" / ")
                    if (missingB) append("B")
                    append(" 的几何与材质参数…")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(vertical = 6.dp)
            )
        }

        val unavailable = listOfNotNull(
            "A".takeIf { state.modelA != null && state.statsA?.available == false },
            "B".takeIf { state.modelB != null && state.statsB?.available == false }
        )
        if (unavailable.isNotEmpty()) {
            Text(
                text = "引擎未能读取 ${unavailable.joinToString(" / ")} 的场景，参数暂不可用。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(vertical = 6.dp)
            )
        }

        rows.forEach { row ->
            StatsTableRow(row)
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = "长度单位为模型单位（glTF 无物理单位）；Draw Calls 按几何结构推导，可能因剔除而偏大。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (state.statsA?.truncated == true || state.statsB?.truncated == true) {
            Text(
                text = "表面积因模型面数超出计算预算未统计。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TableHeader() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "参数",
            modifier = Modifier.weight(LABEL_WEIGHT),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = "A",
            modifier = Modifier.weight(VALUE_WEIGHT),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.End
        )
        Text(
            text = "B",
            modifier = Modifier.weight(VALUE_WEIGHT),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.End
        )
        Text(
            text = "差异",
            modifier = Modifier.weight(DELTA_WEIGHT),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End
        )
    }
}

@Composable
private fun StatsTableRow(row: StatsRow) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = row.label,
            modifier = Modifier.weight(LABEL_WEIGHT),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        ValueCell(row.a, row.larger == CompareSlot.A)
        ValueCell(row.b, row.larger == CompareSlot.B)
        Text(
            text = row.delta,
            modifier = Modifier.weight(DELTA_WEIGHT),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End
        )
    }
}

@Composable
private fun RowScope.ValueCell(text: String, highlight: Boolean) {
    Text(
        text = text,
        modifier = Modifier.weight(VALUE_WEIGHT),
        style = MaterialTheme.typography.bodySmall,
        fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Normal,
        color = if (highlight) {
            MaterialTheme.colorScheme.tertiary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.End
    )
}

private const val LABEL_WEIGHT = 1.05f
private const val VALUE_WEIGHT = 1f
private const val DELTA_WEIGHT = 0.8f

/* ------------------------------------------------------------------ */
/* 行数据构建                                                          */
/* ------------------------------------------------------------------ */

/** 表格中的一行；internal 便于单元测试直接断言行内容。 */
internal data class StatsRow(
    val label: String,
    val a: String,
    val b: String,
    val delta: String = "",
    /** 数值较大的一侧，用于轻微高亮；null 表示两边相同或不可比。 */
    val larger: CompareSlot? = null
)

internal fun buildStatsRows(a: ModelStats?, b: ModelStats?): List<StatsRow> = buildList {
    add(countRow("三角面", a?.triangleCount, b?.triangleCount))
    add(countRow("顶点", a?.vertexCount, b?.vertexCount))
    add(countRow("唯一顶点", a?.uniqueVertexCount, b?.uniqueVertexCount))

    add(intRow("Mesh", a?.meshCount, b?.meshCount))
    add(intRow("节点", a?.nodeCount, b?.nodeCount))

    add(intRow("材质", a?.materialCount, b?.materialCount))
    add(intRow("纹理", a?.textureCount, b?.textureCount))
    add(textureResolutionRow(a, b))

    add(sizeRow(a?.fileSizeBytes, b?.fileSizeBytes))
    add(countRow("纹理像素", a?.textureTotalPixels, b?.textureTotalPixels))
    add(boundingBoxRow(a, b))
    add(areaRow(a, b))
    add(drawCallRow(a, b))
    add(flagsRow(a, b))

    if ((a?.instanceCount ?: 0L) > 0L || (b?.instanceCount ?: 0L) > 0L) {
        add(countRow("实例数", a?.instanceCount, b?.instanceCount))
    }
    if ((a?.pointCount ?: 0) > 0 || (b?.pointCount ?: 0) > 0) {
        add(intRow("Points 对象", a?.pointCount, b?.pointCount))
    }
    if ((a?.lineCount ?: 0) > 0 || (b?.lineCount ?: 0) > 0) {
        add(intRow("Lines 对象", a?.lineCount, b?.lineCount))
    }
}

private fun countRow(label: String, a: Long?, b: Long?): StatsRow {
    val (delta, larger) = deltaOf(a?.toDouble(), b?.toDouble())
    return StatsRow(
        label = label,
        a = a?.let { Formatters.compactCount(it) } ?: UNAVAILABLE,
        b = b?.let { Formatters.compactCount(it) } ?: UNAVAILABLE,
        delta = delta,
        larger = larger
    )
}

private fun intRow(label: String, a: Int?, b: Int?): StatsRow {
    val (delta, larger) = deltaOf(a?.toDouble(), b?.toDouble())
    return StatsRow(
        label = label,
        a = a?.toString() ?: UNAVAILABLE,
        b = b?.toString() ?: UNAVAILABLE,
        delta = delta,
        larger = larger
    )
}

private fun sizeRow(a: Long?, b: Long?): StatsRow {
    val (delta, larger) = deltaOf(a?.toDouble(), b?.toDouble())
    return StatsRow(
        label = "文件大小",
        a = a?.let { Formatters.fileSize(it) } ?: UNAVAILABLE,
        b = b?.let { Formatters.fileSize(it) } ?: UNAVAILABLE,
        delta = delta,
        larger = larger
    )
}

private fun areaRow(a: ModelStats?, b: ModelStats?): StatsRow {
    val areaA = a?.surfaceArea
    val areaB = b?.surfaceArea
    val (delta, larger) = deltaOf(areaA, areaB)
    return StatsRow(
        label = "表面积",
        a = areaA?.let { "${Formatters.dimension(it)} 单位²" } ?: UNAVAILABLE,
        b = areaB?.let { "${Formatters.dimension(it)} 单位²" } ?: UNAVAILABLE,
        delta = delta,
        larger = larger
    )
}

private fun boundingBoxRow(a: ModelStats?, b: ModelStats?): StatsRow {
    fun format(stats: ModelStats?): String {
        val box = stats?.boundingBox ?: return UNAVAILABLE
        return listOf(box.x, box.y, box.z).joinToString(" × ") { Formatters.dimension(it) }
    }

    // 包围盒是三维向量，比较大小没有意义，因此不计算差值
    return StatsRow(label = "包围盒 (XYZ)", a = format(a), b = format(b))
}

private fun drawCallRow(a: ModelStats?, b: ModelStats?): StatsRow {
    fun format(stats: ModelStats?): String {
        val calls = stats?.drawCalls ?: return UNAVAILABLE
        // 非精确值用 ≈ 明确标出，避免被当成渲染器实测数据
        return if (stats.drawCallsExact) calls.toString() else "≈ $calls"
    }

    val (delta, larger) = deltaOf(a?.drawCalls?.toDouble(), b?.drawCalls?.toDouble())
    return StatsRow("Draw Calls", format(a), format(b), delta, larger)
}

private fun textureResolutionRow(a: ModelStats?, b: ModelStats?): StatsRow {
    fun format(stats: ModelStats?): String {
        if (stats == null) return UNAVAILABLE
        val texture = stats.largestTexture ?: return UNAVAILABLE
        return "${texture.width}×${texture.height}"
    }

    return StatsRow("主贴图", format(a), format(b))
}

private fun flagsRow(a: ModelStats?, b: ModelStats?): StatsRow {
    fun format(stats: ModelStats?): String {
        if (stats == null) return UNAVAILABLE
        val animation = if (stats.hasAnimation) "有" else "无"
        val skeleton = if (stats.hasSkeleton) "有" else "无"
        return "$animation / $skeleton"
    }

    return StatsRow("动画 / 骨骼", format(a), format(b))
}

/**
 * 计算「谁更大、大多少」。
 *
 * 刻意不判定「谁更好」：三角面多可能是更精细，也可能只是没优化，
 * 由一个通用规则替用户下结论会误导。这里只描述客观差异。
 */
private fun deltaOf(a: Double?, b: Double?): Pair<String, CompareSlot?> {
    if (a == null || b == null) {
        return "" to null
    }
    if (a == b) {
        return "相同" to null
    }
    val larger = if (a > b) CompareSlot.A else CompareSlot.B
    val small = minOf(a, b)
    val big = maxOf(a, b)
    val percent = if (small > 0.0) (big - small) / small * 100.0 else Double.POSITIVE_INFINITY
    val text = if (percent.isFinite() && percent > 0.0) {
        "${larger.wire} +${percent.toInt()}%"
    } else {
        "${larger.wire} 更多"
    }
    return text to larger
}
