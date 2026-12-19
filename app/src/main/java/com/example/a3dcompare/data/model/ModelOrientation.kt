package com.example.a3dcompare.data.model

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/**
 * model-viewer `orientation` 属性的取值（形如 `"0deg 0deg 90deg"`）。
 *
 * 为什么需要这一层：
 *  · 原始网页引擎（3d-model-comparison.html）的 PRESET 中，部分第三方生成模型的朝向
 *    是错的（典型例子：Tripo 生成的模型需要额外偏航 90°），原页面用
 *    `card.dataset.orientation` 承载这个修正值；
 *  · 迁移到原生 App 后，这个值必须随模型元数据一起持久化，否则用户在 App 里
 *    看到的模型朝向会和原网页不一致；
 *  · 该字符串最终会被写进 HTML 属性，因此**必须在进入引擎前做白名单校验**，
 *    避免把任意文本（例如脚本片段）透传到 WebView。
 */
object ModelOrientation {

    /** 零旋转，等价于不设置 orientation。 */
    const val ZERO = "0deg 0deg 0deg"

    /**
     * 只接受「三个数字，每个后面可选 deg」的形式。
     * 数字最多 4 位整数位 + 小数，杜绝超长字符串与非法字符。
     */
    private val PATTERN = Regex(
        "^\\s*(-?\\d{1,4}(?:\\.\\d+)?)\\s*(?:deg)?\\s+" +
            "(-?\\d{1,4}(?:\\.\\d+)?)\\s*(?:deg)?\\s+" +
            "(-?\\d{1,4}(?:\\.\\d+)?)\\s*(?:deg)?\\s*$",
        RegexOption.IGNORE_CASE
    )

    /**
     * 归一化为引擎可接受的三元组。
     *
     * @return 规范化后的字符串；空白、非法格式、或等价于零旋转时返回 null，
     *         表示「不设置 orientation」。
     */
    fun sanitize(raw: String?): String? {
        val degrees = parse(raw) ?: return null
        if (degrees.all { abs(it) < EPSILON }) {
            return null
        }
        return degrees.joinToString(separator = " ") { format(it) }
    }

    /** 是否是一个合法的、非零的朝向值。 */
    fun isValid(raw: String?): Boolean = sanitize(raw) != null

    /**
     * 在当前朝向基础上叠加偏航（Y 轴）旋转。
     *
     * 用途：模型库里「Y 轴 +90°」按钮——用户导入的三方模型摆歪了，一次点击就能掰正，
     * 不必记住 `0deg 0deg 90deg` 这种写法。非法输入按零旋转处理。
     */
    fun rotateYaw(current: String?, degrees: Float): String {
        val base = parse(current) ?: listOf(0f, 0f, 0f)
        val yaw = normalize(base[2] + degrees)
        return listOf(base[0], base[1], yaw).joinToString(separator = " ") { format(it) }
    }

    /** 解析为 [x, y, z] 三个已归一化到 [0, 360) 的角度；非法输入返回 null。 */
    private fun parse(raw: String?): List<Float>? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) {
            return null
        }
        val match = PATTERN.matchEntire(value) ?: return null
        val degrees = ArrayList<Float>(3)
        for (index in 1..3) {
            val number = match.groupValues[index].toFloatOrNull() ?: return null
            if (number.isNaN() || number.isInfinite()) {
                return null
            }
            degrees += normalize(number)
        }
        return degrees
    }

    /** 把任意角度折算到 [0, 360)。 */
    private fun normalize(degrees: Float): Float {
        if (abs(degrees) < EPSILON) {
            return 0f
        }
        val wrapped = degrees % 360f
        return if (wrapped < 0f) wrapped + 360f else wrapped
    }

    private fun format(degrees: Float): String {
        val text = if (degrees == floor(degrees)) {
            degrees.toInt().toString()
        } else {
            String.format(Locale.US, "%.3f", degrees).trimEnd('0').trimEnd('.')
        }
        return "${text}deg"
    }

    private const val EPSILON = 1e-3f
}
