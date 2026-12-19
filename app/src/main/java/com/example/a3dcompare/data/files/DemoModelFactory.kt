package com.example.a3dcompare.data.files

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.sqrt

/**
 * 首次安装时的示例模型生成器。
 *
 * 背景：工程内约 1.3 GB 的真实模型不能打进 APK，而「首次安装后模型目录为空」会让
 * 对比功能完全无法体验。这里用代码生成两个**体积很小、结构完全合法**的 glTF 2.0
 * 二进制模型（立方体 / 八面体），让用户在不导入文件、不联网的情况下也能立即试用
 * 双模型对比、三视图模式与相机同步。
 *
 * 它们是真实可渲染的几何体，不是伪造的业务数据；UI 上会明确标注「示例模型」。
 */
object DemoModelFactory {

    enum class DemoShape(val displayName: String) {
        CUBE("示例立方体"),
        OCTA("示例八面体")
    }

    private const val GLB_MAGIC = 0x46546C67
    private const val CHUNK_JSON = 0x4E4F534A
    private const val CHUNK_BIN = 0x004E4942

    fun suggestedName(shape: DemoShape): String = shape.displayName + "（本地生成）"

    /** 生成完整的 GLB 字节流。 */
    fun build(shape: DemoShape): ByteArray {
        return when (shape) {
            DemoShape.CUBE -> buildFromTriangles(
                name = "DemoCube",
                color = floatArrayOf(0.42f, 0.50f, 0.78f, 1f),
                triangles = cubeTriangles(0.6f)
            )

            DemoShape.OCTA -> buildFromTriangles(
                name = "DemoOctahedron",
                color = floatArrayOf(0.86f, 0.55f, 0.32f, 1f),
                triangles = octahedronTriangles(0.75f)
            )
        }
    }

    /** 立方体：6 个面 × 2 个三角形，每个三角形独立顶点以便生成平整法线。 */
    private fun cubeTriangles(half: Float): FloatArray {
        val v = arrayOf(
            floatArrayOf(-half, -half, -half), // 0
            floatArrayOf(half, -half, -half),  // 1
            floatArrayOf(half, half, -half),   // 2
            floatArrayOf(-half, half, -half),  // 3
            floatArrayOf(-half, -half, half),  // 4
            floatArrayOf(half, -half, half),   // 5
            floatArrayOf(half, half, half),    // 6
            floatArrayOf(-half, half, half)    // 7
        )
        val faces = arrayOf(
            intArrayOf(4, 5, 6), intArrayOf(4, 6, 7), // +Z
            intArrayOf(1, 0, 3), intArrayOf(1, 3, 2), // -Z
            intArrayOf(5, 1, 2), intArrayOf(5, 2, 6), // +X
            intArrayOf(0, 4, 7), intArrayOf(0, 7, 3), // -X
            intArrayOf(7, 6, 2), intArrayOf(7, 2, 3), // +Y
            intArrayOf(0, 1, 5), intArrayOf(0, 5, 4)  // -Y
        )
        return flatten(faces, v)
    }

    /** 八面体：8 个三角形，法线随面变化，便于观察法线视图。 */
    private fun octahedronTriangles(r: Float): FloatArray {
        val v = arrayOf(
            floatArrayOf(r, 0f, 0f),   // 0  +X
            floatArrayOf(0f, r, 0f),   // 1  +Y
            floatArrayOf(0f, 0f, r),   // 2  +Z
            floatArrayOf(-r, 0f, 0f),  // 3  -X
            floatArrayOf(0f, -r, 0f),  // 4  -Y
            floatArrayOf(0f, 0f, -r)   // 5  -Z
        )
        val faces = arrayOf(
            intArrayOf(0, 2, 1), intArrayOf(2, 3, 1), intArrayOf(3, 5, 1), intArrayOf(5, 0, 1),
            intArrayOf(2, 0, 4), intArrayOf(3, 2, 4), intArrayOf(5, 3, 4), intArrayOf(0, 5, 4)
        )
        return flatten(faces, v)
    }

    private fun flatten(faces: Array<IntArray>, vertices: Array<FloatArray>): FloatArray {
        val out = FloatArray(faces.size * 9)
        var cursor = 0
        for (face in faces) {
            for (index in face) {
                out[cursor++] = vertices[index][0]
                out[cursor++] = vertices[index][1]
                out[cursor++] = vertices[index][2]
            }
        }
        return out
    }

    /**
     * 把「三角形汤」编码为合法的 GLB：
     * 逐面计算法线 -> 写入 POSITION / NORMAL / indices 三个 accessor -> 组装 JSON 块与 BIN 块。
     */
    private fun buildFromTriangles(name: String, color: FloatArray, triangles: FloatArray): ByteArray {
        val vertexCount = triangles.size / 3
        val positions = FloatArray(vertexCount * 3)
        val normals = FloatArray(vertexCount * 3)

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE

        var index = 0
        while (index < triangles.size) {
            val ax = triangles[index]
            val ay = triangles[index + 1]
            val az = triangles[index + 2]
            val bx = triangles[index + 3]
            val by = triangles[index + 4]
            val bz = triangles[index + 5]
            val cx = triangles[index + 6]
            val cy = triangles[index + 7]
            val cz = triangles[index + 8]

            // 逐三角形计算面法线（局部变量而非在 lambda 内给 val 赋值，避免初始化分析问题）
            val e1x = bx - ax
            val e1y = by - ay
            val e1z = bz - az
            val e2x = cx - ax
            val e2y = cy - ay
            val e2z = cz - az

            var nx = e1y * e2z - e1z * e2y
            var ny = e1z * e2x - e1x * e2z
            var nz = e1x * e2y - e1y * e2x
            val length = sqrt(nx * nx + ny * ny + nz * nz)
            if (length > 1e-6f) {
                nx /= length
                ny /= length
                nz /= length
            } else {
                nx = 0f
                ny = 1f
                nz = 0f
            }

            val startVertex = index / 3
            for (offset in 0 until 3) {
                val vi = (startVertex + offset) * 3
                positions[vi] = triangles[index + offset * 3]
                positions[vi + 1] = triangles[index + offset * 3 + 1]
                positions[vi + 2] = triangles[index + offset * 3 + 2]
                normals[vi] = nx
                normals[vi + 1] = ny
                normals[vi + 2] = nz

                minX = minOf(minX, positions[vi])
                minY = minOf(minY, positions[vi + 1])
                minZ = minOf(minZ, positions[vi + 2])
                maxX = maxOf(maxX, positions[vi])
                maxY = maxOf(maxY, positions[vi + 1])
                maxZ = maxOf(maxZ, positions[vi + 2])
            }

            index += 9
        }

        val positionBytes = vertexCount * 3 * 4
        val normalBytes = vertexCount * 3 * 4
        val indexBytes = vertexCount * 2
        val indexPadded = (indexBytes + 3) / 4 * 4
        val binaryLength = positionBytes + normalBytes + indexPadded

        val binary = ByteBuffer.allocate(binaryLength).order(ByteOrder.LITTLE_ENDIAN)
        for (value in positions) binary.putFloat(value)
        for (value in normals) binary.putFloat(value)
        for (i in 0 until vertexCount) binary.putShort(i.toShort())
        while (binary.position() < binaryLength) binary.put(0.toByte())

        val json = buildJson(
            name = name,
            color = color,
            vertexCount = vertexCount,
            positionBytes = positionBytes,
            normalBytes = normalBytes,
            indexBytes = indexPadded,
            binaryLength = binaryLength,
            min = floatArrayOf(minX, minY, minZ),
            max = floatArrayOf(maxX, maxY, maxZ)
        )

        return assembleGlb(json.toByteArray(Charsets.UTF_8), binary.array())
    }

    private fun buildJson(
        name: String,
        color: FloatArray,
        vertexCount: Int,
        positionBytes: Int,
        normalBytes: Int,
        indexBytes: Int,
        binaryLength: Int,
        min: FloatArray,
        max: FloatArray
    ): String {
        fun f(value: Float): String = String.format(Locale.US, "%.5f", value)
        val minJson = "[${f(min[0])},${f(min[1])},${f(min[2])}]"
        val maxJson = "[${f(max[0])},${f(max[1])},${f(max[2])}]"
        val colorJson = "[${f(color[0])},${f(color[1])},${f(color[2])},${f(color[3])}]"

        return buildString {
            append("{")
            append("\"asset\":{\"version\":\"2.0\",\"generator\":\"3DCompare DemoModelFactory\"},")
            append("\"scene\":0,")
            append("\"scenes\":[{\"nodes\":[0]}],")
            append("\"nodes\":[{\"mesh\":0,\"name\":\"$name\"}],")
            append("\"meshes\":[{")
            append("\"name\":\"$name\",\"primitives\":[{")
            append("\"attributes\":{\"POSITION\":0,\"NORMAL\":1},\"indices\":2,\"material\":0")
            append("}]}],")
            append("\"materials\":[{")
            append("\"name\":\"${name}Material\",")
            append("\"doubleSided\":true,")
            append("\"pbrMetallicRoughness\":{")
            append("\"baseColorFactor\":$colorJson,")
            append("\"metallicFactor\":0.1,")
            append("\"roughnessFactor\":0.62")
            append("}}],")
            append("\"accessors\":[")
            append("{\"bufferView\":0,\"componentType\":5126,\"count\":$vertexCount,")
            append("\"type\":\"VEC3\",\"min\":$minJson,\"max\":$maxJson},")
            append("{\"bufferView\":1,\"componentType\":5126,\"count\":$vertexCount,\"type\":\"VEC3\"},")
            append("{\"bufferView\":2,\"componentType\":5123,\"count\":$vertexCount,\"type\":\"SCALAR\"}")
            append("],")
            append("\"bufferViews\":[")
            append("{\"buffer\":0,\"byteOffset\":0,\"byteLength\":$positionBytes,\"target\":34962},")
            append("{\"buffer\":0,\"byteOffset\":$positionBytes,\"byteLength\":$normalBytes,\"target\":34962},")
            append("{\"buffer\":0,\"byteOffset\":${positionBytes + normalBytes},")
            append("\"byteLength\":$indexBytes,\"target\":34963}")
            append("],")
            append("\"buffers\":[{\"byteLength\":$binaryLength}]")
            append("}")
        }
    }

    /** GLB 容器：12 字节头 + JSON 块（空格补齐）+ BIN 块（0 补齐）。 */
    private fun assembleGlb(json: ByteArray, binary: ByteArray): ByteArray {
        val jsonPadding = (4 - json.size % 4) % 4
        val binPadding = (4 - binary.size % 4) % 4
        val jsonChunkLength = json.size + jsonPadding
        val binChunkLength = binary.size + binPadding
        val total = 12 + 8 + jsonChunkLength + 8 + binChunkLength

        val buffer = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(GLB_MAGIC)
        buffer.putInt(2)
        buffer.putInt(total)

        buffer.putInt(jsonChunkLength)
        buffer.putInt(CHUNK_JSON)
        buffer.put(json)
        repeat(jsonPadding) { buffer.put(0x20.toByte()) }

        buffer.putInt(binChunkLength)
        buffer.putInt(CHUNK_BIN)
        buffer.put(binary)
        repeat(binPadding) { buffer.put(0.toByte()) }

        return buffer.array()
    }
}
