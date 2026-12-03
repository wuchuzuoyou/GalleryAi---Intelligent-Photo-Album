package com.galleryai.composition.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * VisionEnhancer 纯函数层单测(JVM):JSON 提取/解析/prompt 构建。
 * 网络与位图编解码走 Android 框架,不在 JVM 测。
 */
class VisionEnhancerTest {

    private val fullJson = """
    {
      "score": 69,
      "badge": "潜力可见",
      "summary": "这是一张氛围感强的风光作品。",
      "strength": "捕捉到了戏剧性光线。",
      "improvement": "可尝试压低地平线。",
      "scene": "风光",
      "dimensions": [
        {"name": "视觉冲击", "score": 70, "comment": "光影对比强烈。"},
        {"name": "原创性与作者表达", "score": 85, "comment": "视角克制成熟。"},
        {"name": "叙事与意义", "score": 68, "comment": "叙事留于表面。"},
        {"name": "意图与一致性", "score": 72, "comment": "意图基本传达。"},
        {"name": "审美与技术完成度", "score": 70, "comment": "曝光得当。"}
      ],
      "crops": [
        {"left": 0.1, "top": 0.2, "right": 0.9, "bottom": 1.0, "reason": "压低地平线突出天空"}
      ]
    }
    """.trimIndent()

    // ---------- extractJsonContent ----------

    @Test
    fun plainJsonExtractedAsIs() {
        val compact = fullJson.replace("\n", "").replace("  ", "")
        assertEquals(compact, VisionEnhancer.extractJsonContent(compact))
    }

    @Test
    fun fencedJsonStripped() {
        val content = "```json\n{\"summary\":\"x\"}\n```"
        assertEquals("""{"summary":"x"}""", VisionEnhancer.extractJsonContent(content))
    }

    @Test
    fun jsonWrappedInChatterExtracted() {
        val content = "好的,分析如下:\n{\"summary\":\"y\"}\n希望有帮助"
        assertEquals("""{"summary":"y"}""", VisionEnhancer.extractJsonContent(content))
    }

    @Test
    fun noJsonReturnsNull() {
        assertNull(VisionEnhancer.extractJsonContent("抱歉,我无法分析这张图片"))
        assertNull(VisionEnhancer.extractJsonContent("{ broken"))
    }

    // ---------- parseEnhancement ----------

    @Test
    fun fullReviewParsed() {
        val e = VisionEnhancer.parseEnhancement(fullJson)
        assertNotNull(e)
        assertEquals(69, e!!.score)
        assertEquals("潜力可见", e.badge)
        assertTrue(e.summary.contains("风光作品"))
        assertEquals("风光", e.scene)
        assertEquals(5, e.dimensions.size)
        assertEquals("视觉冲击", e.dimensions[0].name)
        assertEquals(70, e.dimensions[0].score)
        assertEquals(1, e.crops.size)
        assertEquals(0.1f, e.crops[0].left, 1e-4f)
        assertEquals(1.0f, e.crops[0].bottom, 1e-4f)
        assertTrue(e.crops[0].reason.isNotBlank())
    }

    @Test
    fun emptySummaryRejected() {
        assertNull(VisionEnhancer.parseEnhancement("""{"score":50,"summary":""}"""))
        assertNull(VisionEnhancer.parseEnhancement("""{"score":50}"""))
    }

    @Test
    fun missingOptionalsTolerated() {
        // 无 dimensions / crops / badge / scene:字段缺省,评审仍有效
        val e = VisionEnhancer.parseEnhancement("""{"summary":"s"}""")
        assertNotNull(e)
        // 缺 score 字段 → null(未评分),而不是伪装成 0 分
        assertNull(e!!.score)
        assertEquals("—", e.badge)
        assertEquals("其他", e.scene)
        assertTrue(e.dimensions.isEmpty())
        assertTrue(e.crops.isEmpty())
    }

    @Test
    fun degenerateCropsFiltered() {
        // 太小 / 翻转 / 全幅(≈没裁)的框都要被丢弃
        val json = """
        {"summary":"s","crops":[
          {"left":0.0,"top":0.0,"right":0.1,"bottom":0.1,"reason":"tiny"},
          {"left":0.9,"top":0.9,"right":0.1,"bottom":0.1,"reason":"flipped"},
          {"left":0.0,"top":0.0,"right":1.0,"bottom":1.0,"reason":"full"},
          {"left":0.0,"top":0.0,"right":0.5,"bottom":0.5,"reason":"ok"}
        ]}
        """.trimIndent()
        val e = VisionEnhancer.parseEnhancement(json)
        assertNotNull(e)
        assertEquals(1, e!!.crops.size)
        assertEquals("ok", e.crops[0].reason)
    }

    @Test
    fun singleAxisCropAccepted() {
        // 只裁上下(宽仍是 1.0)或只裁左右,都是有效操作。
        // 旧实现要求宽高都 <0.98,把这类方案一并拒了。
        val json = """
        {"summary":"s","crops":[
          {"left":0.0,"top":0.05,"right":1.0,"bottom":0.9,"reason":"只裁上下"},
          {"left":0.08,"top":0.0,"right":0.95,"bottom":1.0,"reason":"只裁左右"}
        ]}
        """.trimIndent()
        val crops = VisionEnhancer.parseCrops(json)
        assertEquals(2, crops.size)
    }

    @Test
    fun nearFullFrameStillRejected() {
        // 两个方向都几乎没变 = 等于原图,仍要丢弃
        val json = """
        {"crops":[{"left":0.005,"top":0.005,"right":0.995,"bottom":0.995,"reason":"等于原图"}]}
        """.trimIndent()
        assertTrue(VisionEnhancer.parseCrops(json).isEmpty())
    }

    @Test
    fun malformedJsonReturnsNull() {
        assertNull(VisionEnhancer.parseEnhancement("not json at all"))
    }

    @Test
    fun trailingCommaTolerated() {
        // org.json 对尾逗号宽容——模型输出的轻微格式瑕疵应被接受,而非整单丢弃
        val e = VisionEnhancer.parseEnhancement("""{"summary":"s","crops":[],}""")
        assertNotNull(e)
        assertEquals("s", e!!.summary)
    }

    // ---------- prompt ----------

    @Test
    fun promptCoversReviewStructureAndCrops() {
        val sys = VisionEnhancer.systemPrompt()
        listOf("score", "badge", "summary", "strength", "improvement", "dimensions", "crops", "视觉冲击")
            .forEach { key -> assertTrue("prompt missing $key", sys.contains(key)) }
        // p5(2026-11-07):三本书蒸馏出的构图诊断清单必须真的进了 system prompt,
        // 否则知识库只是一个没人调用的常量(改 prompt 时最容易漏的一步)。
        listOf("构图诊断清单", "景别", "开放式构图", "影调")
            .forEach { key -> assertTrue("prompt missing checklist term $key", sys.contains(key)) }
        assertTrue(VisionEnhancer.userPrompt().isNotBlank())
        assertTrue(VisionEnhancer.cropsSystemPrompt().contains("crops"))
    }

    @Test
    fun parseCrops_followupJson_filtersInvalidBoxes() {
        val json = """
            {"crops":[
              {"left":0.1,"top":0.1,"right":0.9,"bottom":0.8,"reason":"裁掉边缘干扰"},
              {"left":0.0,"top":0.0,"right":1.0,"bottom":1.0,"reason":"接近全幅应丢弃"},
              {"left":0.8,"top":0.1,"right":0.2,"bottom":0.8,"reason":"翻转应丢弃"},
              {"left":0.9,"top":0.9,"right":0.95,"bottom":0.95,"reason":"太小应丢弃"}
            ]}
        """.trimIndent()
        val crops = VisionEnhancer.parseCrops(json)
        assertEquals(1, crops.size)
        assertEquals("裁掉边缘干扰", crops[0].reason)
        assertEquals(0.1f, crops[0].left)
        assertEquals(0.8f, crops[0].bottom)
    }

    // ---------- 连接测试:HTTP 错误映射(v3.4) ----------

    @Test
    fun httpErrorMappedToReadableHint() {
        assertEquals("API Key 无效或无权限", VisionEnhancer.describeHttpError(401, null))
        assertEquals("API Key 无效或无权限", VisionEnhancer.describeHttpError(403, ""))
        assertEquals("接口地址或模型名不存在", VisionEnhancer.describeHttpError(404, null))
        assertEquals("请求过于频繁或额度不足", VisionEnhancer.describeHttpError(429, null))
        assertEquals("服务端错误", VisionEnhancer.describeHttpError(503, null))
        assertEquals("HTTP 418", VisionEnhancer.describeHttpError(418, null))
    }

    @Test
    fun httpErrorPrefersServerMessage() {
        val body = """{"error":{"message":"Invalid API key provided"}}"""
        val msg = VisionEnhancer.describeHttpError(401, body)
        assertTrue(msg.startsWith("API Key 无效或无权限："))
        assertTrue(msg.contains("Invalid API key provided"))
    }

    @Test
    fun serverMessageTruncatedTo120() {
        val longMsg = "x".repeat(500)
        val body = """{"error":{"message":"$longMsg"}}"""
        val msg = VisionEnhancer.describeHttpError(400, body)
        // 前缀 + 冒号 + 最多 120 字符
        assertTrue(msg.length <= "HTTP 400:".length + 120 + 1)
    }

    // ---------- 端点归一化(防 /chat/completions 双拼) ----------

    @Test
    fun chatEndpointAppendsPath() {
        assertEquals(
            "https://open.bigmodel.cn/api/paas/v4/chat/completions",
            VisionEnhancer.chatEndpoint("https://open.bigmodel.cn/api/paas/v4"),
        )
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            VisionEnhancer.chatEndpoint("https://api.example.com/v1/"),
        )
    }

    @Test
    fun chatEndpointKeepsFullEndpointAsIs() {
        val full = "https://open.bigmodel.cn/api/paas/v4/chat/completions"
        assertEquals(full, VisionEnhancer.chatEndpoint(full))
        assertEquals(full, VisionEnhancer.chatEndpoint("$full/"))
    }

    // ---------- P0-2:画像→自然语言 + 目录闭集扩列 ----------

    private fun profile(
        warmth: Float = 0f, green: Float = 0f, sat: Float = 0f, contrast: Float = 0f,
        lift: Float = 0f, roll: Float = 0f, skinDe: Float = 1f, mono: Float = 0.5f,
    ) = com.galleryai.composition.engine.lut.LutProfile(
        id = "t_id", displayName = "测试", scene = com.galleryai.composition.engine.SceneType.GENERAL,
        intent = "一句话定位", note = "给 AI 用的描述；来源：某库",
        asset = "a.png", assetSha1 = "aa", sourceSha1 = "ss", source = "s.cube",
        warmthShift = warmth, castGreen = green, saturationGain = sat, contrastGain = contrast,
        liftShadow = lift, rollHighlight = roll, skinDe = skinDe, skinSafe = (1f - skinDe / 20f),
        monoIndex = mono, monoSafe = true, aggressiveness = 0.5f, maxStrength = 0.8f,
        defaultStrength = 0.6f, version = 1,
    )

    private fun stats(
        warmth: Float = 0f, satP90: Float = 0.5f, skinRatio: Float = 0f,
        p05: Float = 0.3f, p95: Float = 0.7f, clipHi: Float = 0f, monoRatio: Float = 0f,
    ) = com.galleryai.composition.engine.lut.ColorStats(
        p05Lum = p05, p50Lum = 0.5f, p95Lum = p95, clipShadow = 0f, clipHighlight = clipHi,
        contrastGlobal = 0.2f, contrastLocal = 0.1f, warmth = warmth, castGreen = 0f,
        satP50 = 0.4f, satP90 = satP90, hueHist = FloatArray(12), dominantHue = 30f,
        skinRatio = skinRatio, skinWarmth = 0f, monoRatio = monoRatio, noiseProxy = 0f,
    )

    @Test
    fun describeToneCoversExtremesWithoutBlank() {
        // 极端画像:每个描述分支都要被走到、输出非空且带肤色安全标注
        val extreme = VisionEnhancer.describeTone(profile(warmth = 0.09f, sat = 0.30f, green = 0.05f))
        assertTrue(extreme.contains("明显偏暖"))
        assertTrue(extreme.contains("大幅增艳"))
        assertTrue(extreme.contains("带绿调"))
        val cold = VisionEnhancer.describeTone(profile(warmth = -0.09f, sat = -0.30f, green = -0.05f))
        assertTrue(cold.contains("明显偏冷"))
        assertTrue(cold.contains("大幅去饱和"))
        assertTrue(cold.contains("带品红调"))
        val contrast = VisionEnhancer.describeTone(profile(contrast = 0.15f, lift = 0.08f, roll = -0.06f))
        assertTrue(contrast.contains("强反差"))
        assertTrue(contrast.contains("抬暗部"))
        assertTrue(contrast.contains("压高光"))
        val neutral = VisionEnhancer.describeTone(profile())
        assertTrue(neutral.contains("色温中性"))
        assertTrue(neutral.contains("饱和度基本不变"))
        assertTrue(neutral.contains("肤色安全"))
        // 高 skinDe → 肤色警示分支
        assertTrue(VisionEnhancer.describeTone(profile(skinDe = 9f)).contains("对肤色影响较大"))
    }

    @Test
    fun describeToneMonoSpecialCased() {
        val text = VisionEnhancer.describeTone(profile(mono = 0.1f, warmth = 0.09f))
        assertTrue(text.contains("黑白单色"))
        // 单色影调不应再给色温描述(对 B&W 无意义)
        assertTrue(!text.contains("明显偏暖"))
    }

    @Test
    fun describeStatsEmitsGuardrails() {
        val hot = VisionEnhancer.describeStats(stats(satP90 = 0.80f, clipHi = 0.20f, skinRatio = 0.18f))
        assertTrue(hot.contains("已偏高"))
        assertTrue(hot.contains("慎选增艳"))
        assertTrue(hot.contains("高光接近溢出"))
        assertTrue(hot.contains("肤色安全优先"))
        val dark = VisionEnhancer.describeStats(stats(p05 = 0.05f))
        assertTrue(dark.contains("暗部已塌"))
        val mono = VisionEnhancer.describeStats(stats(monoRatio = 0.95f))
        assertTrue(mono.contains("画面已是单色"))
        val mild = VisionEnhancer.describeStats(stats())
        assertTrue(mild.contains("色温中性"))
        assertTrue(mild.contains("有余量"))
    }

    @Test
    fun lutCatalogBriefListsAllAndStaysWithinBudget() {
        val brief = VisionEnhancer.lutCatalogBrief()
        val lines = brief.trim().lines().size - 3   // 减标题/强调(2行合1)/表头三行
        assertEquals(com.galleryai.composition.engine.lut.LutCatalog.ALL.size, lines)
        // 长度预算:60 条 × ~110 字符 ≈ 7k,超 9k 说明描述失控(token 预算告警)
        assertTrue("目录长度失控: ${brief.length}", brief.length < 9000)
        assertTrue(brief.contains("实测色彩走向"))
        // P1-2:id 原样复制强调必须存在(真机教训:模型意译 id 导致全弃)
        assertTrue(brief.contains("逐字符原样复制"))
    }

    @Test
    fun lutCatalogBriefPoolFiltering() {
        val ids = com.galleryai.composition.engine.lut.LutCatalog.ALL.take(2).map { it.id }
        val brief = VisionEnhancer.lutCatalogBrief(pool = ids)
        assertTrue(brief.contains(ids[0]))
        assertEquals(5, brief.trim().lines().size)   // 标题+强调+表头+2 行
    }

    @Test
    fun noteForPromptStripsSourceTail() {
        assertEquals("给 AI 用的描述", VisionEnhancer.noteForPrompt(profile()))
        // 无来源尾巴时原样返回
        val p = profile().copy(note = "独立描述")
        assertEquals("独立描述", VisionEnhancer.noteForPrompt(p))
    }

    @Test
    fun systemPromptContainsCausalRequirementAndStatsHook() {
        val sys = VisionEnhancer.systemPrompt()
        assertTrue(sys.contains("不要选它"))
        assertTrue(sys.contains("实测色彩"))
        assertTrue(sys.contains("strengthRange") || sys.contains("强度上限"))
    }

    // ---------- 平台预设数据表不变量 ----------

    @Test
    fun platformPresetsAreWellFormed() {
        val presets = PLATFORM_PRESETS
        assertTrue("预设数量异常: ${presets.size}", presets.size >= 10)
        presets.forEach { p ->
            assertTrue("名称空: $p", p.name.isNotBlank())
            assertTrue("${p.name} 地址空", p.baseUrl.isNotBlank())
            assertTrue("${p.name} 地址需 http(s): ${p.baseUrl}", p.baseUrl.startsWith("http"))
            assertTrue("${p.name} 模型名为空", p.model.isNotBlank())
            assertTrue("${p.name} 缺少提示文案", p.note.isNotBlank())
        }
        // UI 用 baseUrl 相等判定选中态:重复会让两个 chip 同时点亮
        val urls = presets.map { it.baseUrl }
        assertEquals("baseUrl 重复: $urls", urls.size, urls.distinct().size)
        val names = presets.map { it.name }
        assertEquals("名称重复: $names", names.size, names.distinct().size)
    }

    @Test
    fun platformPresetsContainKeyPlatforms() {
        val names = PLATFORM_PRESETS.map { it.name }
        // 用户点名要的 + 内置 Key 所属平台,必须都在
        listOf("小米 MiMo", "DeepSeek", "智谱 GLM").forEach {
            assertTrue("缺平台预设: $it", it in names)
        }
        // DeepSeek 的视觉能力只在 -vision-exp 上,预设不能给纯文本模型名
        val deepseek = PLATFORM_PRESETS.first { it.name == "DeepSeek" }
        assertTrue("DeepSeek 预设须用视觉模型: ${deepseek.model}", deepseek.model.contains("vision"))
    }
}
