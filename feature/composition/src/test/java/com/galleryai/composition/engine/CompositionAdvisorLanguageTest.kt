package com.galleryai.composition.engine

import com.galleryai.composition.model.CompositionScore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 离线点评接入构图语言后的回归测试(纯 JVM,advisor 不碰 Android 框架)。
 *
 * 钉死两条最容易退化的口径:
 * 1. **主体撑满时的切边不再一律定罪**——《电影镜头设计》第十五章的开放式构图
 *    是有效语言,旧实现把它和"没管住边缘"同罪。
 * 2. **景别与影调两端的判据确实接上了**——参数传到底,文案才会出现在点评里。
 */
class CompositionAdvisorLanguageTest {

    private val advisor = CompositionAdvisor()

    /** 底子干净的评分:各轴都高,确保新判据不被其他病灶挤到 take(4) 之外。 */
    private fun cleanScore(boundary: Float = 0.85f) = CompositionScore(
        ruleOfThirds = 0.80f,
        goldenRatio = 0.80f,
        visualBalance = 0.80f,
        subjectIsolation = 0.80f,
        colorHarmony = 0.80f,
        boundarySimplicity = boundary,
        technicalQuality = 0.80f,
        horizonSymmetry = 0.90f,
        horizonPosition = 0.50f,
        negativeSpace = 0.50f,
        leadingLines = 0.60f,
        sharpness = 0.80f,
        noiseFree = 0.90f,
        exposure = 0.80f,
        horizon = 0.90f,
        symmetry = 0.90f,
    )

    private fun critique(
        score: CompositionScore,
        area: Float? = null,
        shadow: Float = 0f,
        highlight: Float = 0f,
        brightness: Float = 0.50f,
    ) = advisor.critiqueOriginal(
        subjectX = 0.33f,
        subjectY = 0.33f,
        composition = score,
        nima = 6.0f,
        aspectLabel = "4:3",
        overall = 72,
        brightness = brightness,
        faceCount = 0,
        edgeFace = false,
        subjectAreaFraction = area,
        shadowClip = shadow,
        highlightClip = highlight,
    )

    @Test
    fun closeUpWithCutEdgesIsTreatedAsOpenFraming() {
        val c = critique(cleanScore(boundary = 0.20f), area = 0.50f)
        // 不给"边界"定罪,而是提出开放式构图的可能
        assertFalse(
            "主体占 50% 时不该再拿边界简洁度定罪:" + c.weaknesses,
            c.weaknesses.any { it.contains("边界") },
        )
        assertTrue(
            "应提示开放式构图:" + c.suggestions,
            c.suggestions.any { it.contains("切断") || it.contains("写实") },
        )
    }

    @Test
    fun smallSubjectInWideShotIsCalledOut() {
        val c = critique(cleanScore(), area = 0.02f)
        assertTrue("远景应被点名:" + c.weaknesses, c.weaknesses.any { it.contains("远景") })
        assertTrue(
            "应给出走近/长焦的动作:" + c.suggestions,
            c.suggestions.any { it.contains("长焦") },
        )
    }

    @Test
    fun clumpedHighlightsAreCalledOut() {
        // 平均亮度正常(0.50),但高光成片 30% —— 均值看不出这种塌陷
        val c = critique(cleanScore(), highlight = 0.30f, brightness = 0.50f)
        assertTrue("高光成片应被点名:" + c.weaknesses, c.weaknesses.any { it.contains("亮部") })
    }

    @Test
    fun clumpedShadowsAreCalledOut() {
        val c = critique(cleanScore(), shadow = 0.45f, brightness = 0.50f)
        assertTrue("暗部成片应被点名:" + c.weaknesses, c.weaknesses.any { it.contains("暗部") })
    }

    @Test
    fun midShotProducesNoScaleComplaint() {
        val c = critique(cleanScore(), area = 0.20f)
        assertFalse("中景不该被景别判据打扰:" + c.weaknesses, c.weaknesses.any { it.contains("远景") })
    }

    /**
     * 纵深成立时不能再出现"纵深没有展开"的自相矛盾说法(vc170 加轴之后才可能踩到)。
     *
     * 旧文案池里 `isolationWeak` 有一条「前景、主体、背景挤在同一层，纵深没有展开，
     * 画面是平的」——它由隔离度触发,却断言了纵深。纵深轴上线后,一张近实远虚
     * 但主体轮廓融进背景的照片,会被同时告知"有纵深"和"纵深没展开"。
     */
    @Test
    fun strongDepthSuppressesFlatPictureClaim() {
        val c = critique(cleanScore().copy(subjectIsolation = 0.20f, depthLayering = 0.85f))
        val text = (c.weaknesses + c.suggestions).joinToString(" | ")
        assertFalse("纵深成立时不许说'纵深没有展开':$text", text.contains("纵深没有展开"))
        assertFalse("也不许说'挤在同一层':$text", text.contains("挤在同一层"))
        assertTrue("应改口指出真正的问题(明暗对比):$text", text.contains("明暗对比"))
    }

    /**
     * 影调层次低 ≠ 发灰:直方图分不开"平光"和"极简"。
     *
     * 2026-11-07 离线复算踩出来的:基准图 img_12 是蓝天上的一轮月亮,
     * tonalStructure = 0.164(峰值 bin 占 97%)——这是**刻意的极简**,
     * 而初版文案会判它"画面读起来是闷的",直接冤枉一张正面例子。
     * 所以措辞必须是"报事实 + 两类解释 + 条件动作",不许下结论。
     */
    @Test
    fun lowTonalRangeIsReportedWithoutVerdict() {
        val c = critique(cleanScore().copy(tonalStructure = 0.15f))
        assertTrue("应报出影调层次:" + c.weaknesses, c.weaknesses.any { it.contains("影调层次") })
        assertTrue(
            "必须带'刻意'这类条件从句,不许直接定罪:" + c.weaknesses,
            c.weaknesses.any { it.contains("影调层次") && it.contains("刻意") },
        )
        assertTrue(
            "动作建议也必须是条件句:" + c.suggestions,
            c.suggestions.any { it.contains("刻意") },
        )
    }

    @Test
    fun midLowVerdictAvoidsReshootContradictionWhenViableCropExists() {
        val withCrop = advisor.critiqueOriginal(
            subjectX = 0.5f,
            subjectY = 0.5f,
            composition = cleanScore().copy(subjectIsolation = 0.25f),
            nima = 4.2f,
            aspectLabel = "4:3",
            overall = 50,
            hasViableCrop = true,
        )
        assertFalse("存在可行裁剪时不应提示建议重拍: ${withCrop.verdict}", withCrop.verdict.contains("建议重拍"))

        val withoutCrop = advisor.critiqueOriginal(
            subjectX = 0.5f,
            subjectY = 0.5f,
            composition = cleanScore().copy(subjectIsolation = 0.25f),
            nima = 4.2f,
            aspectLabel = "4:3",
            overall = 50,
            hasViableCrop = false,
        )
        assertTrue("无可行裁剪时应保留建议重拍: ${withoutCrop.verdict}", withoutCrop.verdict.contains("建议重拍"))
    }
}
