package com.galleryai.composition.engine.lut

import com.galleryai.composition.engine.SceneType
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 一条 LUT 推荐。UI 展示 [profile].displayName + [strength] + [reason]；
 * [scoreDelta] 只在成功做过应用后重评时有值。
 */
data class LutRecommendation(
    val profile: LutProfile,
    val strength: Float,
    /** 规则匹配分 0..1（题材/影调/色温/饱和余量/肤色安全/强度适配 的加权）。 */
    val matchScore: Float,
    /** 应用后重评的 composite 变化；null = 未评估（没有 rescorer）。 */
    val scoreDelta: Float?,
    /**
     * 排序分 = match + λ·delta。注意量纲（见 [LutRecommender] 类注释）：
     * delta 只在 match 差异小于决胜带宽的候选之间真正起作用，带外它只是记录值，
     * 不代表排序依据——不要拿这个字段对外解释"为什么它排第一"。
     */
    val rankScore: Float,
    /** 推荐理由：离线模板生成，指涉具体依据，不用感叹号。 */
    val reason: String,
    /**
     * 是否被**本地规则独立背书**:规则分能进「非 AI 候选」的前 [topN]——即本地
     * 推荐实际会给出的席位。UI 据此决定显示"本地匹配"图标——仅 AI 背书的条目
     * (靠 boost 豁免进榜)不该带本地图标,否则用户分不清这条到底是本地推的还是
     * 只有 AI 推。
     *
     * 旧判定「match ≥ minMatch」经离线回放确认失效(P0:拦截 0/1440,全体候选
     * matchScore 都 ≥ 0.42)——AI 命中项因此永远显示双背书(2026-09-24 用户反馈),
     * 改用排名判定后"双背书 = AI 命中且本地 topN 内"才有区分力。
     */
    val localMatched: Boolean = true,
)

/**
 * 应用后重评的**注入点**。
 *
 * 推荐器本身保持纯 Kotlin（无 Android 依赖、可在 JVM 单测跑），而"套上去之后这张
 * 照片是变好还是变差"必须由构图引擎的评分器回答。因此把它抽成接口：
 *  - 生产实现由 ComposeEngine 提供（复用 CompositionRules 的三轴 + 同一块缓冲）；
 *  - 单测注入确定性的假实现，验证排序与剔除逻辑。
 *
 * 实现方**必须复用同一块工作图缓冲**：构图链路已证明瓶颈是每候选数 MB 分配的
 * GC/带宽，而不是算术。为 5 个候选各分配一块新工作图会把已有的 −39% 优化吃掉。
 */
interface LutRescorer {
    /**
     * 以 [strength] 套用 [lut] 后，构图综合分的变化量（正 = 变好）。
     * 返回 null 表示该候选无法评估（工作图不可用等），此时不参与 delta 排序。
     */
    fun deltaAfterApply(lut: Lut3D, strength: Float): Float?
}

/**
 * LUT 推荐器：硬过滤 → 规则打分 → 应用后重评 → 取前 N。
 *
 * **v2 量纲整改（重要）**：三轴 composite 的变化量级是 ±0.02，而 match 的最小
 * 分辨档约 0.12——直接把 delta 加进 rankScore，它的贡献（λ·delta ≈ 0.01）比
 * match 的分辨力小一个数量级，等于没加。所以重评的真实角色是这两个：
 *
 *  1. **沉底器**（2026-09-24 由"否决器"降级）：delta 低于 [rejectDelta] 的候选
 *     不再剔除，而是排到列表最末并在理由里注明"套用后构图评分下降"。
 *     改为沉底的原因：剔除会让"AI 推荐的影调"在列表里**消失**（详情区有、列表无），
 *     用户明确要求它可见——依据变弱可以如实标注，静默丢弃不行。
 *  2. **同分决胜**：match 落在 [tieBreakEpsilon] 带内的候选才有资格按
 *     `match + lambda·delta` 重排——带内 match 本来就近乎相等，delta 的
 *     小量级在这里才够用。
 *
 * 带外的候选按 match 原序保留，delta 只记录不参与排序。
 *
 * 设计要点：
 *  - **允许"不推荐"**。所有候选都低于 [minMatch]、或重评后明显变差时返回空列表，
 *    理由是"这张照片的色彩本身已经成立"——与构图侧的 keepOriginal 同一条原则。
 *  - **重评只做 Top N**。[rescoreTop] 默认 5：规则打分是微秒级的，重评不是，
 *    没必要为 20 个候选都跑一遍评分器。
 *  - **[rejectDelta] / [lambda] / [tieBreakEpsilon] 都是初值**，要在基准集上实测
 *    delta 分布后定标（集成步骤 S4 的验收项），不要当成已校准的结论。
 */
/**
 * 构图上下文(审美升维 §3.2「结构反向指导调色」的入参)。
 *
 * 只取 4 个与本议题直接相关的轴,不是整个 CompositionScore:
 * 传整个评分对象会让本类反向依赖 model 包,而它必须保持纯 Kotlin 可单测。
 * 全部字段来自**原图**评分(套 LUT 前后不变),所以它只影响规则分,
 * 不影响重评 delta 的口径。
 */
data class StructureContext(
    /** 原图色相和谐度:低 = 色彩杂乱,黑白/低调 LUT 有救场价值。 */
    val colorHarmony: Float,
    /** 原图边界简洁度:低 = 背景干扰多。 */
    val boundarySimplicity: Float,
    /** 原图主体隔离度:高 = 主体清晰,救场才成立(主体糊时黑白也救不回来)。 */
    val subjectIsolation: Float,
    /** 原图纵深分层:高 = 空气透视珍贵,忌重压对比。 */
    val depthLayering: Float,
    /** 原图影调层次:高 = 影调结构成立,黑白救场不会把画面压成灰板。 */
    val tonalStructure: Float,
)

/** 一次评估的中间结果(提成文件级:席位策展需要跨函数签名)。 */
internal data class LutEval(
    val p: LutProfile,
    val match: Float,
    val strength: Float,
    val delta: Float?,
    val reason: String,
)

class LutRecommender(
    private val minMatch: Float = 0.42f,
    private val rescoreTop: Int = 5,
    /** 仅在 match 差异小于 [tieBreakEpsilon] 的候选之间作为决胜权重。 */
    private val lambda: Float = 8f,
    /** 同分决胜带宽度：match 差异在此以内才用 delta 重排。 */
    private val tieBreakEpsilon: Float = 0.02f,
        /**
         * 重评"沉底"阈值(2026-09-24 语义变更):delta 低于此值的候选**不再剔除**,
         * 而是排到列表末尾并在理由里注明"套用后构图评分下降"——用户要求 AI 推荐
         * 必须可见,宁可排在本地推荐之后也不静默消失。
         */
        private val rejectDelta: Float = -0.020f,
        /**
         * P2-1 色彩硬否决与构图分下降的**量级分界**:构图分 delta 的实际量级
         * 约 ±0.05,色彩硬否决固定返回 -1f——低于此界即色彩损伤(理由文案不同)。
         */
        private val hardVetoDelta: Float = -0.5f,
    /**
     * **本地推荐**席位上限(2026-09-24 语义收窄):AI 命中项与沉底项不计入此上限,
     * 否则 AI 低优先项会被本地项挤掉(用户反馈的现象)。列表总长 ≤
     * LutAiFusion.MAX_PICKS(3) + topN + 沉底项。
     */
    private val topN: Int = 3,
) {

    fun recommend(
        stats: ColorStats,
        scene: SceneType,
        profiles: List<LutProfile> = LutCatalog.ALL,
        rescorer: LutRescorer? = null,
        lutOf: ((LutProfile) -> Lut3D?)? = null,
        /** AI 影调加成(方案 §4.1):返回 0..1 的契合度;null = 无 AI(现行为)。
         *  **只加不减**——未命中项 finalMatch == matchScore,与 AI 关闭逐位一致。 */
        aiBoost: ((LutProfile) -> Float)? = null,
        /**
         * scene 条件化反馈权重(P1-1②③):lutId → 0.6~1.0(冷启动恒 1.0)。
         * 由服务层闭包注入(scene 只在打分层可知);null = 不启用。
         */
        sceneCtrOf: ((String) -> Float)? = null,
        /**
         * 探索位候选(P1-1④):曝光低于全池中位数的 lutId 集合。非空时,
         * 输出第 3 位若不是低曝光候选、且存在"规则分进前 [rescoreTop]"的低曝光
         * 候选,则用后者替换——保证新 LUT 有曝光,否则反馈永远没有数据。
         */
        lowExposureIds: Set<String> = emptySet(),
        /**
         * 强度先验(P2-2):lutId → (实测平均强度, 采纳次数) 或 null(该 LUT 无记录)。
         * 采纳次数越多越信实测值(贝叶斯融合 n0=3);回调本身为 null = 无数据
         * (与旧版逐位一致)。
         */
        strengthPrior: ((LutProfile) -> Pair<Float, Int>?)? = null,
        /**
         * 构图上下文(审美升维 §3.2):null = 无上下文,与旧版**逐位一致**。
         * 非 null 时对"杂乱背景推黑白/低饱和"加 0.12 结构分、对"高纵深压黑位"
         * 扣 0.10——这些都是规则分层面的加减,不参与重评 delta。
         */
        structure: StructureContext? = null,
    ): List<LutRecommendation> {
        // 足枪防护：只传 rescorer 不传 lutOf 会让重评**静默失效**（每个候选都拿不到
        // LUT、delta 全是 null），表现为"重评白跑但没有任何报错"。这种错最难受。
        require(rescorer == null || lutOf != null) {
            "传入 rescorer 时必须同时传 lutOf，否则重评会静默失效"
        }

        // ① 硬过滤 + ② 规则打分(乘用户权重倍率:「强化优先级」的唯一入口)
        //    再乘 AI 加成(方案 §4.1):仅对 AI 命中项生效,未命中项保持原值
        //    AI 命中的候选**豁免 minMatch 门槛**(2026-09-22 真机反馈修复):
        //    本地画像是色彩统计口径,模型是语义理解口径——两者判断维度不同,
        //    模型看好的 LOOK 不该因画像分低被整条剔除而永不可见。
        //    硬过滤(黑白源等必然出问题的组合)与重评否决**不豁免**,安全底线不破。
        val scored = ArrayList<Pair<LutProfile, Float>>(profiles.size)
        for (p in profiles) {
            if (!passesHardFilter(stats, p)) continue
            // P3-1 权重语义分离:用户显式(0.5~3.0) × 算法反馈(0.54~1.0)分别相乘,
            // 两者都可在日志里单独观察(见下方 weights 日志)——不再混在一个字段里。
            // P1-1:再乘 scene 条件化 CTR 权重(0.6~1.0;冷启动恒 1.0)。
            var m = matchScore(stats, scene, p) * p.weightMultiplier * p.feedbackMultiplier
            sceneCtrOf?.let { m *= it(p.id) }
            structure?.let { m += structureBonus(it, p) }
            val b = aiBoost?.invoke(p) ?: 0f
            if (b > 0f) m *= 1f + W_AI * b.coerceIn(0f, 1f)
            if (m < minMatch && b <= 0f) continue
            scored.add(p to m)
        }
        if (scored.isEmpty()) return emptyList()
        scored.sortByDescending { it.second }

        // 权重观察点(P3-1):仅当存在非默认权重时打一条,展示 top 候选的分解
        val topSlice = scored.take(rescoreTop)
        if (topSlice.any { it.first.weightMultiplier != 1f || it.first.feedbackMultiplier != 1f }) {
            com.galleryai.composition.engine.EngineLog.i(
                "LutRecommender",
                "weights top$rescoreTop: " + topSlice.joinToString {
                    "${it.first.id} uw=${"%.2f".format(it.first.weightMultiplier)}" +
                        " fw=${"%.2f".format(it.first.feedbackMultiplier)}"
                },
            )
        }

        // 诊断(2026-09-24):用户反馈"AI 命中的影调不出现在列表"——AI 命中项
        // 在排序链路上有多个剔除点(硬过滤/强度/重评),静默剔除无法定位。
        // 这里把每个 AI 命中项的去留与依据一次性打全,真机复现时一眼归因。
        if (aiBoost != null) {
            val hitIds = scored.filter { (aiBoost.invoke(it.first) ?: 0f) > 0f }
                .map { it.first.id }
            if (hitIds.isNotEmpty()) {
                com.galleryai.composition.engine.EngineLog.i(
                    "LutRecommender",
                    "ai hits in scored(${hitIds.size}): $hitIds" +
                        " | stats clipHi=%.3f clipLo=%.3f satP90=%.3f p05=%.3f".format(
                            stats.clipHighlight, stats.clipShadow, stats.satP90, stats.p05Lum,
                        ),
                )
            }
            // 被硬过滤拦下的 AI 命中项(单独列出——它们连 scored 都进不去)
            val hardBlocked = profiles.filter {
                (aiBoost.invoke(it) ?: 0f) > 0f && !passesHardFilter(stats, it)
            }.map { it.id }
            if (hardBlocked.isNotEmpty()) {
                com.galleryai.composition.engine.EngineLog.i(
                    "LutRecommender", "ai hits hard-filtered out: $hardBlocked",
                )
            }
        }

        // ③ 应用后重评（常规只对前 rescoreTop 个）
        //    AI 例外(2026-09-22 二次真机反馈修复):AI 命中的候选若排在 rescoreTop
        //    之外,连评估都进不去 → ⑤ 的前置通道永远取不到它,表现为"AI 推荐的
        //    LUT 始终不出现"。因此 AI 命中项**强制纳入评估**(仍走同一套
        //    强度/否决检查——套上去变差的保持剔除,安全底线不破)。
        val evaluated = ArrayList<LutEval>(scored.size)
        val aiPicksInScored = scored.filter { (aiBoost?.invoke(it.first) ?: 0f) > 0f }
        val toEvaluate = (scored.take(rescoreTop) + aiPicksInScored)
            .distinctBy { it.first.id }
        if (aiBoost != null && aiPicksInScored.isNotEmpty()) {
            val rankOf = scored.withIndex().associate { (i, pair) -> pair.first.id to i + 1 }
            com.galleryai.composition.engine.EngineLog.i(
                "LutRecommender",
                "ai in scored: ${aiPicksInScored.map { "${it.first.id}#${rankOf[it.first.id] ?: -1}" }}, rescoreTop=$rescoreTop",
            )
        }
        for ((p, m) in toEvaluate) {
            val s = proposeStrength(stats, p, strengthPrior?.invoke(p))
            if (s <= 0.05f) continue
            var delta: Float? = null
            val lut = lutOf?.invoke(p)
            if (rescorer != null && lut != null) {
                // 2026-09-24(用户诉求):重评变差**不再剔除**,改为排序阶段沉底——
                // "AI 推荐的影调必须能在列表里找到,哪怕优先级低于本地推荐"。
                // 依据变弱但可见,好过悄无声息地消失。
                delta = rescorer.deltaAfterApply(lut, s)
            }
            // localMatched 判定挪到 evaluated 全量建好后统一算(见 localTopIds):
            // 需要"非 AI 候选的 match 排名",单个候选在循环里算不出来。
            evaluated.add(LutEval(p, m, s, delta, reasonFor(stats, scene, p, s)))
        }

        // ④ 同分决胜：带内按 match+λ·delta 重排，带外按 match 原序
        val best = evaluated.maxOfOrNull { it.match } ?: return emptyList()
        val inBand = evaluated.withIndex()
            .filter { it.value.match >= best - tieBreakEpsilon }
            .sortedByDescending { it.value.match + lambda * (it.value.delta ?: 0f) }
        val bandIdx = inBand.map { it.index }.toSet()
        val rest = evaluated.withIndex()
            .filterNot { it.index in bandIdx }
            .sortedByDescending { it.value.match }

        // ⑤ 分组排序(2026-09-24,用户诉求:AI 推荐必须出现在列表里,按优先级排位):
        //
        //   组0 AI 命中 ∩ 本地背书(规则分进非 AI 前 topN)——双背书,最前
        //   组1 AI 命中(本地 topN 外,靠 boost 进榜)——其次,按 boost 降序
        //   组2 本地推荐(非 AI)——再其次,按 match 降序,占 topN 个席位
        //   组3 重评明显变差(不分成因)——沉底但**保留可见**,理由里注明
        //
        //   容量:AI 命中(≤ LutAiFusion.MAX_PICKS)+ 本地 topN + 沉底项,
        //   不再对整体 take(topN)——那正是"AI 低优先项被本地项挤掉"的成因。
        //
        //   历史(勿回退):
        //     - 2026-09-22 前:AI 命中项常进不了前 N → 完全不可见;
        //     - 2026-09-22:AI 命中整体前置 → 可见,但**重评否决仍剔除**,
        //       实测(书桌照片)3 条 picks 全被否决 → 详情区有、列表无;
        //     - 现在:否决降级为沉底,AI 项基本必现。
        val ordered = inBand + rest
        // 组装统一路径(AI 关闭时 boostOf 恒 0 → aiSide 空,行为与旧版一致:
        // ordered 序里的合格者占本地席位,变差者沉底)。
        val boostOf = { p: LutProfile -> aiBoost?.invoke(p) ?: 0f }
        val (aiSide, localSide) = ordered.partition { boostOf(it.value.p) > 0f }
        val aiGood = aiSide.filter { (it.value.delta ?: 0f) >= rejectDelta }.map { it.value }
        val aiPoor = aiSide.filterNot { (it.value.delta ?: 0f) >= rejectDelta }.map { it.value }
        val localGood = localSide.filter { (it.value.delta ?: 0f) >= rejectDelta }.map { it.value }
        val localPoor = localSide.filterNot { (it.value.delta ?: 0f) >= rejectDelta }.map { it.value }

        // ⑤ 本地三席位策展(审美升维 §1.4):不再"按 match 截断前 3 名"。
        // 依据:P0-1 质量报告实测每图 Top-3 内部 matchScore 跨度均值仅 0.032,
        // 纯按分数取前 3 等于把三个同门师兄弟塞进仅有的 3 个席位。
        // 席位顺序即展示顺序(还原 → 氛围 → 破格),不再按 rankScore 降序——
        // 这是有意的契约变更,单测同步改为"席位语义"断言。
        val seats = curateLocal(localGood, structure, topN, lowExposureIds)
        val localTopIds = seats.mapTo(HashSet()) { it.p.id }
        // 席位门槛 = 席位里最弱的 match:AI 命中项拿它对标"本地也肯推"的水平。
        // 用 curated 席位(而非 ordered 序第 topN 名)是为了让图标与列表永远自洽:
        // 策展会故意收一条 match 略低的氛围位,若门槛仍按旧口径计算,
        // 那条席位会被自己的图标判成"不算本地背书"。
        val localFloorMatch = seats.minOfOrNull { it.match }
        val localBacked: (LutEval) -> Boolean = { e ->
            if (boostOf(e.p) > 0f) localFloorMatch != null && e.match >= localFloorMatch
            else e.p.id in localTopIds
        }
        val (aiStrong, aiWeak) = aiGood.partition { localBacked(it) }
        val head: List<LutEval> = aiStrong.sortedByDescending { boostOf(it.p) } +
            aiWeak.sortedByDescending { boostOf(it.p) } +
            seats +
            (aiPoor + localPoor)

        /** Eval → 对外结果。沉底项按量级区分文案:P2-1 硬否决(-1f,色彩损伤)≠ 构图分下降。 */
        fun toRec(e: LutEval): LutRecommendation = LutRecommendation(
            profile = e.p,
            strength = e.strength,
            matchScore = e.match,
            scoreDelta = e.delta,
            rankScore = e.match + lambda * (e.delta ?: 0f),
            reason = when {
                (e.delta ?: 0f) <= hardVetoDelta ->
                    e.reason.trimEnd('。') + "；套用会造成色彩损伤（高光溢出/暗部压死或肤色漂移），建议避免。"
                (e.delta ?: 0f) < rejectDelta ->
                    e.reason.trimEnd('。') + "；套用后构图评分下降，建议谨慎。"
                else -> e.reason
            },
            localMatched = localBacked(e),
        )

        return head.map { toRec(it) }
    }

    // ---------------------------------------------------------------- 席位策展

    /**
     * 本地三席位策展(审美升维 §1.4):把"按分数截断前 3"换成"三种流派各占一席"。
     *
     * 为什么必须改:纯分数截断下,Top-3 的 matchScore 跨度均值只有 0.032——三条
     * 推荐在画像上几乎同质,等于把 3 个位子浪费成 1 个。用户要的是"这一张还能
     * 往哪几个方向走",不是"同一方向上最像的三条"。
     *
     * 席位语义(顺序即展示顺序):
     *  1. **还原质感**:优先 HNCS 影调(1D LUT + CLAHE,跨分辨率的光影质感),
     *     其次低攻击性 + 近中性色温的自然影调。第一眼必须"高级且不出错"。
     *  2. **氛围叙事**:与席位 1 画像距离 ≥ [PROFILE_DISTANCE_MIN] 的风格化候选
     *     (高攻击性或明确的冷暖/绿品倾向),提供审美对比。
     *  3. **破格探索**:画面"影调成立但色彩杂乱"时强推黑白(救场);否则沿用
     *     低曝光探索位(ε-greedy),保证长尾资产有曝光、反馈有数据。
     *
     * 刻意不做的事:不为了让三席"看起来不同"而牺牲分数下限——每个席位都只在
     * 已通过硬过滤/强度/重评的候选池里挑,安全底线不破。
     */
    internal fun curateLocal(
        pool: List<LutEval>,
        structure: StructureContext?,
        topN: Int,
        lowExposureIds: Set<String> = emptySet(),
    ): List<LutEval> {
        if (pool.isEmpty() || topN <= 0) return emptyList()
        if (pool.size == 1 || topN == 1) return pool.take(topN)

        val seats = ArrayList<LutEval>(topN)
        // 席位 1:还原质感。HNCS 影调优先——它们是"线性 LUT + 内容自适应 CLAHE"
        // 的管线产物,画质底子与 3D 拼图不在一个量级,拿来做第一眼最稳。
        val seat1 = pool.firstOrNull { it.p.hncsLook != null }
            ?: pool.firstOrNull {
                it.p.aggressiveness <= 0.85f && abs(it.p.warmthShift) < 0.03f
            }
            ?: pool.first()
        seats.add(seat1)

        // 席位 2:氛围叙事。必须是"另一种走向",同门师兄弟留给沉底/后续。
        val rest = pool.filter { it.p.id != seat1.p.id }
        if (rest.isEmpty()) return seats
        val moody = rest.filter {
            it.p.aggressiveness > 0.85f ||
                abs(it.p.warmthShift) >= 0.03f ||
                abs(it.p.castGreen) >= 0.02f ||
                it.p.contrastGain > 0.10f
        }
        val seat2 = moody.filter { profileDistance(it.p, seat1.p) >= PROFILE_DISTANCE_MIN }
            .maxByOrNull { it.match }
            ?: rest.maxByOrNull { profileDistance(it.p, seat1.p) }
            ?: return seats
        seats.add(seat2)

        if (topN < 3) return seats.take(topN)

        // 席位 3:破格探索。
        val rest2 = pool.filter { e -> seats.none { it.p.id == e.p.id } }
        if (rest2.isEmpty()) return seats
        // 分支 A(杂色拯救):影调结构成立 + 色彩杂乱 + 主体清晰 → 黑白不是"没色彩",
        // 是把观众的注意力从杂色拽回光影。三个条件缺一不可:
        // 影调不成立时转黑白只会得到一张灰板;主体不清晰时黑白也救不回来。
        val rescueMono = structure != null &&
            structure.tonalStructure >= 0.55f &&
            structure.colorHarmony < 0.42f &&
            structure.subjectIsolation >= 0.52f
        val monoSeat = if (rescueMono) {
            rest2.filter { it.p.isMono }.maxByOrNull { it.match }
        } else null
        // 分支 B(常规探索):低曝光候选优先——新 LUT 不进列表就永远没有曝光,
        // 反馈永远没有数据;没有低曝光候选时按质量顺位补位。
        val seat3 = monoSeat
            ?: rest2.firstOrNull { it.p.id in lowExposureIds }
            ?: rest2.first()
        seats.add(seat3)
        return seats
    }

    /**
     * 两条 LUT 的画像距离(0..~1,RMS of 归一化分量)。
     *
     * 归一化尺度取"一个明显可见的动作量":色温 0.06、饱和 0.30、对比 0.20、
     * 暗部 0.10、高光 0.10、攻击性 1.0。这样 0.25 的门槛含义是"至少在四分之一
     * 的特征维度上肉眼可辨",而不是被某个量纲大的字段单方面决定。
     */
    internal fun profileDistance(a: LutProfile, b: LutProfile): Float {
        val dw = (a.warmthShift - b.warmthShift) / 0.06f
        val ds = (a.saturationGain - b.saturationGain) / 0.30f
        val dc = (a.contrastGain - b.contrastGain) / 0.20f
        val dl = (a.liftShadow - b.liftShadow) / 0.10f
        val dr = (a.rollHighlight - b.rollHighlight) / 0.10f
        val da = (a.aggressiveness - b.aggressiveness)
        return (sqrt(dw * dw + ds * ds + dc * dc + dl * dl + dr * dr + da * da) /
            sqrt(6f)).coerceIn(0f, 1f)
    }

    /**
     * 构图特征 → 规则分的结构加成(审美升维 §3.2)。正负都是**规则分层**的加减,
     * 不进重评 delta;上下文为 null 时整段不执行,保证旧行为逐位不变。
     */
    internal fun structureBonus(st: StructureContext, p: LutProfile): Float {
        var bonus = 0f
        // 杂色救场:背景色彩杂乱但主体清晰 → 黑白与低饱和胶片是被低估的解法。
        if (st.colorHarmony < 0.42f && st.boundarySimplicity < 0.50f &&
            st.subjectIsolation >= 0.52f &&
            (p.isMono || p.saturationGain < -0.08f)
        ) {
            bonus += 0.12f
        }
        // 空气透视保护:远中近三层已成气候时,重压对比/重压黑位会把雾气压成死黑。
        if (st.depthLayering >= 0.70f && (p.contrastGain > 0.12f || p.liftShadow < -0.05f)) {
            bonus -= 0.10f
        }
        return bonus
    }

    // ------------------------------------------------------------------ 硬过滤

    /**
     * 只拦"套上去必然出问题"的组合，不做审美判断（那是打分的事）。
     * 题材不匹配**不在这里剔除**：SceneType 判定是决策树，本身有误判率，
     * 误杀一个好 look 的代价高于多留一个候选。
     */
    internal fun passesHardFilter(stats: ColorStats, p: LutProfile): Boolean {
        // 黑白源：只接受明确标注 mono 的 LUT
        if (stats.isMonochrome && !p.monoSafe) return false
        // 彩色源：黑白 LUT 是合法的"转黑白"选择，放行
        if (stats.clipHighlight > 0.15f && p.contrastGain > 0.02f) return false
        if (stats.clipShadow > 0.20f && p.contrastGain > 0.02f) return false
        if (stats.satP90 > 0.85f && p.saturationGain > 0.05f) return false
        if (stats.isLowLightNoisy && p.saturationGain > 0.15f) return false
        // 黑位抬升很大的 look 用在已经发灰的照片上只会更灰
        if (stats.p05Lum > 0.12f && p.liftShadow > 0.06f) return false
        return true
    }

    // ------------------------------------------------------------------ 规则打分

    /**
     * P1-2 权重 C-2:scene 0.30→0.26 / warmth 0.15→0.13,腾出 0.06 给色相亲和——
     * 照片主导色相落在 LUT 优势色相附近时加成,"柯达金配黄昏"这类色相级匹配
     * 从此可感知。顺序:sceneMatch/toneFit/warmthFit/hueMatch/satBudget/
     * skinSafety/intensityFit;和恒为 1.00(有测试钉死)。
     */
    internal val AXIS_WEIGHTS = floatArrayOf(0.26f, 0.20f, 0.13f, 0.06f, 0.10f, 0.15f, 0.10f)

    internal fun matchScore(stats: ColorStats, scene: SceneType, p: LutProfile): Float {
        val scores = floatArrayOf(
            sceneMatch(scene, p.scene),
            toneFit(stats, p),
            warmthFit(stats, p),
            hueMatch(stats, p),
            satBudget(stats, p),
            skinSafety(stats, p),
            intensityFit(stats, p),
        )
        var sum = 0f
        for (i in scores.indices) sum += AXIS_WEIGHTS[i] * scores[i]
        return sum.coerceIn(0f, 1f)
    }

    /**
     * P1-2 色相亲和:照片主导色相与 LUT 优势色相的圆周角距 → 余弦相似度。
     * - 黑白 LUT(mono)/ 色相动作量低(hueAffinityGain ≤ 0.35)→ 中性 0.5:
     *   色相不是它的主打轴,不打分也不罚分;
     * - 照片无色相信息(hueHist 全零)→ 中性 0.5;
     * - 角距 0° = 1.0(正中优势区),90° = 0.5,180° = 0.0(完全对立)。
     */
    internal fun hueMatch(stats: ColorStats, p: LutProfile): Float {
        if (p.isMono || p.saturationGain <= 0f) return 0.5f
        if (p.hueAffinityGain <= 0.35f) return 0.5f
        val dom = stats.dominantHue
        val hasHue = stats.hueHist.any { it > 0f }
        if (!hasHue) return 0.5f
        var d = abs(dom - p.hueAffinity) % 360f
        if (d > 180f) d = 360f - d
        val cos = kotlin.math.cos(Math.toRadians(d.toDouble())).toFloat()
        return ((cos + 1f) / 2f).coerceIn(0f, 1f)
    }

    internal fun sceneMatch(actual: SceneType, target: SceneType): Float = when {
        actual == target -> 1.0f
        target == SceneType.GENERAL -> 0.6f
        actual == SceneType.GENERAL -> 0.5f
        COMPATIBLE[actual]?.contains(target) == true -> 0.6f
        COMPATIBLE[target]?.contains(actual) == true -> 0.6f
        else -> 0.1f
    }

    /**
     * 影调相容：照片缺什么，LUT 补什么。
     *
     * **影调意图保护(审美升维 §1.1)**：原始公式的隐含前提是"暗了就该抬"，
     * 对刻意压暗的作品(伦勃朗光、剪影、夜景霓虹)等于强行洗成发灰糖水片。
     * 这里按 [ColorStats.lowKeyIntent] / [ColorStats.highKeyIntent] **连续插值**，
     * 而不是加 if 分支——意图强度 0 时必须与旧公式逐位一致(不变量②)，
     * 其余情况按比例过渡，避免连拍时在阈值附近横跳。
     */
    private fun toneFit(stats: ColorStats, p: LutProfile): Float {
        // 暗部塌陷 → 需要抬升；已经亮起来 → 抬升只会发灰
        val liftNeed = ((0.22f - stats.p05Lum) / 0.22f).coerceIn(0f, 1f) * 0.10f
        val liftFit = 1f - minOf(1f, abs(p.liftShadow - liftNeed) / 0.10f)
        // 高光顶到 0.95 以上 → 需要压高光（rollHighlight 为负）
        val rollNeed = -((stats.p95Lum - 0.90f) / 0.10f).coerceIn(0f, 1f) * 0.06f
        val rollFit = 1f - minOf(1f, abs(p.rollHighlight - rollNeed) / 0.08f)
        var fit = 0.6f * liftFit + 0.4f * rollFit

        val lowKey = stats.lowKeyIntent
        if (lowKey > 0f) {
            // 低调:需求侧抬升几乎归零(不再索取 liftShadow>0),改为要求压住暗部
            // 且高光有平滑滚降——这才是"暗部深邃 + 高光有神"的影视感配方。
            val lowLiftNeed = liftNeed * (1f - 0.9f * lowKey)
            val lowLiftFit = 1f - minOf(1f, abs(p.liftShadow - lowLiftNeed) / 0.10f)
            val lowRollFit = 1f - minOf(1f, abs(p.rollHighlight - (rollNeed - 0.02f * lowKey)) / 0.08f)
            val lowFit = 0.6f * lowLiftFit + 0.4f * lowRollFit
            fit += (lowFit - fit) * lowKey
        }

        val highKey = stats.highKeyIntent
        if (highKey > 0f) {
            // 高调:清透画面的敌人是硬反差(会把柔光层次切成块),奖励克制的负向对比。
            val contrastFit = 1f - minOf(1f, abs(p.contrastGain + 0.03f) / 0.06f)
            val highFit = 0.55f * contrastFit + 0.45f * fit
            fit += (highFit - fit) * highKey
        }
        return fit.coerceIn(0f, 1f)
    }

    /**
     * 色温方向一致性：**这是风格推荐，不是自动白平衡**。
     * 同向（暖图配暖调）保留氛围但幅度大会叠加；反向（暖图配冷调）是"修正"而非"风格"，
     * 不奖不罚。真正该被罚的是"已经很暖还叠一个强暖"，会上脸发橙。
     */
    private fun warmthFit(stats: ColorStats, p: LutProfile): Float {
        val same = (stats.warmth >= 0f) == (p.warmthShift >= 0f)
        if (!same) return 0.5f
        val amp = abs(stats.warmth) * abs(p.warmthShift)
        return (1f - minOf(1f, amp / 0.012f) * 0.5f).coerceIn(0f, 1f)
    }

    /** 饱和度余量：已经艳了就别再增艳，去饱和的 LUT 永远安全。 */
    private fun satBudget(stats: ColorStats, p: LutProfile): Float {
        if (p.saturationGain <= 0f) return 1f
        val headroom = 1f - ((stats.satP90 - 0.50f) / 0.40f).coerceIn(0f, 1f)
        val gainNorm = (p.saturationGain / 0.35f).coerceIn(0f, 1f)
        return (1f - gainNorm * (1f - headroom)).coerceIn(0f, 1f)
    }

    /** 肤色安全：没有肤色就不罚；肤色占比越高，越惩罚改动大的 LUT。 */
    private fun skinSafety(stats: ColorStats, p: LutProfile): Float {
        val exposure = (stats.skinRatio / 0.15f).coerceIn(0f, 1f)
        if (exposure <= 0f) return 1f
        return (1f - (1f - p.skinSafe) * exposure).coerceIn(0f, 1f)
    }

    /**
     * 强度适配：弱光/低对比的照片撑得住强 look，已经高对比的只能给清淡的。
     *
     * 低调意图会**衰减 dark 项**：暗调作品的克制感就是风格本身，因为"暗"就推
     * 高攻击性的浓烈 LUT，等于用最猛的工具去修一张不需要修的照片。
     */
    private fun intensityFit(stats: ColorStats, p: LutProfile): Float {
        val dark = ((0.30f - stats.p50Lum) / 0.30f).coerceIn(0f, 1f) *
            (1f - 0.85f * stats.lowKeyIntent)
        val flat = ((0.16f - stats.contrastGlobal) / 0.16f).coerceIn(0f, 1f)
        val need = 0.5f * dark + 0.5f * flat
        return (1f - minOf(1f, abs(p.aggressiveness - need * 1.4f)) * 0.6f).coerceIn(0f, 1f)
    }

    // --------------------------------------------------------------- 强度与理由

    /**
     * 推荐强度：从资产的默认强度出发，按这张照片的承受能力下调。
     * 上限永远不超过 [LutProfile.maxStrength]——那是按资产攻击性算出来的。
     *
     * P2-2 强度先验回灌：[prior] 非空(该 LUT 有采纳记录)时,把"用户实际用的
     * 强度"与 defaultStrength 做贝叶斯融合——`s = (default·n0 + avg·n)/(n0+n)`,
     * n0=3(等效先验样本数,待定标):采纳 3 次时实测与默认各占一半,20 次后
     * 几乎全信实测。只喂采纳记录的最终强度,不含中间拖动值。
     */
    internal fun proposeStrength(
        stats: ColorStats,
        p: LutProfile,
        prior: Pair<Float, Int>? = null,
    ): Float {
        var s = p.defaultStrength
        prior?.let { (avg, n) ->
            if (n > 0) {
                val n0 = 3f
                s = (p.defaultStrength * n0 + avg * n) / (n0 + n)
            }
        }
        if (stats.isNearClipping) s *= 0.7f
        if (stats.satP90 > 0.75f && p.saturationGain > 0f) s *= 0.8f
        if (stats.isMonochrome && p.monoSafe) s = minOf(s, 0.8f)
        return s.coerceIn(0f, p.maxStrength)
    }

    /**
     * 推荐理由：离线模板，语气参照 CritiquePhrases——克制、指涉具体、无感叹号。
     * 组成 = 「画面依据」+「这个 look 做了什么」，两句以内。
     */
    internal fun reasonFor(
        stats: ColorStats, scene: SceneType, p: LutProfile, strength: Float,
    ): String {
        val basis = when {
            p.isMono && !stats.isMonochrome -> "画面结构为主，转成黑白能压掉干扰色"
            stats.isMonochrome -> "原图已是单色"
            stats.skinRatio > 0.10f -> "肤色占画面 %.0f%%".format(stats.skinRatio * 100)
            stats.p05Lum < 0.10f -> "画面偏暗，最暗处亮度仅 %.2f".format(stats.p05Lum)
            stats.p95Lum > 0.94f -> "高光接近溢出（%.2f）".format(stats.p95Lum)
            stats.satP90 > 0.75f -> "已属高饱和（%.2f）".format(stats.satP90)
            stats.warmth > 0.05f -> "画面本身偏暖"
            stats.warmth < -0.05f -> "画面本身偏冷"
            stats.castGreen > 0.03f -> "存在绿色偏移（%.3f）".format(stats.castGreen)
            scene != SceneType.GENERAL -> "题材判定为%s".format(scene.displayName)
            else -> "影调分布均衡"
        }
        val effect = when {
            abs(p.warmthShift) > 0.05f ->
                if (p.warmthShift > 0) "这个 look 会把整体推向暖调" else "这个 look 会把整体推向冷调"
            p.saturationGain > 0.15f -> "这个 look 会明显提高饱和"
            p.saturationGain < -0.15f -> "这个 look 会压低饱和"
            p.contrastGain > 0.08f -> "这个 look 会加强反差"
            p.contrastGain < -0.08f -> "这个 look 会柔化反差"
            p.liftShadow > 0.03f -> "这个 look 会抬升暗部"
            p.rollHighlight < -0.03f -> "这个 look 会压住高光"
            else -> "这个 look 改动克制"
        }
        val s = "建议强度 %.0f%%".format(strength * 100)
        return "$basis，$effect；$s。"
    }

    internal companion object {
        /**
         * AI 加成权重(方案 §4.1):boost=1 时提升 35%——足以把本地 5-8 位的
         * 候选推进前 3(matchScore 带宽约 ±20%),但不足以让低匹配候选反超
         * (那些已被硬过滤/否决剔除)。只加不减,AI 关闭时逐位一致。
         */
        const val W_AI = 0.35f

        /**
         * 席位 2 的画像跨度门槛(审美升维 §1.4,初值 0.25)。
         * 低于它说明两条 LUT 在色温/饱和/对比/明暗上的动作几乎重合,
         * 不配占一个独立席位。待 P0 真值回放后按"席位间距离分布"定标。
         */
        internal const val PROFILE_DISTANCE_MIN = 0.25f

        /**
         * 题材相容表：明显同类的题材之间不当作不匹配。
         * 只列"确有审美共处空间"的组合，不追求完备。
         */
        val COMPATIBLE: Map<SceneType, Set<SceneType>> = mapOf(
            SceneType.LANDSCAPE to setOf(SceneType.STREET, SceneType.MINIMAL),
            SceneType.STREET to setOf(SceneType.LANDSCAPE, SceneType.PORTRAIT, SceneType.ARCHITECTURE),
            SceneType.PORTRAIT to setOf(SceneType.STREET),
            SceneType.ARCHITECTURE to setOf(SceneType.MINIMAL, SceneType.STREET),
            SceneType.MINIMAL to setOf(SceneType.ARCHITECTURE, SceneType.LANDSCAPE),
            SceneType.ANIMAL to setOf(SceneType.PORTRAIT),
            SceneType.FLOWER_MACRO to setOf(SceneType.ANIMAL),
        )
    }
}
