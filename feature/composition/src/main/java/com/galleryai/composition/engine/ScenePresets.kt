package com.galleryai.composition.engine

/**
 * M6:题材预设(《构图与取舍》规则库 scene_presets)。
 *
 * 七个题材各有推荐画幅——题材判定结果直接改变候选生成器的画幅优先级
 * 与推荐排序的小幅加分,让"人像偏竖幅、风光偏横幅"成为引擎行为而非偶然。
 *
 * 判定为纯函数(输入 SceneStats),图像统计由 ComposeEngine 采样喂入,
 * 方便 JVM 单测。动物/花卉微距无可靠判据,仅保留预设定义暂不参与自动判定。
 */
enum class SceneType(val displayName: String) {
    GENERAL("通用"),
    LANDSCAPE("风光"),
    PORTRAIT("人像"),
    ARCHITECTURE("建筑"),
    ANIMAL("动物"),
    FLOWER_MACRO("花卉/微距"),
    STREET("街拍"),
    MINIMAL("极简"),
}

/** 图像统计特征(全部 0..1),由引擎在低分辨率采样图上计算。 */
data class SceneStats(
    val faceCount: Int,
    val maxFaceArea: Float,     // 最大人脸面积 / 全图面积
    val greenRatio: Float,      // 植被色占比(色相 60~170°,低饱和排除)
    val skyRatio: Float,        // 天空占比(上部 40% 的亮蓝/亮白区)
    val flatRatio: Float,       // 平坦像素占比(局部对比 < 6/255)
    val symmetry: Float,        // 左右镜像亮度相似度(0..1,1 = 完全对称)
)

object ScenePresets {

    /**
     * 题材判定决策树(按证据强度排序):
     * 1. 大脸(≥1.5% 画面)→ 人像——脸是最强的题材证据;
     * 2. 多张小脸 → 街拍/纪实;
     * 3. 植被或天空占比高 → 风光;
     * 4. 高镜像对称 → 建筑;
     * 5. 大面积平坦 → 极简;
     * 6. 其余 → 通用(维持既有画幅偏好)。
     */
    fun classify(s: SceneStats): SceneType = when {
        s.faceCount > 0 && s.maxFaceArea >= 0.015f -> SceneType.PORTRAIT
        s.faceCount >= 3 -> SceneType.STREET
        s.greenRatio > 0.22f || s.skyRatio > 0.28f -> SceneType.LANDSCAPE
        s.symmetry > 0.80f -> SceneType.ARCHITECTURE
        s.flatRatio > 0.60f -> SceneType.MINIMAL
        else -> SceneType.GENERAL
    }

    /**
     * 题材推荐画幅(与规则库 scene_presets.aspect_ratios 对齐,
     * 收敛到候选生成器已有的画幅标签)。通用题材 = 现行用户偏好(4:3/3:2)。
     */
    fun preferredAspects(scene: SceneType): Set<String> = when (scene) {
        SceneType.PORTRAIT -> setOf("3:4", "2:3", "9:16")
        SceneType.LANDSCAPE -> setOf("3:2", "4:3", "16:9")
        SceneType.ARCHITECTURE -> setOf("2:3", "3:4", "1:1")
        SceneType.STREET -> setOf("3:2", "4:3", "2:3")
        SceneType.MINIMAL -> setOf("1:1", "4:3", "16:9")
        SceneType.ANIMAL -> setOf("3:2", "4:3", "2:3")
        SceneType.FLOWER_MACRO -> setOf("1:1", "4:3")
        SceneType.GENERAL -> setOf("4:3", "3:2")
    }

    /** 方形画幅提权门限:左右镜像亮度相似度(与 [classify] 用的是同一把尺)。 */
    const val SQUARE_SYMMETRY_THRESHOLD = 0.75f

    /**
     * §2.3 画幅动态提权:在题材基线之上,按**这张图自己的几何证据**追加画幅。
     *
     * 静态预设的问题是它只看题材标签——「通用」题材里明明有一张韦斯·安德森式的
     * 中心对称建筑,以及一张一眼电影感的海岸线,两者都会只拿到 4:3 / 3:2 的
     * 常规枚举,永远试不到 1:1 与 16:9。画幅是最廉价的"高级感"来源(改画幅不用
     * 改内容),却因为候选生成器的静态表被整类跳过了。
     *
     * 两条提权:
     * - **1:1**(哈苏/禄来中画幅的仪式感):强镜像对称,或极简。方形天生收拢
     *   视线向中心,消掉横竖方向感,对称建筑与极简小品最吃这一口。
     * - **16:9**(电影感):检出明确地平线,或「风光」题材 + 原图横构图。削掉
     *   冗余天地、拉长水平视觉动线。
     *
     * **16:9 额外要求原图为横构图**:竖图里裁 16:9 是一条细扁带,既不电影也不
     * 实用,只会白占候选名额(方案原稿未写这条约束,这里按几何常识收紧)。
     *
     * 提权只影响"享密集网格 + 排序微激励"的画幅集合,不改任何评分轴——因此
     * 不会动构图评分指纹,只是让评分器有机会看到这两种画幅。
     *
     * [symmetry] 用 [SceneStats.symmetry](96px 镜像亮度差),不用构图 12 轴里的
     * `horizonSymmetry`:候选生成发生在原图规则评分之前,拿不到后者。
     * [horizonY] < 0 表示未检出。
     */
    fun dynamicPreferredAspects(
        scene: SceneType,
        symmetry: Float,
        horizonY: Float,
        imageIsLandscape: Boolean,
    ): Set<String> {
        val out = preferredAspects(scene).toMutableSet()
        if (symmetry >= SQUARE_SYMMETRY_THRESHOLD || scene == SceneType.MINIMAL) {
            out.add("1:1")
        }
        if (imageIsLandscape && (horizonY > 0f || scene == SceneType.LANDSCAPE)) {
            out.add("16:9")
        }
        return out
    }
}
