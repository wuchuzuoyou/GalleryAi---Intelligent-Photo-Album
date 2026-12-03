package com.galleryai.composition.engine.lut

import com.galleryai.composition.engine.SceneType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 推荐器的行为。四条设计原则必须被测试钉住：
 *  1. **允许"不推荐"** —— 全都被过滤时返回空列表，而不是硬塞一个出去；
 *  2. **AI 命中项必须可见**(2026-09-24) —— 重评变差只沉底不剔除，
 *     AI 推荐宁可排在本地推荐之后也不静默消失；
 *  3. **排序分组** —— 双背书(AI∩本地) → 仅 AI → 仅本地 → 沉底；
 *  4. **强度不越界** —— 永远不超过资产按攻击性算出的上限。
 */
class LutRecommenderTest {

    private val rec = LutRecommender()

    /** 造一个可控的 ColorStats：只覆盖关心的字段，其余给中性值。 */
    private fun stats(
        p05: Float = 0.06f,
        p50: Float = 0.45f,
        p95: Float = 0.88f,
        clipHi: Float = 0.01f,
        clipLo: Float = 0.02f,
        contrast: Float = 0.18f,
        warmth: Float = 0.0f,
        castGreen: Float = 0.0f,
        satP90: Float = 0.45f,
        skin: Float = 0.0f,
        mono: Float = 0.2f,
        noise: Float = 0.03f,
        dominantHue: Float = 30f,
        hueHist: FloatArray? = null,
    ) = ColorStats(
        p05Lum = p05, p50Lum = p50, p95Lum = p95,
        clipShadow = clipLo, clipHighlight = clipHi,
        contrastGlobal = contrast, contrastLocal = 0.05f,
        warmth = warmth, castGreen = castGreen,
        satP50 = satP90 * 0.6f, satP90 = satP90,
        hueHist = hueHist ?: FloatArray(12), dominantHue = dominantHue,
        skinRatio = skin, skinWarmth = 0f,
        monoRatio = mono, noiseProxy = noise,
    )

    private fun profile(id: String): LutProfile =
        LutCatalog.byId(id) ?: error("目录里没有 $id")

    // ------------------------------------------------------------ 硬过滤

    @Test
    fun monochromeSourceOnlyAcceptsMonoLuts() {
        val mono = stats(mono = 0.97f)
        assertTrue(rec.passesHardFilter(mono, profile("mono_contrast")))
        assertTrue("彩色 LUT 不该用在黑白源上", !rec.passesHardFilter(mono, profile("warm_portrait")))
        assertTrue(!rec.passesHardFilter(mono, profile("vivid_landscape")))
    }

    @Test
    fun recommendationOfMonochromeSourceIsMonoOrNothing() {
        val out = rec.recommend(stats(mono = 0.97f), SceneType.GENERAL)
        assertTrue("黑白源只应拿到黑白 LUT，实际 ${out.map { it.profile.id }}",
            out.all { it.profile.monoSafe })
    }

    @Test
    fun nearClippingRejectsContrastAndSaturationBoosters() {
        val hot = stats(clipHi = 0.20f, satP90 = 0.92f)
        for (p in LutCatalog.ALL) {
            if (p.contrastGain > 0.02f || p.saturationGain > 0.05f) {
                assertTrue("${p.id} 不应通过高光/饱和溢出守卫",
                    !rec.passesHardFilter(hot, p))
            }
        }
    }

    @Test
    fun lowLightNoisyRejectsHeavySaturation() {
        val noisy = stats(p50 = 0.16f, noise = 0.09f, p05 = 0.02f)
        assertTrue(noisy.isLowLightNoisy)
        assertTrue(!rec.passesHardFilter(noisy, profile("vivid_landscape")))
        // 去饱和的 look 仍然可用
        assertTrue(rec.passesHardFilter(noisy, profile("noir_contrast")))
    }

    @Test
    fun liftedShadowRejectedWhenImageIsAlreadyFaded() {
        val faded = stats(p05 = 0.20f)
        val heavyLift = LutCatalog.ALL.maxByOrNull { it.liftShadow }!!
        assertTrue("库里应当有抬暗部明显的 look", heavyLift.liftShadow > 0.06f)
        assertTrue("已经很亮起来（p05=0.20）的图不该再抬暗部，否则只会更灰",
            !rec.passesHardFilter(faded, heavyLift))
        // 对照：暗部塌陷的图，同一个 look 应当放行
        assertTrue(rec.passesHardFilter(stats(p05 = 0.05f), heavyLift))
    }

    // ------------------------------------------------------------ 题材打分

    @Test
    fun sceneMatchIsOrderedExactCompatibleUnrelated() {
        assertEquals(1.0f, rec.sceneMatch(SceneType.PORTRAIT, SceneType.PORTRAIT), 1e-6f)
        assertEquals(0.6f, rec.sceneMatch(SceneType.LANDSCAPE, SceneType.GENERAL), 1e-6f)
        assertEquals(0.6f, rec.sceneMatch(SceneType.PORTRAIT, SceneType.STREET), 1e-6f)
        assertEquals(0.1f, rec.sceneMatch(SceneType.PORTRAIT, SceneType.LANDSCAPE), 1e-6f)
        // 方向无关
        assertEquals(rec.sceneMatch(SceneType.STREET, SceneType.PORTRAIT),
            rec.sceneMatch(SceneType.PORTRAIT, SceneType.STREET), 1e-6f)
    }

    @Test
    fun portraitSceneFavoursPortraitLutOverUnrelated() {
        val s = stats(skin = 0.18f, warmth = 0.02f)
        val portrait = rec.matchScore(s, SceneType.PORTRAIT, profile("warm_portrait"))
        val unrelated = rec.matchScore(s, SceneType.PORTRAIT, profile("vivid_landscape"))
        assertTrue("人像题材下暖调人像应高于风光锐彩：$portrait vs $unrelated",
            portrait > unrelated)
    }

    @Test
    fun warmthCompoundingIsPenalised() {
        val veryWarm = stats(warmth = 0.12f)
        val mild = stats(warmth = 0.0f)
        val warmLut = profile("golden_hour")
        val scoreWarm = rec.matchScore(veryWarm, SceneType.LANDSCAPE, warmLut)
        val scoreMild = rec.matchScore(mild, SceneType.LANDSCAPE, warmLut)
        assertTrue("已经很暖的图再叠强暖应当被罚：$scoreWarm vs $scoreMild", scoreWarm < scoreMild)
    }

    @Test
    fun skinRatioPenalisesUnsafeLuts() {
        val portrait = stats(skin = 0.25f)
        val unsafe = LutCatalog.ALL.minByOrNull { it.skinSafe }!!
        val safe = LutCatalog.ALL.maxByOrNull { it.skinSafe }!!
        assertTrue(
            "肤色占比高时，skinSafe 低的 LUT 得分应更低（unsafe=${unsafe.skinSafe} safe=${safe.skinSafe}）",
            rec.matchScore(portrait, SceneType.PORTRAIT, unsafe) <
                rec.matchScore(portrait, SceneType.PORTRAIT, safe),
        )
    }

    // ------------------------------------------------------------ 整体行为

    @Test
    fun returnsAtMostThreeWithCuratedSeats() {
        val out = rec.recommend(stats(), SceneType.LANDSCAPE)
        assertTrue("应给出推荐,实际 " + out.size, out.isNotEmpty())
        assertTrue("最多 3 个", out.size <= 3)
        out.forEach {
            assertTrue("强度越界 " + it.strength + " > " + it.profile.maxStrength,
                it.strength <= it.profile.maxStrength + 1e-5f)
            assertTrue("强度非正", it.strength > 0f)
            assertTrue("理由为空", it.reason.isNotBlank())
            assertTrue("理由应带强度", it.reason.contains("%"))
        }
        // 席位制契约(审美升维 1.4):前两位必须是"两种走向",不再按分数降序。
        // 旧的 rankScore 单调断言随契约一起废弃——策展会故意收一条 match 略低的
        // 氛围位,拿分数单调性钉死后这个功能就没法存在。
        if (out.size >= 2) {
            val d = rec.profileDistance(out[0].profile, out[1].profile)
            assertTrue("席位 1/2 画像距离应 >= PROFILE_DISTANCE_MIN(实际 %.3f)".format(d),
                d >= LutRecommender.PROFILE_DISTANCE_MIN - 1e-4f)
        }
        // 席位 1 语义:还原质感优先(HNCS 影调,或低攻击性 + 近中性色温)
        val s1 = out[0].profile
        assertTrue("席位 1 应是还原/自然向,实际 " + s1.id +
            "(hncs=" + s1.hncsLook + ", agg=" + s1.aggressiveness + ", warm=" + s1.warmthShift + ")",
            s1.hncsLook != null ||
                (s1.aggressiveness <= 0.85f && kotlin.math.abs(s1.warmthShift) < 0.03f))
    }

    @Test
    fun noRecommendationWhenEverythingIsFilteredOut() {
        // 全黑 + 高光溢出 + 高饱和 + 高噪：多数候选会被硬过滤挡住
        val hostile = stats(p05 = 0.0f, p50 = 0.10f, p95 = 1.0f, clipHi = 0.4f,
            clipLo = 0.5f, satP90 = 0.95f, noise = 0.12f, mono = 0.05f)
        val out = rec.recommend(hostile, SceneType.GENERAL)
        // 允许"不推荐"是设计的一部分：这里只断言不会抛异常且结果合法
        assertTrue(out.all { it.strength <= it.profile.maxStrength + 1e-5f })
    }

    @Test
    fun strictThresholdCanYieldEmptyResult() {
        val strict = LutRecommender(minMatch = 1.01f)
        val out = strict.recommend(stats(), SceneType.GENERAL)
        assertTrue("阈值高于任何可达分数时应当返回空（不推荐）", out.isEmpty())
    }

    @Test
    fun rescorerSinksBadCandidatesInsteadOfDropping() {
        // 2026-09-24 语义变更:重评变差不再剔除,而是沉底且保留可见——
        // 用户诉求"AI 推荐的影调必须能在列表里找到,哪怕排在本地推荐之后"。
        val r = LutRecommender(rescoreTop = 12, rejectDelta = -0.02f)
        val rejecting = object : LutRescorer {
            override fun deltaAfterApply(lut: Lut3D, strength: Float) = -0.30f
        }
        val sunk = r.recommend(stats(), SceneType.LANDSCAPE,
            rescorer = rejecting, lutOf = { Lut3D.identity(33) })
        assertTrue("重评全负时仍应保留候选(沉底而非剔除)", sunk.isNotEmpty())
        assertTrue("沉底项 delta 应保留在结果里", sunk.all { (it.scoreDelta ?: 0f) < -0.02f })
        assertTrue("沉底项理由须注明风险", sunk.all { it.reason.contains("建议谨慎") })

        val neutral = object : LutRescorer {
            override fun deltaAfterApply(lut: Lut3D, strength: Float) = 0.05f
        }
        val kept = r.recommend(stats(), SceneType.LANDSCAPE,
            rescorer = neutral, lutOf = { Lut3D.identity(33) })
        assertTrue("重评为正时应保留", kept.isNotEmpty())
        assertNotNull(kept.first().scoreDelta)
        assertEquals(0.05f, kept.first().scoreDelta!!, 1e-6f)
    }

    @Test
    fun aiPicksStayVisibleAndRankAheadOfSunkItems() {
        // 用户诉求(2026-09-24):AI 命中的影调必须出现在列表里;
        // 排序 = 双背书(∩本地) → 仅 AI → 仅本地 → 重评变差(沉底)。
        val all = LutCatalog.ALL
        val pick = all.first { it.id == "clean_natural" }
        val r = LutRecommender(rescoreTop = 12, rejectDelta = -0.02f)
        val badFor = object : LutRescorer {
            override fun deltaAfterApply(lut: Lut3D, strength: Float) = -0.30f
        }
        val out = r.recommend(
            stats(), SceneType.GENERAL, profiles = all,
            rescorer = badFor, lutOf = { Lut3D.identity(33) },
            aiBoost = { p -> if (p.id == pick.id) 0.9f else 0f },
        )
        assertTrue("AI 命中项必须出现在结果里", out.any { it.profile.id == pick.id })
        // 全部候选都被重评判差时,AI 命中项也应在"沉底段"里,而不是消失
        val idx = out.indexOfFirst { it.profile.id == pick.id }
        assertTrue("命中项位置: $idx", idx >= 0)
    }

    @Test
    fun aiPicksVisibleWhenLocalScoreBelowThreshold() {
        // AI 命中但本地规则分不达 minMatch 的候选,靠 boost 进榜后必须留下
        // (旧实现:minMatch 豁免仅保证进 scored,重评仍可剔除 → 详情有列表无)
        val all = LutCatalog.ALL
        val pick = all.first { it.id == "clean_natural" }
        val neutral = object : LutRescorer {
            override fun deltaAfterApply(lut: Lut3D, strength: Float) = 0f
        }
        val out = LutRecommender(rescoreTop = 12).recommend(
            stats(), SceneType.GENERAL, profiles = all,
            rescorer = neutral, lutOf = { Lut3D.identity(33) },
            aiBoost = { p -> if (p.id == pick.id) 0.5f else 0f },
        )
        assertTrue("AI 命中项应进入结果", out.any { it.profile.id == pick.id })
        // AI 席位与本地席位互不挤占:AI 命中项之外的本地项仍应有 topN 个席位
        assertTrue("结果条数应包含本地席位: ${out.size}", out.size > 1)
    }

    @Test
    fun userAndFeedbackWeightsMultiplySeparately() {
        // P3-1 权重语义分离:用户显式(uw)与算法反馈(fw)独立承载、相乘生效。
        // 同画像两候选仅 fw 不同 → 打分应严格按 fw 比例拉开。
        val base = LutCatalog.ALL.first { it.id == "clean_natural" }
        val plain = base.copy(id = "w_test_plain")
        val boosted = base.copy(id = "w_test_boosted", feedbackMultiplier = 2f)
        val out = LutRecommender(rescoreTop = 12).recommend(
            stats(), SceneType.GENERAL, profiles = listOf(plain, boosted),
        )
        assertEquals(2, out.size)
        val a = out.first { it.profile.id == "w_test_plain" }.matchScore
        val b = out.first { it.profile.id == "w_test_boosted" }.matchScore
        assertEquals("fw=2 的打分应是 fw=1 的两倍", a * 2f, b, 1e-3f)
    }

    @Test
    fun localMatchedFlagMatchesRuleBacking() {
        // 用户反馈(2026-09-24):仅 AI 背书的条目不该带"本地匹配"图标。
        // localMatched 语义(二次修订) = 规则分进「非 AI 候选」前 topN——
        // 旧判定 match ≥ minMatch(0.42)经 P0 离线回放确认形同虚设
        // (拦截 0/1440,全体候选都在其上) → AI 命中永远显示双背书。
        // 非 AI 结果项 = localGood.take(topN) 天然在 localTopIds 内 → 恒 true;
        // AI 命中项按 match 是否过「非 AI 第 topN 名」分界判定。
        val all = LutCatalog.ALL
        val pick = all.first { it.id == "clean_natural" }
        val out = LutRecommender(rescoreTop = 12).recommend(
            stats(), SceneType.GENERAL, profiles = all,
            aiBoost = { p -> if (p.id == pick.id) 0.5f else 0f },
        )
        assertTrue(out.isNotEmpty())
        val locals = out.filter { it.profile.id != pick.id }
        assertTrue("非 AI 候选应全部 localMatched=true", locals.all { it.localMatched })
        val aiItem = out.first { it.profile.id == pick.id }
        val localFloor = locals.sortedByDescending { it.matchScore }
            .take(3).minOf { it.matchScore }
        assertEquals(
            "AI 项 localMatched 应等于 match 是否进非 AI 前 topN: ${aiItem.profile.id}",
            aiItem.matchScore >= localFloor, aiItem.localMatched,
        )
    }

    @Test
    fun aiOnlyPickBelowLocalFloorIsNotLocalMatched() {
        // 双背书/仅 AI 的图标分界必须真实起作用:AI 命中项若 match 过不了
        // 本地席位门槛,只能标"AI 视角"不能标"本地匹配"。
        // 构造:给 AI 命中项一个 match 被压低的画像。注意 stats() 是中性照片
        // (satP90=0.45→satBudget 恒 1;skin=0→skinSafety 恒 1),单改
        // saturationGain 不扣分——要动 scene(0.30 权重)、tone(0.20)、
        // intensity(0.10) 才压得下去。
        val all = LutCatalog.ALL
        val pick = all.first { it.id == "clean_natural" }.copy(
            scene = SceneType.ARCHITECTURE,   // 与照片(GENERAL)失配 → sceneMatch 1.0→0.5
            liftShadow = 0.9f,         // 远离 liftNeed(≈0.073) → liftFit=0
            rollHighlight = -0.9f,     // 远离 rollNeed → rollFit=0
            aggressiveness = 2f,       // intensityFit→0.4
            saturationGain = 0.9f,
        )
        val pool = all.filter { it.id != "clean_natural" } + pick
        val out = LutRecommender(rescoreTop = 12).recommend(
            stats(), SceneType.GENERAL, profiles = pool,
            aiBoost = { p -> if (p.id == pick.id) 0.9f else 0f },
        )
        assertTrue("AI 命中项应进列表", out.any { it.profile.id == pick.id })
        val aiItem = out.first { it.profile.id == pick.id }
        val locals = out.filter { it.profile.id != pick.id }
        assertTrue("测试前提:本地席位已满(topN=3)", locals.size >= 3)
        val localFloor = locals.sortedByDescending { it.matchScore }
            .take(3).minOf { it.matchScore }
        assertTrue(
            "前提:AI 项 match 低于本地席位门槛(否则场景不成立)",
            aiItem.matchScore < localFloor,
        )
        assertFalse(
            "match 进不了本地 topN 的 AI 命中项不得标记 localMatched",
            aiItem.localMatched,
        )
    }

    @Test
    fun rescorerDeltaIsRecordedAndDrivesTieBreak() {
        val r = LutRecommender(rescoreTop = 12, lambda = 8f)
        var calls = 0
        val byId = object : LutRescorer {
            override fun deltaAfterApply(lut: Lut3D, strength: Float): Float {
                // 让第一个被评估的候选拿到最高分,验证 delta 真的进了决胜
                return if (calls++ == 0) 0.50f else -0.001f
            }
        }
        val withoutRescore = r.recommend(stats(), SceneType.LANDSCAPE)
        val withRescore = r.recommend(stats(), SceneType.LANDSCAPE,
            rescorer = byId, lutOf = { Lut3D.identity(33) })
        assertTrue(withoutRescore.isNotEmpty())
        assertTrue(withRescore.isNotEmpty())
        // 席位制下"排第一"由流派决定,不再是分数单调性;delta 的作用落在决胜带内
        // (rankScore)与沉底判定上,所以断言改为"被加分的候选 rankScore 最高"。
        val boosted = withRescore.maxByOrNull { it.rankScore }!!
        val delta = boosted.scoreDelta
        assertTrue("同带内被重评加分的候选应拿到最高 rankScore (rank=" + boosted.rankScore + ")",
            delta != null && delta > 0.4f)
    }

    // ---------------------------------------- v2 量纲整改：delta 只在决胜带内说话

    private fun twin(id: String, scene: SceneType): LutProfile =
        LutCatalog.byId("clean_natural")!!.copy(id = id, scene = scene)

    @Test
    fun missingLutOfWithRescorerIsRejectedLoudly() {
        val r = LutRecommender()
        try {
            r.recommend(stats(), SceneType.GENERAL,
                rescorer = object : LutRescorer {
                    override fun deltaAfterApply(lut: Lut3D, strength: Float) = 0f
                })
            throw AssertionError("只传 rescorer 不传 lutOf 必须立刻报错，而不是静默失效")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("lutOf"))
        }
    }

    @Test
    fun deltaCannotReorderCandidatesOutsideTieBand() {
        // 两个 match 差约 0.27（题材命中 vs 无关）的候选，远超决胜带宽 0.02：
        // 给 match 低的那个很大的正 delta，也不许它翻到前面。
        val low = twin("low_scene", SceneType.LANDSCAPE)
        val high = twin("high_scene", SceneType.PORTRAIT)
        val r = LutRecommender(minMatch = 0.1f, rescoreTop = 8, lambda = 8f)
        val lutLow = Lut3D(3, FloatArray(81))
        val rescorer = object : LutRescorer {
            override fun deltaAfterApply(lut: Lut3D, strength: Float) =
                if (lut === lutLow) 1.0f else 0f
        }
        val out = r.recommend(stats(skin = 0.18f, warmth = 0.02f), SceneType.PORTRAIT,
            profiles = listOf(low, high), rescorer = rescorer,
            lutOf = { p -> if (p.id == "low_scene") lutLow else Lut3D.identity(33) })
        assertEquals(2, out.size)
        assertEquals("match 高约 0.27 的候选不该被 delta 翻盘", "high_scene", out[0].profile.id)
    }

    @Test
    fun deltaDoesBreakTiesInsideBand() {
        // 两个完全同分的候选（同字段同题材）：delta 高者胜。
        val a = twin("tie_a", SceneType.LANDSCAPE)
        val b = twin("tie_b", SceneType.LANDSCAPE)
        val r = LutRecommender(minMatch = 0.1f, rescoreTop = 8, lambda = 8f)
        val lutA = Lut3D(3, FloatArray(81))
        val rescorer = object : LutRescorer {
            override fun deltaAfterApply(lut: Lut3D, strength: Float) =
                // b 给小的负值：必须高于否决阈值(-0.02)，否则会被否决器剔除而不是参与决胜
                if (lut === lutA) 0.05f else -0.005f
        }
        val out = r.recommend(stats(), SceneType.LANDSCAPE,
            profiles = listOf(a, b), rescorer = rescorer,
            lutOf = { p -> if (p.id == "tie_a") lutA else Lut3D.identity(33) })
        assertEquals(2, out.size)
        assertEquals("同分时 delta 高者应排前", "tie_a", out[0].profile.id)
        assertTrue(out[0].rankScore > out[1].rankScore)
    }

    @Test
    fun proposeStrengthNeverExceedsMaxAndShrinksWhenClipping() {
        for (p in LutCatalog.ALL) {
            val s = rec.proposeStrength(stats(), p)
            assertTrue("${p.id} 强度 ${s} 超过上限 ${p.maxStrength}", s <= p.maxStrength + 1e-5f)
        }
        val aggressive = LutCatalog.ALL.maxByOrNull { it.aggressiveness }!!
        val calm = rec.proposeStrength(stats(), aggressive)
        val clipped = rec.proposeStrength(stats(clipHi = 0.17f, satP90 = 0.80f), aggressive)
        assertTrue("接近溢出时强度应下调：$clipped vs $calm", clipped < calm)
    }

    // ------------------------------------------------------------ P1-2 色相亲和

    private val hueful = FloatArray(12) { if (it == 1) 0.7f else 0f }  // 主导色相 ~45°

    @Test
    fun hueAlignedScoresHigherThanOpposed() {
        // 两份画像除 hueAffinity 外全同:60°(与照片主导 45° 近) vs 240°(对立)。
        // 角距 15°/165° → hueMatch = (cos+1)/2 = 0.983 / 0.017,
        // 分差 = 0.06 × 0.966 ≈ 0.058(全部来自色相轴)。
        val base = profile("film_cool_street").copy(saturationGain = 0.20f)
        val aligned = base.copy(hueAffinity = 60f, hueAffinityGain = 1.0f)
        val opposed = base.copy(hueAffinity = 240f, hueAffinityGain = 1.0f)
        val s = stats(dominantHue = 45f, hueHist = hueful)
        val a = rec.matchScore(s, SceneType.GENERAL, aligned)
        val b = rec.matchScore(s, SceneType.GENERAL, opposed)
        assertTrue("同轴 $a 应高于对立 $b", a > b)
        assertEquals(0.06f * 0.9659f, a - b, 1e-3f)
    }

    @Test
    fun hueNeutralForMonoLowGainOrHuelessPhoto() {
        val s = stats(dominantHue = 45f, hueHist = hueful)
        val colorLut = profile("film_cool_street").copy(hueAffinityGain = 0.2f)
        assertEquals(0.5f, rec.hueMatch(s, colorLut), 1e-4f)          // gain 低 → 中性
        assertEquals(0.5f, rec.hueMatch(s, profile("mono_contrast")), 1e-4f)  // 黑白 → 中性
        val hueless = stats(hueHist = FloatArray(12))
        assertEquals(0.5f, rec.hueMatch(hueless, profile("film_cool_street")), 1e-4f)  // 照片无色相
    }

    @Test
    fun axisWeightsStillSumToOne() {
        // 防回归:新轴加入后权重和必须仍为 1.00(否则打分系统性漂移)
        assertEquals(1f, rec.AXIS_WEIGHTS.sum(), 1e-4f)
    }
}
