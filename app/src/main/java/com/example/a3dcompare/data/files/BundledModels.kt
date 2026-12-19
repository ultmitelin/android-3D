package com.example.a3dcompare.data.files

import com.example.a3dcompare.data.model.ModelFormat
import com.example.a3dcompare.data.model.ModelOrientation

/**
 * 随 APK 发布的内置真实模型清单。
 *
 * 与 [DemoModelFactory] 的区别：
 *  · DemoModelFactory 用代码生成极小的几何体，只保证「有东西可看」；
 *  · 这里是**项目里真实的三方 3D 生成结果**（Rodin / Pixal3D / 混元），
 *    体积经过挑选（每个 12~17 MB），首次启动时拷贝进私有目录，
 *    这样无需联网、无需导入文件就能直接体验双模型对比与三视图切换。
 *
 * 为什么不在启动时直接读 assets：3D 引擎只通过 `https://appassets…/models/…`
 * 访问私有目录，统一走一条路径可以避免「assets 里有、私有目录里没有」的两套逻辑。
 *
 * 想增减内置模型：
 *  1. 把真实 .glb 拷进 app/src/main/assets/bundled_models/，并重命名为 `<名字>.glbdat`
 *     （为什么改后缀：build.gradle 里的 `!*.glb` 会把所有 .glb 从 APK 中剔除，
 *      而 ignoreAssetsPatterns 只按文件名匹配，无法只排除大目录；改后缀是唯一可靠做法）
 *  2. 在下面的 [entries] 里加一条
 */
object BundledModels {

    /** 一条内置模型。 */
    data class Entry(
        /** assets 下的相对路径 */
        val assetPath: String,
        val displayName: String,
        val category: String,
        val note: String,
        val orientation: String? = null
    )

    /** 资产目录前缀，集中一处便于修改。 */
    private const val DIR = "bundled_models/"

    val entries: List<Entry> = listOf(
        Entry(
            assetPath = "${DIR}rodin-gen2.5-high.glbdat",
            displayName = "Rodin Gen2.5-High",
            category = "数码",
            note = "Rodin 高精度模式生成结果，三角面较多，适合观察法线细节"
        ),
        Entry(
            assetPath = "${DIR}pixal3d-gguf.glbdat",
            displayName = "Pixal3D（量化）",
            category = "鞋服",
            note = "Pixal3D 量化版本，体积小、加载快，适合低端设备对比"
        ),
        Entry(
            assetPath = "${DIR}hunyuan3d.glbdat",
            displayName = "混元 3D",
            category = "鞋服",
            note = "混元 3D 生成结果，贴图完整"
        )
    )

    /** 目前所有内置模型都是 GLB。 */
    val format: ModelFormat = ModelFormat.GLB

    /**
     * 规范化后的朝向；集中在这里做一次校验，避免把非法值写进数据库。
     * 这三个模型按原始引擎 PRESET 均无需额外旋转。
     */
    fun orientationOf(entry: Entry): String? = ModelOrientation.sanitize(entry.orientation)
}
