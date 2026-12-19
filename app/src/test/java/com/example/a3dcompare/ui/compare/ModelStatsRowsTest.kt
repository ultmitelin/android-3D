package com.example.a3dcompare.ui.compare

import com.example.a3dcompare.data.model.BoundingBoxStats
import com.example.a3dcompare.data.model.ModelStats
import com.example.a3dcompare.data.model.TextureStats
import com.example.a3dcompare.webengine.bridge.CompareSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 参数对照表的行构建测试。
 *
 * 这里的断言重点不是「排版」，而是三条产品约定：
 *  1. 拿不到的指标必须显示「暂不可用」，不能被 0 顶替；
 *  2. 差异列只描述「谁更大、大多少」，不下「谁更好」的结论；
 *  3. 估算值（Draw Calls）必须带 ≈ 前缀，不能伪装成实测数据。
 */
class ModelStatsRowsTest {

    private fun stats(
        triangles: Long? = null,
        vertices: Long? = null,
        uniqueVertices: Long? = null,
        meshCount: Int? = null,
        nodeCount: Int? = null,
        materialCount: Int? = null,
        textureCount: Int? = null,
        fileSize: Long? = null,
        texturePixels: Long? = null,
        box: BoundingBoxStats? = null,
        area: Double? = null,
        drawCalls: Int? = null,
        drawCallsExact: Boolean = false,
        hasAnimation: Boolean = false,
        hasSkeleton: Boolean = false,
        textures: List<TextureStats> = emptyList()
    ) = ModelStats(
        vertexCount = vertices,
        uniqueVertexCount = uniqueVertices,
        triangleCount = triangles,
        meshCount = meshCount,
        nodeCount = nodeCount,
        materialCount = materialCount,
        textureCount = textureCount,
        fileSizeBytes = fileSize,
        textureTotalPixels = texturePixels,
        boundingBox = box,
        surfaceArea = area,
        drawCalls = drawCalls,
        drawCallsExact = drawCallsExact,
        hasAnimation = hasAnimation,
        hasSkeleton = hasSkeleton,
        textures = textures
    )

    private fun rowsOf(a: ModelStats?, b: ModelStats?): List<StatsRow> = buildStatsRows(a, b)

    private fun List<StatsRow>.row(label: String): StatsRow =
        first { it.label == label }

    @Test
    fun `missing values are reported as unavailable not zero`() {
        val a = stats(triangles = 1000)
        val rows = rowsOf(a, null)

        assertEquals("1.0k", rows.row("三角面").a)
        assertEquals("暂不可用", rows.row("三角面").b)
        // 两边都没有数据时差异列必须留空，不能编一个差值出来
        assertEquals("", rows.row("三角面").delta)
        assertEquals("暂不可用", rows.row("材质").a)
        assertEquals("暂不可用", rows.row("文件大小").b)
    }

    @Test
    fun `delta points at the larger side without judging quality`() {
        val a = stats(triangles = 25_000)
        val b = stats(triangles = 48_000)

        val row = rowsOf(a, b).row("三角面")

        assertEquals("25.0k", row.a)
        assertEquals("48.0k", row.b)
        assertEquals("B +92%", row.delta)
        assertEquals(CompareSlot.B, row.larger)
    }

    @Test
    fun `equal values report identical and highlight nothing`() {
        val row = rowsOf(stats(materialCount = 5), stats(materialCount = 5)).row("材质")

        assertEquals("相同", row.delta)
        assertNull(row.larger)
    }

    @Test
    fun `bounding box is a vector so it has no delta`() {
        val a = stats(box = BoundingBoxStats(120.0, 80.0, 45.0))
        val b = stats(box = BoundingBoxStats(60.0, 10.0, 200.0))

        val row = rowsOf(a, b).row("包围盒 (XYZ)")

        assertEquals("120.00 × 80.00 × 45.00", row.a)
        assertEquals("", row.delta)
        assertNull(row.larger)
    }

    @Test
    fun `draw calls are marked as estimates`() {
        val estimated = rowsOf(stats(drawCalls = 24), null).row("Draw Calls")
        assertEquals("≈ 24", estimated.a)

        val exact = rowsOf(stats(drawCalls = 24, drawCallsExact = true), null).row("Draw Calls")
        assertEquals("24", exact.a)
    }

    @Test
    fun `surface area uses model units squared`() {
        val row = rowsOf(stats(area = 1234.5678), stats(area = 12.3)).row("表面积")

        assertEquals("1235 单位²", row.a)
        assertEquals("12.30 单位²", row.b)
        assertEquals("A +9937%", row.delta)
    }

    @Test
    fun `main texture shows the largest resolution`() {
        val model = stats(
            textures = listOf(
                TextureStats("map", 512, 512),
                TextureStats("normalMap", 2048, 2048),
                TextureStats("pending", null, null)
            )
        )

        assertEquals("2048×2048", rowsOf(model, null).row("主贴图").a)
        assertEquals("暂不可用", rowsOf(model, null).row("主贴图").b)
    }

    @Test
    fun `flags row reports animation and skeleton`() {
        val animated = stats(hasAnimation = true, hasSkeleton = false)
        assertEquals("有 / 无", rowsOf(animated, null).row("动画 / 骨骼").a)
    }

    @Test
    fun `optional rows disappear when the model has no such primitives`() {
        val plain = rowsOf(stats(triangles = 10), null).map { it.label }

        assertTrue(plain.none { it == "实例数" })
        assertTrue(plain.none { it == "Points 对象" })
        assertTrue(plain.none { it == "Lines 对象" })
    }

    @Test
    fun `instanced and point rows appear when present`() {
        val model = ModelStats(
            triangleCount = 10,
            instanceCount = 64,
            pointCount = 2,
            lineCount = 1
        )
        val labels = rowsOf(model, null).map { it.label }

        assertTrue(labels.contains("实例数"))
        assertTrue(labels.contains("Points 对象"))
        assertTrue(labels.contains("Lines 对象"))
    }
}
