package com.galleryai.composition.ai

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import com.galleryai.composition.BuildConfig
import com.galleryai.composition.api.CompositionCloudMode
import com.galleryai.composition.util.rethrowIfCancellation
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

/** 五维分项评议(视觉冲击/原创表达/叙事/意图/技术完成度) */
data class VisionDimension(
    val name: String,
    val score: Int,
    val comment: String,
)

/** AI 建议裁剪框(归一化 0~1,左上原点,与引擎坐标约定一致) */
data class VisionCrop(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val reason: String,
)

/**
 * AI 对 LUT 的偏好项(方案:AI 接入 LUT 推荐)。
 * AI 只从内置目录闭集中选择,`id` 必须命中 LutCatalog;越权 id 由 LutAiFusion 拦截。
 */
data class AiLutPick(
    val id: String,
    /** 契合度 0..1(不是 LUT 品质分)。 */
    val boost: Float,
    /** 一句话理由(UI 直接展示,须指出照片里的具体视觉依据)。 */
    val why: String,
    /** AI 建议强度 0..1——仅记录,默认不采用(见方案 §4.2)。 */
    val strength: Float,
)

/**
 * 云端 AI 照片评议结果:
 * 总分 + 评语标签 + 评议导语 + 最成立之处 + 最值得的调整 + 五维分项评议 + 建议裁剪框
 * + LUT 偏好建议([lutPicks])与整图氛围([mood])。
 * 解析失败时整体降级为 null,UI 回退离线点评——离线永远保底。
 */
data class VisionEnhancement(
    /** 模型给出的总分;null = 本次没给分(UI 显示"未评分",而不是伪装成 0 分)。 */
    val score: Int?,
    val badge: String,
    val summary: String,
    val strength: String,
    val improvement: String,
    val scene: String,
    val dimensions: List<VisionDimension>,
    val crops: List<VisionCrop>,
    /** AI 影调偏好(方案 §3):缺失/非法一律空表——旧缓存与新模型缺该字段时自然降级 */
    val lutPicks: List<AiLutPick> = emptyList(),
    /** 整图氛围一句话(UI 说明条);null = 未给 */
    val mood: String? = null,
)

/**
 * 增强模式配置(OpenAI 兼容 /chat/completions 接口)。
 * 内置一把默认 Key(智谱 glm-4v-flash,免费)开箱即用;用户可在设置页
 * 换成自己的 Key / 任意兼容服务(通义兼容模式 / Moonshot / 本地 Ollama)。
 * ⚠️ 内置 Key 会随 APK 分发而被提取——仅限个人/内部分发,商业上架前必须移除。
 */
object VisionConfig {
    private const val PREFS = "vision_api"
    const val DEFAULT_BASE_URL = "https://open.bigmodel.cn/api/paas/v4"
    const val DEFAULT_MODEL = "glm-4v-flash"

    // 可选的内置 Key:**构建时注入**,仓库与源码中不含任何真实凭据。
    // 注入方式(二选一,见 README「构建配置」):
    //   ./gradlew -PVISION_API_KEY=xxx ...
    //   VISION_API_KEY=xxx ./gradlew ...
    // 未注入时为空串 → 内置来源不可用,用户必须在设置页填写自己的 Key。
    private val BUILT_IN_API_KEY: String get() = BuildConfig.VISION_API_KEY

    /** 本包是否内置了 Key(构建时注入)。为空表示纯开源构建,必须用户自填。 */
    fun hasBuiltInKey(): Boolean = BUILT_IN_API_KEY.isNotBlank()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun cloudMode(ctx: Context): CompositionCloudMode {
        val sp = prefs(ctx)
        val raw = sp.getString("cloud_mode", null)
        if (raw != null) return CompositionCloudMode.fromStorageKey(raw)
        return if (sp.getBoolean("enabled", false)) {
            CompositionCloudMode.AUTO_CLOUD_ENHANCE
        } else {
            CompositionCloudMode.OFFLINE_ONLY
        }
    }

    fun setCloudMode(ctx: Context, mode: CompositionCloudMode) {
        prefs(ctx).edit()
            .putString("cloud_mode", mode.storageKey)
            .putBoolean("enabled", mode != CompositionCloudMode.OFFLINE_ONLY)
            .apply()
    }

    /** 自动云端增强是否仅在非计费网络（Wi-Fi）下自动触发；默认开启。 */
    fun wifiOnly(ctx: Context): Boolean = prefs(ctx).getBoolean("cloud_wifi_only", true)
    fun setWifiOnly(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("cloud_wifi_only", v).apply()

    fun isEnabled(ctx: Context): Boolean = cloudMode(ctx) != CompositionCloudMode.OFFLINE_ONLY
    fun setEnabled(ctx: Context, v: Boolean) = setCloudMode(
        ctx,
        if (v) CompositionCloudMode.AUTO_CLOUD_ENHANCE else CompositionCloudMode.OFFLINE_ONLY,
    )

    /** 判断当前是否允许自动发起云端增强（遵守模式与仅 Wi-Fi 约束）。 */
    fun isAutoEnhanceAllowedNow(ctx: Context): Boolean {
        if (cloudMode(ctx) != CompositionCloudMode.AUTO_CLOUD_ENHANCE) return false
        if (effectiveApiKey(ctx).isBlank()) return false
        if (!wifiOnly(ctx)) return true
        return isUnmeteredNetwork(ctx)
    }

    /** 按需点击触发的“云端大师复核”是否就绪（允许在按需或自动模式下手动点击）。 */
    fun isOnDemandReady(ctx: Context): Boolean =
        cloudMode(ctx) != CompositionCloudMode.OFFLINE_ONLY && effectiveApiKey(ctx).isNotBlank()

    /** Phase 3 §4.2 实验开关：Grounding-First 深度语义定位重构（默认关闭）。 */
    fun groundingExperimental(ctx: Context): Boolean =
        prefs(ctx).getBoolean("grounding_experimental", false)

    fun setGroundingExperimental(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("grounding_experimental", v).apply()

    private fun isUnmeteredNetwork(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(false)

    /** 用户填写的自定义地址;空串 = 未填写。 */
    private fun storedBaseUrl(ctx: Context): String =
        prefs(ctx).getString("base_url", "")?.trim().orEmpty()

    /** 用户配置的地址(留空回退内置端点)。 */
    fun baseUrl(ctx: Context): String = storedBaseUrl(ctx).ifBlank { DEFAULT_BASE_URL }

    /**
     * 本次请求**真正要发**的地址。内置凭据只能发往内置端点。
     *
     * 旧实现让 baseUrl 与 Key 来源各自独立取值:用户改过地址、Key 又走内置时,
     * 内置凭据会被发到任意第三方域名——凭据泄露 + 对方白拿可用配额。
     * 端点与凭据必须同源,这是绑定而不是偏好。
     */
    fun effectiveBaseUrl(ctx: Context): String = when (source(ctx)) {
        VisionSource.BUILT_IN -> DEFAULT_BASE_URL
        VisionSource.CUSTOM -> baseUrl(ctx)
    }

    fun setBaseUrl(ctx: Context, v: String) = prefs(ctx).edit().putString("base_url", v.trim()).apply()

    /** 用户自己的 Key;空串 = 未配置(走内置 Key) */
    fun apiKey(ctx: Context): String = prefs(ctx).getString("api_key", "")?.trim().orEmpty()
    fun setApiKey(ctx: Context, v: String) = prefs(ctx).edit().putString("api_key", v.trim()).apply()

    /** 实际生效的 Key:按当前选择(自定义优先用户 Key,内置用内置 Key) */
    fun effectiveApiKey(ctx: Context): String = when (source(ctx)) {
        VisionSource.CUSTOM -> apiKey(ctx).ifBlank { BUILT_IN_API_KEY }
        VisionSource.BUILT_IN -> BUILT_IN_API_KEY
    }

    /**
     * 是否使用自定义 API(设置页显式选择,默认跟随"是否已配置 Key"以兼容旧配置)。
     * 老用户(无 use_custom 键)按 apiKey 是否非空推导一次,保持原行为。
     */
    fun useCustom(ctx: Context): Boolean =
        prefs(ctx).getBoolean("use_custom", apiKey(ctx).isNotBlank())

    fun setUseCustom(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("use_custom", v).apply()

    /**
     * 当前生效的 Key 来源:显式选择 + 有效性共同决定。
     *
     * 未注入内置 Key 的开源构建里,内置来源永远不成立——即使用户没显式
     * 勾选"自定义",也按 CUSTOM 处理(此时 apiKey 为空 → 请求不可用),
     * 否则会把空串当凭据发出去,换来一个看不懂的 401。
     */
    fun source(ctx: Context): VisionSource =
        if (useCustom(ctx) && apiKey(ctx).isNotBlank()) VisionSource.CUSTOM
        else if (hasBuiltInKey()) VisionSource.BUILT_IN
        else VisionSource.CUSTOM

    /**
     * 自定义配置是否可用:用户 Key 非空即可(地址留空回退内置端点,仍能工作)。
     * 原注释写"地址+Key 均非空"与实现不符——地址有默认值,永远不空。
     */
    fun isCustomReady(ctx: Context): Boolean = apiKey(ctx).isNotBlank()

    fun model(ctx: Context): String =
        prefs(ctx).getString("model", DEFAULT_MODEL)?.trim().orEmpty().ifBlank { DEFAULT_MODEL }

    fun setModel(ctx: Context, v: String) = prefs(ctx).edit().putString("model", v.trim()).apply()

    /**
     * 实际发请求用的模型名:**与端点/凭据同源绑定**——内置来源固定官方模型。
     *
     * 旧实现 model 一律读 prefs:用户在自定义配置里填过模型名(如 MiMo)后切回
     * 内置,请求变成「智谱端点 + 内置 Key + 自定义模型名」→ 智谱 1211「模型
     * 不存在」(2026-09-24 真机日志确认,现象 = 内置无响应、自定义正常)。
     * baseUrl/Key 早已同源(effectiveBaseUrl/effectiveApiKey),漏了 model。
     */
    fun effectiveModel(ctx: Context): String = when (source(ctx)) {
        VisionSource.BUILT_IN -> DEFAULT_MODEL
        VisionSource.CUSTOM -> model(ctx)
    }

    /** 请求读超时(毫秒):设置页可调,默认 20s,范围 10~60s。 */
    fun timeoutMs(ctx: Context): Int = prefs(ctx).getInt("timeout_ms", 20_000)
    fun setTimeoutMs(ctx: Context, v: Int) =
        prefs(ctx).edit().putInt("timeout_ms", v.coerceIn(10_000, 60_000)).apply()

    /** 待测模型列表(JSON 数组,上限 6 个):供设置页"批量测试模型"使用。 */
    fun candidateModels(ctx: Context): List<String> {
        val raw = prefs(ctx).getString("candidate_models", null) ?: return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optString(i).trim().takeIf { it.isNotBlank() }
            }
        }.getOrDefault(emptyList())
    }

    fun setCandidateModels(ctx: Context, models: List<String>) {
        val cleaned = models.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(6)
        val arr = org.json.JSONArray()
        cleaned.forEach { arr.put(it) }
        prefs(ctx).edit().putString("candidate_models", arr.toString()).apply()
    }

    /** 开关打开且有可用 Key(用户或内置)即可发起请求 */
    fun isConfigured(ctx: Context): Boolean =
        isEnabled(ctx) && effectiveApiKey(ctx).isNotBlank()
}

/** API Key 来源:内置(开箱即用)或用户自定义 */
enum class VisionSource { BUILT_IN, CUSTOM }

/**
 * 平台预设:一键填充 地址 + 建议模型(均为 OpenAI 兼容 /chat/completions 协议)。
 * note 提示 Key 获取或部署要点;用户选中后仍可自由改任何字段。
 */
data class PlatformPreset(
    val name: String,
    val baseUrl: String,
    val model: String,
    val note: String,
)

/**
 * 主流 OpenAI 兼容平台预设(国内可直连的在前)。
 *
 * **选型纪律(2026-09-23)**：本 App 的照片评议必须**图片输入 + JSON 输出**,
 * 预设里只放**确认支持视觉理解**的模型——放纯文本模型会让用户"配置成功但
 * 无法分析"(mimo 排查的同类坑)。note 里额外标注两件容易踩的事:
 *  ① 推理模型(思考默认开启)响应慢,如 Kimi K3;
 *  ② 需控制台先开通模型,如字节方舟。
 * 模型名带版本日期/`-exp` 的实验模型会随平台迭代变化,失效时用户可在
 * 模型名输入框手改。
 */
val PLATFORM_PRESETS = listOf(
    // 内置 Key 即智谱,放首位便于理解"系统内置模型"的来源
    PlatformPreset(
        "智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-4v-flash",
        "免费视觉模型(内置 Key 即此平台)",
    ),
    PlatformPreset(
        "小米 MiMo", "https://api.xiaomimimo.com/v1", "mimo-v2.6-flash",
        "全模态；推理模型，思考已自动关闭",
    ),
    PlatformPreset(
        "DeepSeek", "https://api.deepseek.com", "deepseek-v4-flash-vision-exp",
        "视觉能力在 -vision-exp 上，其余模型不收图",
    ),
    PlatformPreset(
        "通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen3-vl-plus",
        "视觉理解，兼容模式",
    ),
    PlatformPreset(
        "Kimi", "https://api.moonshot.cn/v1", "kimi-k3",
        "原生视觉；思考默认开启，响应较慢",
    ),
    PlatformPreset(
        "字节豆包", "https://ark.cn-beijing.volces.com/api/v3", "doubao-seed-2-1-turbo-260628",
        "需在方舟控制台先开通该模型，否则报模型不存在",
    ),
    PlatformPreset(
        "腾讯混元", "https://api.hunyuan.cloud.tencent.com/v1", "hunyuan-vision-1.5-instruct",
        "图生文；Key 以 sk- 开头",
    ),
    PlatformPreset(
        "硅基流动", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-VL-7B-Instruct",
        "多款开源视觉模型",
    ),
    PlatformPreset(
        "OpenRouter", "https://openrouter.ai/api/v1", "google/gemini-2.5-flash",
        "聚合网关，模型最全",
    ),
    PlatformPreset(
        "Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash-lite",
        "官方 OpenAI 兼容端点；需网络可达 Google",
    ),
    PlatformPreset("OpenAI", "https://api.openai.com/v1", "gpt-4.1-mini", "官方"),
    PlatformPreset(
        "Ollama 本地", "http://127.0.0.1:11434/v1", "qwen2.5vl:7b",
        "本地部署，Key 随意填",
    ),
)

/** 连接测试结果:成功带耗时,失败带可直接展示的原因 */
sealed class ConnectionTestResult {
    /**
     * [note] 非空表示"连通但有隐患"——最典型的是推理模型默认开启思考,
     * max_tokens 被思考吃光导致正文为空:测试看似通过,实际分析必然失败
     * (2026-09-23 自定义模型排查)。UI 必须把 note 一并展示,不能只报"成功"。
     */
    data class Success(
        val latencyMs: Long,
        val model: String,
        val note: String? = null,
    ) : ConnectionTestResult()
    data class Failure(val message: String) : ConnectionTestResult()
}

/**
 * 云端 AI 照片评议器:一张 768px JPEG 走 OpenAI 兼容接口,
 * 换回专业照片评议 + 建议裁剪框。任何失败(未配置/无网/超时/
 * 解析失败)一律返回 null,调用方回退离线结果——不阻塞、不让分析页报错。
 */
@Singleton
class VisionEnhancer @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    /** 增强是否可用(开关 + Key);VM 据此决定是否显示"生成中"占位 */
    fun available(): Boolean = VisionConfig.isConfigured(context)

    /**
     * 当前生效模型名 + **prompt 版本后缀**——评议缓存的键。
     *
     * 后缀纪律:prompt 的输出 schema/措辞发生**影响结果内容**的变化时递增。
     * 教训(2026-09-22):lutPicks 因 prompt 措辞被模型弃权→修正措辞后,
     * 旧缓存(空 picks)仍在命中,用户看到"改了但没变化"。键含版本号让旧结果
     * 自然失效、触发重新请求——换模型同理。
     * p4(2026-09-25):弃权门槛收紧(纯黑白灰才空)+ 目录强调 id 原样复制
     * (此前 glm-4v-flash 意译出 cool_calm/vibrant 全部越权)。
     * p5(2026-11-07):注入《摄影画面语言》《电影镜头设计》《摄影实战进阶宝典》
     * 蒸馏出的构图诊断清单(六步读图 + 术语纪律),improvement 改为必须落在
     * 取景/构图/虚实/曝光四段之一。清单体量受 CompositionLanguage.CHECKLIST_MAX_CHARS
     * 约束——prompt 越长,轻量模型执行得越少,不是越多越好。
     * p6(2026-11-09,vc185):`leica_silver_mono` 目录条目改名「银盐黑白」→「灰调」。
     * 目录文本属于 prompt 的一部分,改名即等于 prompt 变更,按第 ⑥ 条不变量必须
     * 递增后缀——否则旧缓存会带着"黑白"这个错误预期继续命中,让模型对着一张
     * 85% 彩度的图给出"黑白影调"的错误建议。
     */
    fun modelName(): String = "${VisionConfig.effectiveModel(context)}#p6"

    /**
     * 云端评议:整次增强有总预算,超时或失败一律返回 null 走离线保底。
     *
     * 两点与旧实现不同:
     * 1. **总预算**。旧实现只设了 connect/read 超时,一次增强在"首轮 + 无框追问"
     *    下最坏可拖到约 80 秒,用户早已离开页面。现在整次流程受 [TOTAL_BUDGET_MS]
     *    约束,超时即放弃并保留本地结果。
     * 2. **不再强制追问**。旧实现在模型返回空 crops 时自动再发一次请求;
     *    "这张图没有更好的裁剪"本身是合理结论,不应默认再花一次请求和一份
     *    上传流量去逼一个框出来。需要"再来一组方案"时由用户主动触发。
     *
     * @param lutPool 影调推荐池(P0-2,C-3 选②):非空时目录只注入池内条目——
     *   AI 的 picks 本来就要经 LutAiFusion 门控过滤到池内,注入池外条目是纯浪费;
     *   null(构图页路径)注入全目录。统计摘要在两种情况下都注入。
     */
    suspend fun enhance(
        bitmap: Bitmap,
        onPartial: ((String) -> Unit)? = null,
        onReviewJson: ((String) -> Unit)? = null,
        lutPool: List<com.galleryai.composition.engine.lut.LutProfile>? = null,
    ): VisionEnhancement? {
        if (!VisionConfig.isConfigured(context)) return null
        // 预算跟随用户超时配置:超时拉长则预算同步拉长,否则超时还没到预算先到
        val budget = (VisionConfig.timeoutMs(context) + 8_000L).coerceAtLeast(TOTAL_BUDGET_MS)
        return try {
            withTimeout(budget) {
                // 照片实测色彩摘要(P0-2 ③):让 AI 能做本地推荐器那种对照推理。
                // 统计失败不阻塞评议——brief 为 null 时只是少一段注入。
                val statsBrief = withContext(Dispatchers.IO) {
                    runCatching { colorBriefOf(bitmap) }.getOrNull()
                }
                // 零输出影响优化 B:流式优先——SSE 逐步回调 onPartial(原文预览,
                // 体感"等评议"从整段等待变首字 1-2s);最终结果仍是同一解析函数
                // 处理同一份模型输出,与整体模式逐字一致。流式失败(端点不支持
                // stream/解析异常)回退整体模式,行为与旧版完全相同。
                try {
                    requestReviewStream(bitmap, onPartial, onReviewJson, statsBrief, lutPool)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    e.rethrowIfCancellation()
                    android.util.Log.w(
                        "VisionEnhancer",
                        "stream review failed, falling back to non-stream: ${e.message ?: e.javaClass.simpleName}"
                    )
                    requestReview(bitmap, onReviewJson, statsBrief, lutPool)
                }
            }
        } catch (e: TimeoutCancellationException) {
            android.util.Log.w(
                "VisionEnhancer",
                "enhancement exceeded ${budget}ms budget, degraded to offline"
            )
            null
        } catch (e: Throwable) {
            // 契约是"超时或失败一律返回 null 走离线保底"。此前只捕超时,
            // API 错误(401/429/5xx → IOException)会穿透到调用方——
            // launchEnhancement 无兜底时直接把应用打崩(用户看到的
            // "分析到一半就消失"即此)。取消继续上抛,其余一律降级。
            e.rethrowIfCancellation()
            android.util.Log.w(
                "VisionEnhancer",
                "enhancement failed, degraded to offline: ${e.message ?: e.javaClass.simpleName}"
            )
            null
        }
    }

    /** 单轮评议:编码 → 请求 → 解析。取消继续上抛,不在这里吞掉。
     *  瞬时失败(限流/5xx/超时)自动重试一次;4xx 语义错误不重试。
     *  [onReviewJson] 在拿到模型输出的评议 JSON 原文时触发(缓存落盘用)。 */
    private suspend fun requestReview(
        bitmap: Bitmap,
        onReviewJson: ((String) -> Unit)? = null,
        statsBrief: String? = null,
        lutPool: List<com.galleryai.composition.engine.lut.LutProfile>? = null,
    ): VisionEnhancement? {
        val b64 = withContext(Dispatchers.IO) { encodeImage(bitmap) }
        val baseUrl = VisionConfig.effectiveBaseUrl(context)
        val key = VisionConfig.effectiveApiKey(context)
        val mdl = VisionConfig.effectiveModel(context)
        val timeout = VisionConfig.timeoutMs(context)
        val content = try {
            postChatCompletionsRetry(
                baseUrl, key, mdl,
                buildRequestJson(b64, colorBrief = statsBrief, pool = lutPool),
                timeoutMs = timeout,
            )
        } catch (e: ApiHttpException) {
            // 端点严格校验未知字段(thinking)时剥离重发——见 buildRequestJson 注释
            if (e.code != 400) throw e
            android.util.Log.w(
                "VisionEnhancer",
                "HTTP 400 with thinking field, retrying without: ${e.message}"
            )
            postChatCompletionsRetry(
                baseUrl, key, mdl,
                buildRequestJson(b64, colorBrief = statsBrief, pool = lutPool, disableThinking = false),
                timeoutMs = timeout,
            )
        } ?: return null
        val json = extractJsonContent(content) ?: return null
        onReviewJson?.invoke(json)
        val result = parseEnhancement(json) ?: return null
        android.util.Log.i(
            "VisionEnhancer",
            "review ok: score=${result.score ?: "n/a"} badge=${result.badge} " +
                "dims=${result.dimensions.size} crops=${result.crops.size}"
        )
        return result
    }

    /**
     * 流式单轮评议(零输出影响优化 B):SSE 逐块接收,增量内容经 [onPartial]
     * 回调(累积全文,供 UI 草稿预览);结束后走与整体模式**完全相同**的
     * extractJsonContent → parseEnhancement,结果逐字一致。
     * 返回评议 JSON 原文(缓存落盘用)。
     * 端点不支持 stream(部分兼容服务)会以 HTTP 4xx/解析失败暴露,由调用方回退。
     */
    private suspend fun requestReviewStream(
        bitmap: Bitmap,
        onPartial: ((String) -> Unit)?,
        onReviewJson: ((String) -> Unit)?,
        statsBrief: String? = null,
        lutPool: List<com.galleryai.composition.engine.lut.LutProfile>? = null,
    ): VisionEnhancement? {
        val b64 = withContext(Dispatchers.IO) { encodeImage(bitmap) }
        val baseUrl = VisionConfig.effectiveBaseUrl(context)
        val key = VisionConfig.effectiveApiKey(context)
        val mdl = VisionConfig.effectiveModel(context)
        val timeout = VisionConfig.timeoutMs(context)
        val content = try {
            postChatCompletionsStream(
                baseUrl, key, mdl,
                buildRequestJson(b64, colorBrief = statsBrief, pool = lutPool),
                timeoutMs = timeout,
                onDelta = onPartial,
            )
        } catch (e: ApiHttpException) {
            if (e.code != 400) throw e
            android.util.Log.w(
                "VisionEnhancer",
                "HTTP 400 with thinking field(stream), retrying without: ${e.message}"
            )
            postChatCompletionsStream(
                baseUrl, key, mdl,
                buildRequestJson(b64, colorBrief = statsBrief, pool = lutPool, disableThinking = false),
                timeoutMs = timeout,
                onDelta = onPartial,
            )
        } ?: return null
        val json = extractJsonContent(content) ?: return null
        onReviewJson?.invoke(json)
        val result = parseEnhancement(json) ?: return null
        android.util.Log.i(
            "VisionEnhancer",
            "review ok(stream): score=${result.score ?: "n/a"} badge=${result.badge} " +
                "dims=${result.dimensions.size} crops=${result.crops.size}"
        )
        return result
    }

    /**
     * 向当前配置的 OpenAI 兼容端点发送自定义请求体并抽取 JSON 正文（供 ContactSheetJudge 等复用）。
     * 自动处理 `thinking` 字段 400 回退、瞬时错误重试及总超时取消。
     */
    internal suspend fun postCustomVisionJson(
        bodyWithThinking: String,
        bodyWithoutThinking: String,
        budgetMs: Long = 10_000L,
    ): String {
        val baseUrl = VisionConfig.effectiveBaseUrl(context)
        val key = VisionConfig.effectiveApiKey(context)
        val mdl = VisionConfig.effectiveModel(context)
        if (key.isBlank()) throw ApiHttpException(401, "未配置 API Key")
        val timeout = minOf(VisionConfig.timeoutMs(context), budgetMs.toInt().coerceAtLeast(5_000))
        val extracted = kotlinx.coroutines.withTimeoutOrNull(budgetMs) {
            val content = try {
                postChatCompletionsRetry(baseUrl, key, mdl, bodyWithThinking, timeoutMs = timeout)
            } catch (e: ApiHttpException) {
                if (e.code != 400) throw e
                postChatCompletionsRetry(baseUrl, key, mdl, bodyWithoutThinking, timeoutMs = timeout)
            } ?: throw java.io.IOException("云端响应为空")
            extractJsonContent(content)
                ?: throw java.io.IOException("云端未返回合法 JSON 对比结果")
        }
        return extracted ?: throw java.net.SocketTimeoutException("云端复核超时（>${budgetMs / 1000}s）")
    }

    /**
     * 带一次重试的请求:网络抖动/限流(HTTP 408/429/5xx)/读超时属**瞬时失败**,
     * 退避 [RETRY_BACKOFF_MS] 后重试——免费额度限流(glm-4v-flash 高频 429)是
     * "评议失败"的最常见原因,一次重试能救回大半。4xx 语义错误(401 Key 错、
     * 404 模型名错)不重试:再试只会原样再失败一次,白烧预算。
     * 重试受 enhance 的总预算约束(超时后自然放弃)。
     */
    private suspend fun postChatCompletionsRetry(
        baseUrl: String,
        apiKey: String,
        model: String,
        body: String,
        timeoutMs: Int = 20_000,
    ): String? {
        var lastError: Exception? = null
        repeat(2) { attempt ->
            try {
                return postChatCompletions(baseUrl, apiKey, model, body, timeoutMs)
            } catch (e: ApiHttpException) {
                if (e.code !in RETRYABLE_HTTP_CODES) throw e
                lastError = e
            } catch (e: java.net.SocketTimeoutException) {
                lastError = e
            } catch (e: java.io.IOException) {
                // 非 HTTP 层网络错误(连接被重置等)同样值得一次重试
                lastError = e
            }
            if (attempt == 0) {
                android.util.Log.w("VisionEnhancer", "request failed(${lastError?.message}), retrying")
                kotlinx.coroutines.delay(RETRY_BACKOFF_MS)
            }
        }
        throw lastError ?: java.io.IOException("请求失败")
    }

    /** 最长边压到 768px,JPEG 80——控制 token 与流量,评议用途足够 */
    internal fun encodeImage(bitmap: Bitmap): String {
        val maxSide = maxOf(bitmap.width, bitmap.height)
        val src = if (maxSide > 768) {
            val f = 768f / maxSide
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * f).toInt().coerceAtLeast(1),
                (bitmap.height * f).toInt().coerceAtLeast(1),
                true,
            )
        } else bitmap
        val bos = ByteArrayOutputStream()
        src.compress(Bitmap.CompressFormat.JPEG, 80, bos)
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    /**
     * 照片 → 实测色彩摘要(P0-2 ③):降采样到最长边 ≤512 后跑
     * ColorStatsCalculator——与本地推荐器**同一个计算器、同一口径**,
     * AI 看到的数字与推荐打分依据同源;再由 [describeStats] 转自然语言。
     * 失败由调用方兜底(enhance 里 runCatching),不阻塞评议。
     */
    private fun colorBriefOf(bitmap: Bitmap): String {
        val maxSide = maxOf(bitmap.width, bitmap.height)
        val src = if (maxSide > 512) {
            val f = 512f / maxSide
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * f).toInt().coerceAtLeast(1),
                (bitmap.height * f).toInt().coerceAtLeast(1),
                true,
            )
        } else bitmap
        val pixels = IntArray(src.width * src.height)
        src.getPixels(pixels, 0, src.width, 0, 0, src.width, src.height)
        val stats = com.galleryai.composition.engine.lut.ColorStatsCalculator
            .computeFromArgb(pixels, src.width, src.height)
        return describeStats(stats)
    }

    internal fun buildRequestJson(
        imageB64: String,
        stream: Boolean = false,
        colorBrief: String? = null,
        pool: List<com.galleryai.composition.engine.lut.LutProfile>? = null,
        disableThinking: Boolean = true,
    ): String {
        val userText = buildString {
            append(userPrompt())
            if (!colorBrief.isNullOrBlank()) append('\n').append(colorBrief)
        }
        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt(pool?.map { it.id }))
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", JSONArray().apply {
                    put(JSONObject().apply {
                        put("type", "image_url")
                        put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$imageB64"))
                    })
                    put(JSONObject().apply {
                        put("type", "text")
                        put("text", userText)
                    })
                })
            })
        }
        return JSONObject().apply {
            put("model", VisionConfig.effectiveModel(context))
            put("messages", messages)
            put("temperature", 0.4)
            // glm-4v-flash 限制 max_tokens ∈ [1,1024];评论文案控制在 1~2 句以适配
            put("max_tokens", 1024)
            // 推理模型适配(2026-09-23 自定义模型排查):MiMo-V2.6 / GLM-4.5+ /
            // Qwen3 等思考型模型**默认开启思考**,思考 token 与正文共享
            // max_tokens——1024 会被思考吃光 → 正文/JSON 截断或为空,现象是
            // "延迟高 + 无法分析"(设置页测试连接还会误报通过,因为它只看
            // HTTP 2xx 与结构合法)。官方 SDK 示例要求显式关闭:
            // extra_body={"thinking":{"type":"disabled"}}。
            // 严格校验未知字段的端点会 400 → 见 postWithThinkingFallback 剥离重试。
            if (disableThinking) put("thinking", JSONObject().put("type", "disabled"))
            if (stream) put("stream", true)
        }.toString()
    }

    /**
     * 裁切定向追问载荷(单目标 JSON)。
     * M1 起不再自动触发——空 crops 不再强制追问。保留给用户主动
     * "再来一组裁剪方案"的入口复用(M3)。
     */
    internal fun buildCropsRequestJson(imageB64: String): String {
        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", cropsSystemPrompt())
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", JSONArray().apply {
                    put(JSONObject().apply {
                        put("type", "image_url")
                        put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$imageB64"))
                    })
                    put(JSONObject().apply {
                        put("type", "text")
                        put("text", "找出最能改进这张照片构图的 1~2 个裁切框,按系统要求输出 JSON。")
                    })
                })
            })
        }
        return JSONObject().apply {
            put("model", VisionConfig.effectiveModel(context))
            put("messages", messages)
            put("temperature", 0.6)
            put("max_tokens", 300)
        }.toString()
    }

    /**
     * 连接测试:用"极小图片 + 极短回复"发一次真实请求,验证地址/Key/模型名
     * 三要素是否可用。用图而非纯文本——部分视觉模型拒绝纯文本请求,
     * 8×8 纯色 JPEG 只有几十字节,token 成本可忽略。
     * 返回 [ConnectionTestResult.Success](含耗时)或 [ConnectionTestResult.Failure]
     * (HTTP 状态码映射为用户可读的原因)。
     */
    suspend fun testConnection(baseUrl: String, apiKey: String, model: String): ConnectionTestResult =
        withContext(Dispatchers.IO) {
            val url = baseUrl.trim().trimEnd('/')
            val key = apiKey.trim()
            val mdl = model.trim()
            when {
                url.isBlank() -> return@withContext ConnectionTestResult.Failure("接口地址为空")
                !url.startsWith("http") -> return@withContext ConnectionTestResult.Failure(
                    "接口地址需以 http(s):// 开头"
                )
                key.isBlank() -> return@withContext ConnectionTestResult.Failure("API Key 为空")
                mdl.isBlank() -> return@withContext ConnectionTestResult.Failure("模型名为空")
            }
            try {
                fun testBody(disableThinking: Boolean) = JSONObject().apply {
                    put("model", mdl)
                    put("messages", JSONArray().put(JSONObject().apply {
                        put("role", "user")
                        put("content", JSONArray().apply {
                            put(JSONObject().apply {
                                put("type", "image_url")
                                put("image_url", JSONObject().put("url", "data:image/jpeg;base64,${pingImageB64()}"))
                            })
                            put(JSONObject().apply {
                                put("type", "text")
                                put("text", "Reply with exactly: OK")
                            })
                        })
                    }))
                    put("temperature", 0.0)
                    put("max_tokens", 8)
                    // 与真实分析请求同构:显式关闭思考,让测试能反映真实路径
                    if (disableThinking) put("thinking", JSONObject().put("type", "disabled"))
                }.toString()
                val started = System.currentTimeMillis()
                // HTTP 2xx 且响应为合法 chat.completion 结构即算连通。
                // 但正文为空是"连通但不可用"的强信号(推理模型思考占满 token,
                // 或端点忽略结构约束)——如实回报,不再无事发生地报"成功"。
                val content = try {
                    postChatCompletions(url, key, mdl, testBody(true), timeoutMs = 15_000)
                } catch (e: ApiHttpException) {
                    if (e.code != 400) {
                        // 401/404/429 等:message 已是 describeHttpError 的可读原因
                        return@withContext ConnectionTestResult.Failure(
                            e.message ?: "HTTP ${e.code}"
                        )
                    }
                    // 端点严格校验未知字段:剥离 thinking 再试一次
                    postChatCompletions(url, key, mdl, testBody(false), timeoutMs = 15_000)
                } catch (e: Throwable) {
                    return@withContext ConnectionTestResult.Failure(
                        "响应结构异常：${e.message?.take(120) ?: "未知"}"
                    )
                }
                val latency = System.currentTimeMillis() - started
                val note = when {
                    content.isNullOrBlank() ->
                        "正文为空——该模型疑似强制思考或忽略 max_tokens，分析可能失败，建议换视觉模型"
                    latency > 15_000 ->
                        "响应较慢(${latency / 1000}s)，分析时可能超出总预算"
                    else -> null
                }
                ConnectionTestResult.Success(latency, mdl, note)
            } catch (e: java.net.SocketTimeoutException) {
                ConnectionTestResult.Failure("连接超时(15s)：地址不可达或服务无响应")
            } catch (e: java.io.IOException) {
                ConnectionTestResult.Failure("网络错误：${e.message ?: "无法连接到服务"}")
            } catch (e: Throwable) {
                e.rethrowIfCancellation()
                ConnectionTestResult.Failure("请求失败：${e.message ?: e.javaClass.simpleName}")
            }
        }

    /** 8×8 纯色 JPEG 的 base64——连接测试专用最小载荷 */
    internal fun pingImageB64(): String {
        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xFF808080.toInt())
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 60, bos)
        bmp.recycle()
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    /**
     * POST {baseUrl}/chat/completions,返回 choices[0].message.content。
     * 非 2xx 抛 IOException(错误体经 [describeHttpError] 映射为可读原因,
     * 原始报文进 logcat 便于排查 Key/模型名问题)。
     */
    private suspend fun postChatCompletions(
        baseUrl: String,
        apiKey: String,
        model: String,
        body: String,
        timeoutMs: Int = 20_000,
    ): String? {
        val url = URL(chatEndpoint(baseUrl))
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = timeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $apiKey")
        }
        return try {
            // 阻塞 I/O 放到 IO 调度器,并用 runCatching 把结果包成值——
            // 取消时子任务失败不应作为"子协程异常"外溢。
            coroutineScope {
                val worker = async(Dispatchers.IO) { runCatching { executeBlocking(conn, body) } }
                val outcome = try {
                    worker.await()
                } catch (e: CancellationException) {
                    // 取消(总预算超时 / 换图 / 退出页面):HttpURLConnection 的
                    // 阻塞读不响应线程中断,只有断开连接才能让它立刻失败返回,
                    // 否则协程要干等到 readTimeout 才真正结束。
                    runCatching { conn.disconnect() }
                    worker.cancel()
                    throw e
                }
                outcome.getOrThrow()
            }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /** 阻塞请求本体:只在 IO 线程调用。非 2xx 抛 [ApiHttpException](可读原因)。 */
    private fun executeBlocking(conn: HttpURLConnection, body: String): String {
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        if (code !in 200..299) {
            val err = runCatching { conn.errorStream?.bufferedReader()?.readText() }.getOrNull()
            android.util.Log.w("VisionEnhancer", "HTTP $code: ${err?.take(300)}")
            throw ApiHttpException(code, describeHttpError(code, err))
        }
        val resp = conn.inputStream.bufferedReader().readText()
        return JSONObject(resp)
            .getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .getString("content")
    }

    /**
     * SSE 流式版 POST:请求体须含 "stream": true。逐行读 `data: {...}`,
     * 累积 choices[0].delta.content;每块经 [onDelta](累积全文)回调供草稿预览。
     * 返回与整体模式相同的完整 content;[DONE] 或流结束即返回。
     * 非 2xx / 无任何增量数据抛异常(调用方回退整体模式)。
     */
    private suspend fun postChatCompletionsStream(
        baseUrl: String,
        apiKey: String,
        model: String,
        body: String,
        timeoutMs: Int = 20_000,
        onDelta: ((String) -> Unit)?,
    ): String? {
        val url = URL(chatEndpoint(baseUrl))
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            // 流式专用读超时:SSE 每来一个增量都会重置计时,所以这个值实际
            // 限制的是"两次增量之间的间隔"(含首增量)。推理模型思考期不吐
            // 正文增量时,读满用户级超时(20s)才失败会把总预算烧光——
            // 2026-09-23 实测 mimo-v2.6-flash:流式白等 17.6s 后回退,非流式
            // 只剩 10.4s,必然超预算。压到 10s,失败来得更早、回退更从容。
            readTimeout = minOf(timeoutMs, STREAM_READ_TIMEOUT_MS)
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Accept", "text/event-stream")
        }
        return try {
            coroutineScope {
                val sb = StringBuilder()
                // onDelta 在 IO 线程回调——主线程渲染由 VM 的 state 切换保证,
                // 这里不做线程跳跃(逐 token 跳主线程反而抖动)。
                val worker = async(Dispatchers.IO) {
                    runCatching {
                        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                        val code = conn.responseCode
                        if (code !in 200..299) {
                            val err = runCatching { conn.errorStream?.bufferedReader()?.readText() }.getOrNull()
                            android.util.Log.w("VisionEnhancer", "SSE HTTP $code: ${err?.take(300)}")
                            throw ApiHttpException(code, describeHttpError(code, err))
                        }
                        var gotAny = false
                        val reader = conn.inputStream.bufferedReader()
                        // 前导行探测:部分端点(实测 mimo-v2.6-flash)忽略 stream:true,
                        // 直接整体返回普通 chat.completion JSON——旧实现只认 data: 行,
                        // 整轮响应被丢弃并白烧一次往返(17.6s)。这里先探明形态再分流。
                        val peeked = ArrayList<String>(8)
                        var firstMeaningful: String? = null
                        while (peeked.size < 8) {
                            val l = reader.readLine() ?: break
                            peeked.add(l)
                            if (l.isNotBlank()) { firstMeaningful = l; break }
                        }
                        if (firstMeaningful == null) {
                            throw java.io.IOException("流式响应为空")
                        }
                        if (!firstMeaningful.trimStart().startsWith("data:")) {
                            val whole = (peeked + reader.readText()).joinToString("\n")
                            val content = runCatching {
                                JSONObject(extractJsonContent(whole) ?: whole)
                                    .getJSONArray("choices").getJSONObject(0)
                                    .getJSONObject("message").getString("content")
                            }.getOrNull().orEmpty()
                            if (content.isBlank()) {
                                throw java.io.IOException(
                                    "端点忽略 stream 且正文为空(端点可能不支持 stream)"
                                )
                            }
                            android.util.Log.i(
                                "VisionEnhancer",
                                "stream endpoint returned whole JSON (stream ignored), reused"
                            )
                            onDelta?.invoke(content)
                            return@runCatching content
                        }
                        for (raw in (peeked + reader.readLines())) {
                            val line = raw.trim()
                            if (!line.startsWith("data:")) continue
                            val payload = line.removePrefix("data:").trim()
                            if (payload.isEmpty()) continue
                            if (payload == "[DONE]") break
                            val deltaObj = runCatching {
                                JSONObject(payload)
                                    .getJSONArray("choices")
                                    .getJSONObject(0)
                                    .getJSONObject("delta")
                            }.getOrNull() ?: continue
                            // 推理模型(思考开启)的增量走 reasoning_content 字段:
                            // 只认 content 会把"正在思考"误判成"无增量" → 触发
                            // 回退重发一次完整请求(延迟翻倍)。任何字段有增量即
                            // 视为有效流;思考文本只用于"有增量"判定,不进正文。
                            val text = deltaObj.optString("content", "")
                            val reasoning = deltaObj.optString("reasoning_content", "")
                            if (text.isEmpty() && reasoning.isEmpty()) continue
                            gotAny = true
                            if (text.isNotEmpty()) {
                                sb.append(text)
                                onDelta?.invoke(sb.toString())
                            }
                        }
                        if (!gotAny && sb.isEmpty()) {
                            throw java.io.IOException("SSE 流无任何增量数据(端点可能不支持 stream)")
                        }
                        // 只收到思考增量、正文为空:回退整体模式取完整响应
                        // (带 thinking:disabled 的请求体),不再让调用方拿到空串
                        if (sb.isEmpty()) {
                            throw java.io.IOException("SSE 仅收到思考增量(reasoning_content)，正文为空")
                        }
                        sb.toString()
                    }
                }
                val outcome = try {
                    worker.await()
                } catch (e: CancellationException) {
                    runCatching { conn.disconnect() }
                    worker.cancel()
                    throw e
                }
                outcome.getOrThrow()
            }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /** 带 HTTP 状态码的 API 异常:重试判定需要区分"瞬时失败"与"语义错误"。 */
    class ApiHttpException(val code: Int, message: String) : java.io.IOException(message)

    companion object {
        /**
         * 从缓存的评议 JSON 原文恢复结果(零输出影响优化 A):
         * 原文即模型输出的 extractJsonContent 产物,走同一 parseEnhancement——
         * 与在线结果逐字同源,不存在"缓存版本偏差"。
         */
        fun fromCachedJson(reviewJson: String): VisionEnhancement? =
            runCatching { parseEnhancement(reviewJson) }.getOrNull()

        /**
         * 整次增强的总预算(毫秒):编码 + 请求 + 解析全算在内。
         * 超时即放弃云端结果、保留本地结果,不让"生成中"无限转圈。
         *
         * 2026-09-23 从 25s 提到 40s:推理模型(思考型)首 token 延迟可到 10~20s,
         * 25s 下"流式首增量等待 + 非流式重试"两段叠加必然超预算——实测
         * mimo-v2.6-flash:17.6s(流式无增量)+10.4s(非流式)刚好耗尽 28s。
         * 预算只影响"放弃得早或晚",不增加常规请求的耗时。
         */
        const val TOTAL_BUDGET_MS = 40_000L

        /**
         * 流式请求的读超时(SSE 增量间隔上限,含首增量)。
         * 见 postChatCompletionsStream 注释:把"端点无流式/思考期无增量"的
         * 失败从用户级超时(20s)提前到 10s,给非流式回退留下预算。
         */
        const val STREAM_READ_TIMEOUT_MS = 10_000

        /** 瞬时失败重试前的退避(毫秒):预算内只够一次重试,别贪。 */
        const val RETRY_BACKOFF_MS = 1_200L

        /** 视为瞬时失败、值得重试的 HTTP 状态码。 */
        val RETRYABLE_HTTP_CODES = setOf(408, 429, 500, 502, 503, 504)

        /** 裁剪框最小边长:再小没有实际意义。 */
        const val MIN_CROP_SIDE = 0.15f

        /** 两个方向的裁剪变化都小于此值 → 视为"等于原图",丢弃。 */
        const val MIN_CROP_CHANGE = 0.02f

        /**
         * 拼出 chat/completions 端点。用户常粘贴完整端点(含 /chat/completions),
         * 直接再拼会得到 "/chat/completions/chat/completions"(真机实测 404)——
         * 已含该路径的配置原样返回。
         */
        internal fun chatEndpoint(baseUrl: String): String {
            val b = baseUrl.trim().trimEnd('/')
            return if (b.endsWith("/chat/completions")) b else "$b/chat/completions"
        }

        /**
         * HTTP 错误码 → 用户可读原因(纯函数,可单测)。
         * OpenAI 兼容服务普遍返回 {"error":{"message":...}},优先透出服务端原文。
         */
        internal fun describeHttpError(code: Int, body: String?): String {
            val serverMsg = body?.let {
                runCatching {
                    JSONObject(it).optJSONObject("error")?.optString("message")?.trim()
                }.getOrNull()
            }.orEmpty()
            val hint = when {
                code == 401 || code == 403 -> "API Key 无效或无权限"
                code == 404 -> "接口地址或模型名不存在"
                code == 429 -> "请求过于频繁或额度不足"
                code in 500..599 -> "服务端错误"
                else -> "HTTP $code"
            }
            // 分隔符跟随提示语的语言:汉字结尾用全角冒号(半角冒号紧跟汉字是排版硬伤),
            // 纯 ASCII 提示(如 "HTTP 400")保留半角,否则拉丁文本后会出现一格空洞
            val sep = if (hint.last() in '\u4e00'..'\u9fff') "：" else ":"
            return if (serverMsg.isNotBlank()) "$hint$sep${serverMsg.take(120)}" else hint
        }

        fun systemPrompt(pool: Collection<String>? = null) =
            "你是一位摄影评论人,为摄影杂志撰写作品评议(photo critique)。" +
                "评议从读图起步:先说清画面里有什么、光线条件如何、视线会先落在哪里,再谈摄影语言的运用与表达是否成立。" +
                "措辞必须具体、克制、准确:评论要指涉画面中的具体元素与位置" +
                "(如「右下入画的行李箱」「天空占去上三分之一」「主体面部恰在光影分界处」);" +
                "禁止「画面简洁」「色彩丰富」「构图不错」这类放之四海皆准的空话;" +
                "不用感叹号,不堆砌赞美,不以第二人称发号施令(把「你应该」改为「若将…」)。" +
                com.galleryai.composition.engine.CompositionLanguage.AI_CHECKLIST +
                "必须只输出一个 JSON 对象,不要 markdown 代码块,不要任何多余文字。JSON 格式:" +
                "{\"score\":0到100的整数总分," +
                "\"badge\":\"四字以内的评语标签(如 耐人寻味/干净利落/锋芒初露/尚欠火候/平淡直白/喧宾夺主)\"," +
                "\"summary\":\"评议导语 2~3 句:先一句读图(这是什么画面、关键元素与光线),再一句判断(这张照片是否成立、为何)\"," +
                "\"strength\":\"最成立之处 1~2 句:画面中最站得住的一点——光影、时机、色彩关系或空间结构,须指涉具体画面内容\"," +
                "\"improvement\":\"最值得的调整 1~2 句:只提一处,必须是可执行的动作," +
                "并且落在取景(范围与机位)/构图(元素位置)/虚实(焦点与景深)/曝光(明暗与时机)" +
                "四段之一,末尾用一句话说清预期效果" +
                "(如「向左半步让出通道,把行人视线引向石桥,画面会多一层纵深」)\"," +
                "\"scene\":\"题材(人像/风光/建筑/美食/街拍/宠物/夜景/微距/其他 之一)\"," +
                "\"dimensions\":[" +
                "{\"name\":\"视觉冲击\",\"score\":0到100,\"comment\":\"1~2 句评议:这一维在画面里的具体表现\"}," +
                "{\"name\":\"原创性与作者表达\",\"score\":0到100,\"comment\":\"1~2 句评议:这一维在画面里的具体表现\"}," +
                "{\"name\":\"叙事与意义\",\"score\":0到100,\"comment\":\"1~2 句评议:这一维在画面里的具体表现\"}," +
                "{\"name\":\"意图与一致性\",\"score\":0到100,\"comment\":\"1~2 句评议:这一维在画面里的具体表现\"}," +
                "{\"name\":\"审美与技术完成度\",\"score\":0到100,\"comment\":\"1~2 句评议:曝光/对焦/景深/影调等技术面的具体表现\"}]," +
                "\"crops\":[{\"left\":0到1小数,\"top\":0到1,\"right\":0到1,\"bottom\":0到1," +
                "\"reason\":\"一句话说明这个裁切解决了什么构图问题\"}]," +
                "其中 crops 是建议裁剪框(归一化坐标,左上原点),最多 2 个。" +
                "绝大多数照片都有可优化的裁切方向:请认真找出来,通常给 1~2 个能明显改善构图的框" +
                "(例如裁掉边缘干扰物/地平线位置不当/主体偏移/留白失衡);" +
                "两个框必须针对不同问题(如一个处理边缘干扰、一个调整主体位置)," +
                "不要给出仅方向略有差异的近似框;裁切避免极端长条(宽高比不小于 2:5 或 5:2)," +
                "除非画面本身要求;" +
                "框的宽高都不小于 0.15,且至少在一个方向上真正裁掉画面" +
                "(只裁上下或只裁左右都可以,不要给等于原图的框);" +
                "若这张照片的构图确实已无改进空间,给空数组 [] 也是正确答案;" +
                // —— AI 影调建议(方案 §3):闭集目录 + 契合度语义 ——
                // 措辞纪律(2026-09-22 真机复现后修订):旧版写"可以给空数组 /
                // 空数组是被鼓励的答案"——glm-4v-flash 直接弃权(lutPicks=[],
                // 实测复现),改为「尽量给出 1~3 条相对最契合的」+ boost 区分度
                // 要求 + mood 格式约束,实测两张样图均稳定给出 2~3 条。
                "另外,从下方【可选影调目录】中挑出 1~3 个相对最契合这张照片的影调,写入 " +
                "\"lutPicks\":[{\"id\":\"目录中的 id\",\"boost\":0到1的契合度," +
                "\"why\":\"一句话指出画面中的具体依据(光线/色彩/题材),不超过20字\"," +
                "\"strength\":0到1的建议强度}];" +
                "boost 是契合度不是影调品质,多条之间要拉出区分(第一条 0.7~0.95,第二条 0.4~0.7," +
                "第三条 0.2~0.5),必须基于这张照片的实际画面选择,不要套用通用偏好;" +
                "绝大多数照片都能找到相对契合的影调,应尽量给出;" +
                "拿不准时也请给出你判断中最接近的 1 条,而不是弃权;" +
                "只有画面是纯黑/纯白/纯灰等完全没有任何色彩倾向时才给空数组;" +
                "why 必须指涉照片里的具体内容,不要写空泛形容词;" +
                "同时给 \"mood\":\"用 6 到 16 字描述这张照片的光线与色调氛围" +
                "(如 暖调黄昏,空气通透;冷调雨夜,霓虹湿润)\",不要只写一两个字的评价词。" +
                // —— P0-2(2026-09-23):对照推理要求 ——
                // 目录已扩为实测画像(走向|强度|适用画面),用户消息里也附了这张
                // 照片的实测色彩——boost 从"看名字猜"改为"对照推理"。
                "用户消息里附有这张照片的**实测色彩数据**,下方目录里每个影调也标注了" +
                "**实测色彩走向与强度上限**:选择时必须说明它补上了这张照片缺的什么," +
                "或强化了它已有的什么;若某个影调会与画面的既有色彩冲突" +
                "(例如画面已偏暖而该影调也大幅偏暖,或照片饱和度已偏高而该影调大幅增艳)," +
                "不要选它。" +
                lutCatalogBrief(pool)

        /**
         * LUT 目录闭集(方案 §3.1):模型不可能知道我们的影调库里有什么,
         * 注入目录既消除幻觉 id,也把"影调库能做什么"变成模型的推理约束。
         * 从 LutCatalog.ALL 运行时生成——导入自定义 LUT 后自动纳入。
         *
         * P0-2(2026-09-23)从 3 列扩为 5 列:量化画像经 [describeTone] 自然语言
         * 包装(模型读裸数字易翻车);[LutProfile.note] 的"来源"尾巴对选择无用,
         * 注入前截去。C-3 选②:[pool] 非空时只列池内条目——AI 的 picks 本来
         * 就要经 LutAiFusion 门控过滤到池内,列池外条目是纯浪费。
         */
        fun lutCatalogBrief(pool: Collection<String>? = null): String = buildString {
            append("\n【可选影调目录】(只能从下表选择 id,不得自创 id)\n")
            // 真机教训(2026-09-25):glm-4v-flash 曾把"名称"意译成自创英文 id
            // (cool_calm/vibrant),导致全部 picks 越权被滤——必须显式强调
            // id 是原样复制的机器标识。
            append("id 是机器可读标识(下划线英文),必须**逐字符原样复制**第一列,")
            append("禁止翻译、改写或自创;写错任何一个字符该条都会被丢弃。\n")
            append("id | 名称 | 实测色彩走向 | 强度(默认/上限) | 适用画面\n")
            com.galleryai.composition.engine.lut.LutCatalog.ALL
                .filter { pool == null || it.id in pool }
                .forEach { p ->
                    append(p.id).append(" | ").append(p.displayName)
                        .append(" | ").append(describeTone(p))
                        .append(" | ").append(strengthRange(p))
                        .append(" | ").append(p.scene.displayName)
                        .append(" · ").append(noteForPrompt(p))
                        .append('\n')
                }
        }

        /** 画像 → 中文描述(纯函数,可单测)。阈值取自 LUT 库实测分布的分位点。 */
        internal fun describeTone(p: com.galleryai.composition.engine.lut.LutProfile): String {
            // 黑白影调:色温/饱和描述对它无意义,单列走向
            if (p.isMono) {
                return "黑白单色(肤色偏离 ΔE ${"%.1f".format(p.skinDe)}" +
                    if (p.skinSafe < 0.7f) ",对肤色影响较大)" else ",肤色安全)"
            }
            return buildString {
                append(
                    when {
                        p.warmthShift > 0.05f -> "明显偏暖"
                        p.warmthShift > 0.02f -> "略偏暖"
                        p.warmthShift < -0.05f -> "明显偏冷"
                        p.warmthShift < -0.02f -> "略偏冷"
                        else -> "色温中性"
                    }
                )
                append(
                    when {
                        p.saturationGain > 0.25f -> "、大幅增艳"
                        p.saturationGain > 0.10f -> "、增艳"
                        p.saturationGain < -0.25f -> "、大幅去饱和"
                        p.saturationGain < -0.10f -> "、去饱和"
                        else -> "、饱和度基本不变"
                    }
                )
                if (p.castGreen > 0.03f) append("、带绿调")
                if (p.castGreen < -0.03f) append("、带品红调")
                when {
                    p.contrastGain > 0.10f -> append("、强反差")
                    p.contrastGain < -0.10f -> append("、柔和反差")
                }
                if (p.liftShadow > 0.05f) append("、抬暗部")
                if (p.rollHighlight < -0.04f) append("、压高光")
                append("（肤色偏离 ΔE ").append("%.1f".format(p.skinDe))
                append(
                    if (p.skinSafe < 0.7f) "，对肤色影响较大）" else "，肤色安全）"
                )
            }
        }

        /** 强度区间(纯函数):AI 输出的 strength 受 maxStrength 约束,须让它知道。 */
        internal fun strengthRange(p: com.galleryai.composition.engine.lut.LutProfile): String =
            "默认${"%.0f".format(p.defaultStrength * 100)}%,上限${"%.0f".format(p.maxStrength * 100)}%"

        /** note → 提示词注入版:截去"来源:xxx"尾巴(溯源信息,对选择无用)。 */
        internal fun noteForPrompt(p: com.galleryai.composition.engine.lut.LutProfile): String {
            val cut = p.note.indexOf("；来源")
            return (if (cut > 0) p.note.substring(0, cut) else p.note).trim()
        }

        /**
         * ColorStats → 自然语言摘要(纯函数,可单测)。
         * 与 [describeTone] 配对使用:一个描述"这张照片现在是什么样",
         * 一个描述"每个影调会把它带向哪里"——AI 据此做对照推理。
         */
        internal fun describeStats(s: com.galleryai.composition.engine.lut.ColorStats): String =
            buildString {
                append("【这张照片的实测色彩】")
                append("整体")
                append(if (s.warmth > 0.05f) "偏暖" else if (s.warmth < -0.05f) "偏冷" else "色温中性")
                append("（暖偏 %+.3f）".format(s.warmth))
                append("；饱和度 P90 %.2f".format(s.satP90))
                append(if (s.satP90 > 0.75f) "（已偏高,慎选增艳）" else "（有余量）")
                append("；肤色占比 %.0f%%".format(s.skinRatio * 100))
                if (s.skinRatio > 0.10f) append("（肤色安全优先）")
                append("；最暗处 %.2f".format(s.p05Lum))
                if (s.p05Lum < 0.10f) append("（暗部已塌,慎选压暗）")
                append("；高光 %.2f".format(s.p95Lum))
                if (s.clipHighlight > 0.15f) append("（高光接近溢出,慎选增反差）")
                if (s.isMonochrome) append("；画面已是单色")
            }

        fun userPrompt() =
            "请为这张照片写一段作品评议:从读图开始,谈光影与画面结构,最后落到一处具体的调整建议。" +
                "同时认真检查画面,给出 1~2 个最值得的裁切(边缘干扰、主体位置、留白、地平线等)," +
                "按系统要求输出 JSON。"

        fun cropsSystemPrompt() =
            "你是摄影构图专家,为照片评议提供裁切方案。只输出一个 JSON 对象,不要 markdown,不要多余文字。" +
                "格式:{\"crops\":[{\"left\":0到1小数,\"top\":0到1,\"right\":0到1,\"bottom\":0到1," +
                "\"reason\":\"一句话说明裁切解决了什么构图问题,须指涉画面具体元素\"}]}" +
                "任务:找出最能改进这张照片构图的裁剪框,最多 2 个(归一化坐标,左上原点)。" +
                "优先解决:边缘干扰物、主体位置不佳、留白失衡、地平线过高过低。" +
                "框的宽高都不小于 0.15,且至少在一个方向上真正裁掉画面" +
                "(只裁上下或只裁左右都可以);" +
                "若确实没有值得的裁切,给空数组 [] 也可以"

        /**
         * 从模型回复中提取 JSON 串:剥掉 ```json 围栏,截取首个 { 到最后一个 }。
         * 模型偶尔无视"不要围栏"的指令,这里做宽容解析。
         */
        fun extractJsonContent(content: String): String? {
            var s = content.trim()
            if (s.startsWith("```")) {
                s = s.removePrefix("```json").removePrefix("```JSON").removePrefix("```")
                if (s.endsWith("```")) s = s.removeSuffix("```")
                s = s.trim()
            }
            val start = s.indexOf('{')
            val end = s.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            return s.substring(start, end + 1)
        }

        /** JSON → 裁切框列表:丢弃太小/翻转/接近全幅(≈没裁)的框 */
        fun parseCrops(json: String): List<VisionCrop> {
            val crops = mutableListOf<VisionCrop>()
            val arr = JSONObject(json).optJSONArray("crops") ?: return crops
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val l = c.optDouble("left", Double.NaN)
                val t = c.optDouble("top", Double.NaN)
                val r = c.optDouble("right", Double.NaN)
                val b = c.optDouble("bottom", Double.NaN)
                if (listOf(l, t, r, b).any { it.isNaN() }) continue
                val vf = VisionCrop(
                    left = l.toFloat().coerceIn(0f, 1f),
                    top = t.toFloat().coerceIn(0f, 1f),
                    right = r.toFloat().coerceIn(0f, 1f),
                    bottom = b.toFloat().coerceIn(0f, 1f),
                    reason = c.optString("reason").trim(),
                )
                val w = vf.right - vf.left
                val h = vf.bottom - vf.top
                // 太小 / 翻转:直接丢
                if (w < MIN_CROP_SIDE || h < MIN_CROP_SIDE) continue
                // 两个方向都几乎没变 = 等于原图,丢;但只裁上下或只裁左右是
                // 完全有效的操作(旧实现要求宽高都 <0.98,把这类方案一并拒了)
                if (1f - w < MIN_CROP_CHANGE && 1f - h < MIN_CROP_CHANGE) continue
                crops.add(vf)
            }
            return crops
        }

        /** JSON → 评议结果;summary 空判无效,分项与裁剪框缺失容忍为空列表 */
        fun parseEnhancement(json: String): VisionEnhancement? {
            return try {
                val obj = JSONObject(json)
                val summary = obj.optString("summary").trim()
                if (summary.isEmpty()) return null
                val dims = mutableListOf<VisionDimension>()
                obj.optJSONArray("dimensions")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val d = arr.optJSONObject(i) ?: continue
                        val name = d.optString("name").trim()
                        if (name.isEmpty()) continue
                        dims.add(
                            VisionDimension(
                                name = name,
                                score = d.optInt("score", 0).coerceIn(0, 100),
                                comment = d.optString("comment").trim(),
                            )
                        )
                    }
                }
                val crops = runCatching { parseCrops(json) }.getOrDefault(emptyList())
                // AI 影调偏好(方案 §3):解析容错——缺失/非法项逐个丢弃,不拖垮整份评议
                val picks = mutableListOf<AiLutPick>()
                obj.optJSONArray("lutPicks")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optString("id").trim()
                        if (id.isEmpty()) continue
                        picks.add(
                            AiLutPick(
                                id = id,
                                boost = o.optDouble("boost", 0.0).toFloat().coerceIn(0f, 1f),
                                why = o.optString("why").trim(),
                                strength = o.optDouble("strength", -1.0).toFloat()
                                    .coerceIn(-1f, 1f),
                            )
                        )
                    }
                }
                VisionEnhancement(
                    // 缺字段 / 越界 → null(未评分)。旧实现默认 0,模型漏字段时
                    // 用户会看到"评议得分 0"这种不存在的判断。
                    score = obj.optInt("score", -1).takeIf { it in 0..100 },
                    badge = obj.optString("badge").trim().ifBlank { "—" },
                    summary = summary,
                    strength = obj.optString("strength").trim(),
                    improvement = obj.optString("improvement").trim(),
                    scene = obj.optString("scene").trim().ifBlank { "其他" },
                    dimensions = dims,
                    crops = crops,
                    lutPicks = picks,
                    mood = obj.optString("mood").trim().takeIf { it.isNotEmpty() },
                )
            } catch (t: Throwable) {
                t.rethrowIfCancellation()
                android.util.Log.w("VisionEnhancer", "parse failed: ${t.message}")
                null
            }
        }
    }
}
