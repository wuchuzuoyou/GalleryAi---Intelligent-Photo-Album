package com.galleryai.composition.engine.lut

import com.galleryai.composition.engine.CompositionRules
import com.galleryai.composition.engine.SceneType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 审美升维 P1 的四条硬契约(方案 1.1 / 1.4 / 3.1 / 3.2):
 *  1. 影调意图只保护该保护的东西:暗部深邃 + 高光有锚点的照片不再被推抬暗部,
 *     而欠曝平光片仍按旧逻辑索要抬升。
 *  2. 中性照片逐位不变:两个意图为 0 时 toneFit 必须与旧公式同结果。
 *  3. 三席位必须真的分叉:席位 1/2 画像距离过门槛,杂色场景第三席收黑白救场。
 *  4. 调色微评只看色与调:不建位图、不吃几何参数,纯像素缓冲可测。
 */
class ToneIntentAndCurationTest {

    private val rec = LutRecommender()

    private fun stats(
        p05: Float = 0.06f,
        p50: Float = 0.45f,
        p95: Float = 0.88f,
        clipLo: Float = 0.0f,
        clipHi: Float = 0.01f,
    ) = ColorStats(
        p05Lum = p05, p50Lum = p50, p95Lum = p95,
        clipShadow = clipLo, clipHighlight = clipHi,
        contrastGlobal = 0.18f, contrastLocal = 0.05f,
        warmth = 0f, castGreen = 0f, satP50 = 0.27f, satP90 = 0.45f,
        hueHist = FloatArray(12), dominantHue = 30f,
        skinRatio = 0f, skinWarmth = 0f, monoRatio = 0.2f, noiseProxy = 0.03f,
    )

    private fun lut(
        id: String,
        liftShadow: Float = 0f,
        rollHighlight: Float = 0f,
        contrastGain: Float = 0f,
        saturationGain: Float = 0f,
        warmthShift: Float = 0f,
        aggressiveness: Float = 0.5f,
        monoIndex: Float = 0.9f,
    ) = LutProfile(
        id = id, displayName = id, scene = SceneType.GENERAL, intent = "", note = "",
        asset = "none", assetSha1 = "", sourceSha1 = "", source = "",
        warmthShift = warmthShift, castGreen = 0f, saturationGain = saturationGain,
        contrastGain = contrastGain, liftShadow = liftShadow, rollHighlight = rollHighlight,
        skinDe = 0f, skinSafe = 1f, monoIndex = monoIndex, monoSafe = true,
        aggressiveness = aggressiveness, maxStrength = 1f, defaultStrength = 0.6f,
        version = 2,
    )

    @Test
    fun lowKeyIntentFiresOnDarkButAnchoredPhoto() {
        val s = stats(p05 = 0.04f, p50 = 0.22f, p95 = 0.85f)
        assertTrue("暗部深邃 + 高光通透应触发低调意图,实际 " + s.lowKeyIntent,
            s.lowKeyIntent > 0.3f)
        assertTrue("高光锚点应明显", s.highlightAnchor > 0.3f)
    }

    @Test
    fun lowKeyIntentIsZeroOnDeadShadows() {
        // clipShadow 0.2 > 0.15:暗部已经死黑,这不是克制而是丢信息,不保护
        assertEquals(0f, stats(p50 = 0.22f, p95 = 0.85f, clipLo = 0.20f).lowKeyIntent, 1e-6f)
    }

    @Test
    fun lowKeyIntentIsZeroOnFlatGrayPhoto() {
        // 中位暗但高光只到 0.45:没有光影比,是欠曝平光废片,应当继续被抬亮
        assertEquals(0f, stats(p50 = 0.22f, p95 = 0.45f).lowKeyIntent, 1e-6f)
    }

    @Test
    fun highKeyIntentIgnoresBlownWhiteBackground() {
        // 白底商品图:p50 接近 1.0 但高光溢出 60% —— 是背景过曝,不是高调审美
        assertEquals(0f, stats(p50 = 1.0f, p95 = 1.0f, clipHi = 0.60f).highKeyIntent, 1e-6f)
        assertTrue(stats(p50 = 0.78f, p95 = 0.86f, clipHi = 0f).highKeyIntent > 0.3f)
    }

    @Test
    fun lowKeyPrefersRestrainedLook() {
        val s = stats(p05 = 0.03f, p50 = 0.22f, p95 = 0.85f)
        val restrained = lut("a_restrained", rollHighlight = -0.03f, aggressiveness = 0.4f)
        val lifter = lut("b_lifter", liftShadow = 0.09f, rollHighlight = 0.02f, aggressiveness = 1.2f)
        assertTrue("低调人像不该被推抬暗部的浓烈 look: restrained=" +
            rec.matchScore(s, SceneType.PORTRAIT, restrained) + " lifter=" +
            rec.matchScore(s, SceneType.PORTRAIT, lifter),
            rec.matchScore(s, SceneType.PORTRAIT, restrained) >
                rec.matchScore(s, SceneType.PORTRAIT, lifter))
    }

    @Test
    fun neutralPhotoKeepsLegacyToneBehaviour() {
        // 中性图两意图全 0:旧逻辑就是"暗部塌陷 -> 需要抬升",方向必须保持
        val s = stats(p05 = 0.02f, p50 = 0.45f, p95 = 0.88f)
        assertEquals(0f, s.lowKeyIntent, 1e-6f)
        assertEquals(0f, s.highKeyIntent, 1e-6f)
        val restrained = lut("a_restrained")
        val lifter = lut("b_lifter", liftShadow = 0.09f)
        assertTrue("中性欠曝图仍应偏好抬暗部的 look",
            rec.matchScore(s, SceneType.GENERAL, lifter) >
                rec.matchScore(s, SceneType.GENERAL, restrained))
    }

    private fun ev(p: LutProfile, match: Float) = LutEval(p, match, 0.6f, 0f, "")

    @Test
    fun seatsOneAndTwoMustDiverge() {
        val pool = listOf(
            ev(lut("n1", aggressiveness = 0.4f), 0.90f),
            ev(lut("n2", aggressiveness = 0.5f, liftShadow = 0.01f), 0.88f),
            ev(lut("m1", aggressiveness = 1.4f, warmthShift = 0.07f, saturationGain = 0.2f), 0.80f),
        )
        val seats = rec.curateLocal(pool, null, 3)
        assertEquals(3, seats.size)
        val d = rec.profileDistance(seats[0].p, seats[1].p)
        assertTrue("席位 1/2 应是两种走向,实际距离 " + d,
            d >= LutRecommender.PROFILE_DISTANCE_MIN - 1e-4f)
    }

    @Test
    fun curationRescuesMessyColorWithMono() {
        val pool = listOf(
            ev(lut("natural", aggressiveness = 0.4f), 0.90f),
            ev(lut("cool", warmthShift = -0.06f, aggressiveness = 1.1f), 0.85f),
            ev(lut("mono_a", monoIndex = 0.05f, contrastGain = 0.05f), 0.70f),
            ev(lut("vivid", saturationGain = 0.25f, aggressiveness = 1.2f), 0.75f),
        )
        val messy = StructureContext(
            colorHarmony = 0.30f, boundarySimplicity = 0.40f,
            subjectIsolation = 0.60f, depthLayering = 0.5f, tonalStructure = 0.60f,
        )
        val seats = rec.curateLocal(pool, messy, 3)
        assertEquals(3, seats.size)
        assertTrue("影调成立 + 杂色 + 主体清晰 -> 第三席应是黑白救场,实际 " +
            seats.joinToString { it.p.id }, seats.any { it.p.isMono })
    }

    @Test
    fun curationDoesNotForceMonoWhenToneIsFlat() {
        val pool = listOf(
            ev(lut("natural", aggressiveness = 0.4f), 0.90f),
            ev(lut("cool", warmthShift = -0.06f, aggressiveness = 1.1f), 0.85f),
            ev(lut("mono_a", monoIndex = 0.05f), 0.70f),
        )
        val flatTone = StructureContext(0.30f, 0.40f, 0.60f, 0.5f, 0.30f)
        val seats = rec.curateLocal(pool, flatTone, 3)
        assertTrue("影调本身不成立时转黑白只会得到灰板,不该强推",
            !seats.any { it.p.isMono } || seats.last().p.isMono)
    }

    @Test
    fun chaoticColorRewardsMonoAndLowSat() {
        val st = StructureContext(0.30f, 0.40f, 0.60f, 0.5f, 0.6f)
        assertTrue(rec.structureBonus(st, lut("mono", monoIndex = 0.05f)) > 0.10f)
        assertTrue(rec.structureBonus(st, lut("film", saturationGain = -0.12f)) > 0.10f)
        assertEquals(0f, rec.structureBonus(st, lut("vivid", saturationGain = 0.2f)), 1e-6f)
    }

    @Test
    fun cleanColorGetsNoRescueBonus() {
        val clean = StructureContext(0.70f, 0.70f, 0.60f, 0.5f, 0.6f)
        assertEquals(0f, rec.structureBonus(clean, lut("mono", monoIndex = 0.05f)), 1e-6f)
    }

    @Test
    fun strongDepthProtectsAirPerspective() {
        val deep = StructureContext(0.7f, 0.7f, 0.7f, 0.80f, 0.6f)
        assertTrue("高纵深画面应惩罚重压对比/黑位",
            rec.structureBonus(deep, lut("crush", contrastGain = 0.20f)) < 0f)
        assertTrue(rec.structureBonus(deep, lut("crush2", liftShadow = -0.08f)) < 0f)
        assertEquals(0f, rec.structureBonus(deep, lut("soft", contrastGain = 0.02f)), 1e-6f)
    }

    @Test
    fun sampleColorToneReadsPixelsWithoutBitmap() {
        val rules = CompositionRules()
        val w = 64
        val h = 64
        val warm = IntArray(w * h) { 0xFF805020.toInt() }
        val a = rules.sampleColorTone(warm, w, h)
        assertTrue("composite 应在 0..1,实际 " + a.composite, a.composite in 0f..1f)
        assertTrue("暖棕图 p05 应明显亮于 0", a.p05Lum > 0.15f)
        assertTrue("应识别出肤色倾向(暖棕落在肤色窗口)", a.skinRatio > 0.5f)

        // 均匀色块的影调层次必然是 0(直方图单峰),所以拿"有层次的灰阶渐变"
        // 做对照——否则断言测的是"均匀 vs 均匀",与影调层次无关。
        val ramp = IntArray(w * h) { i ->
            val v = (i % w) * 255 / (w - 1)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val b = rules.sampleColorTone(ramp, w, h)
        assertTrue("渐变图 p05 应远大于全黑", b.p05Lum > 0.01f)
        assertTrue("有层次的灰阶影调分应高于均匀色块,实际 " +
            b.tonalStructure + " vs " + a.tonalStructure,
            b.tonalStructure > a.tonalStructure)
    }

    @Test
    fun sampleColorToneUsesMaskForSubjectSeparation() {
        val rules = CompositionRules()
        val size = 16
        val w = 64
        val h = 64
        // 左半边亮、右半边暗;mask 只覆盖左半边 -> 主体明显亮于背景
        val px = IntArray(w * h) { i ->
            if (i % w < w / 2) 0xFFE0E0E0.toInt() else 0xFF202020.toInt()
        }
        val mask = FloatArray(size * size) { i -> if (i % size < size / 2) 1f else 0f }
        val withMask = rules.sampleColorTone(px, w, h, mask, size)
        val withoutMask = rules.sampleColorTone(px, w, h)
        assertEquals("无 mask 时主体分离为中性 0.5", 0.5f, withoutMask.subjectIsolation, 1e-4f)
        assertTrue("mask 内外亮度差应给出高分离度,实际 " + withMask.subjectIsolation,
            withMask.subjectIsolation > 0.5f)
    }
}
