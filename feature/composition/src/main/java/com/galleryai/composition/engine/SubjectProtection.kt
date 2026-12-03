package com.galleryai.composition.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/**
 * 主体保护策略(纯几何,float 口径以便 JVM 单测)。
 *
 * 规划里的验收标准之一是"固定主体保护集无严重人脸截断"。此前评分链路里
 * 没有任何"脸被切"的判断:一个把人物从眼睛处裁断的候选,只要三分法/平衡
 * 得分高,照样能被推荐出来——而人脸被切是几乎所有人都无法接受的硬伤。
 *
 * 这里只处理**明确缺陷**:
 * - 脸被切一半(部分在内、部分在外)→ 罚;
 * - 脸完整包含 → 不罚;
 * - 脸完全在裁剪框外 → **不罚**(可能是刻意把人物排除在画面外,例如只取
 *   局部风光;这属于构图选择,不是执行缺陷);
 * - 下边缘正好落在**脖子/膝盖**上 → 罚(见 [jointCutPenalty]);
 * - 只切走主体 1%~8% 的**薄片** → 罚得比"完全排除"更重(见 [retentionPenalty])。
 *
 * 因此这里是"守住下限",不参与"哪个更好"的排序——不会改变好候选之间的相对
 * 关系,只把有硬伤的候选压下去。
 *
 * **禁区一律用平滑窗(sine)而不是 if 硬边**:硬边会让几何相差 1% 的两个候选
 * 分差跳变几十个百分点,排序结果随 mask 量化噪声抖;而"下边缘往下挪 2%"这种
 * 微小几何差异在观感上是连续的。详见各函数注释。
 */
object SubjectProtection {

    /** 人脸被截断时的排序罚系数(乘在 finalScore 上,只降不升)。 */
    const val FACE_TRUNCATION_PENALTY = 0.85f

    /**
     * 主体保留率罚的下限。保留率 1(主体全在框内)→ 不罚;保留率 0(完全排除)→ 降到这里。
     *
     * **这个值必须按 `finalScore` 的尺度定,不能按"百分比"直觉定。**
     * `finalScore = base × subjectSafety`,而 `base`(NIMA/构图融合分)实测约 0.50~0.55,
     * 所以「扣 15%」的真实含义是**百分制上扣 7.8 分**;而真机上候选之间决定胜负的
     * 改善量只有 0.015~0.03(例:0.5194 → 0.5378)。
     *
     * 旧值 0.85 的实测后果(24031PN0DC,室内人像):
     * - 单条候选最大影响 −0.078,是上述决胜边距的 **4.2 倍** —— 它没有"打破平局",
     *   而是在事实上**一票否决**;
     * - 该图 `penalized = 24/37`(65% 候选受罚),最差 `safe = 0.813`;
     * - 结果:全图只出 1 条建议,且几乎是原图不裁。
     *
     * 取 0.97 的依据:最大影响 = `base × (1 − 0.97) ≈ 0.016`,约为实测决胜边距的
     * **0.85 倍** —— 能决定"势均力敌"的两个候选谁在前,但**推翻不了明显更好的那个**。
     * 这正是本类早先声明的语义:「轻微罚,只用来打破平局,不足以颠倒明显差异」。
     *
     * 注意:若将来把 [subjectSafety] 从乘法改成加法小项,这个常量必须重新定标,
     * 不能照搬 —— 它和 `base` 的量级是绑定的。
     */
    const val RETENTION_PENALTY_FLOOR = 0.97f

    /** 安全边距:脸贴到裁剪边 2% 以内就当作有截断风险,避免"贴边但没切"忽上忽下。 */
    const val DEFAULT_MARGIN = 0.02f

    /**
     * 主体保留率 = 裁剪框内保留的 mask 质量 / 全图 mask 质量。
     *
     * 用来把"主体贴近边界"与"主体确实被截断"分开:此前只有 [maskCutFractionOnBorder]
     * 的边界带占比,主体贴边(没被切)也会被当成"裁掉了主体"而受罚。
     * 保留率只看**丢了多少质量**,贴边但没丢 → 接近 1 → 不罚。
     *
     * 只统计 `w >= 0.5` 的像素,与 [subjectBounds] 同一口径:分割在对象边缘是渐变值,
     * 把 0.01 的软边也算进总量,会让"只裁掉几像素软边"也掉进 4% 的薄片凹口。
     *
     * 没有 mask(如风光题材跳过分割)→ 返回 1(不罚,不给无证据的轴伪装判断)。
     */
    fun subjectRetention(
        mask: FloatArray?, maskSize: Int,
        cropLeft: Float, cropTop: Float, cropRight: Float, cropBottom: Float,
    ): Float {
        if (mask == null || maskSize <= 0 || mask.size < maskSize * maskSize) return 1f
        var total = 0f
        var inside = 0f
        for (y in 0 until maskSize) {
            val cy = (y + 0.5f) / maskSize
            val inY = cy >= cropTop && cy < cropBottom
            val rowBase = y * maskSize
            for (x in 0 until maskSize) {
                val w = mask[rowBase + x]
                if (w < 0.5f) continue
                total += w
                if (inY) {
                    val cx = (x + 0.5f) / maskSize
                    if (cx >= cropLeft && cx < cropRight) inside += w
                }
            }
        }
        if (total <= 0f) return 1f
        return (inside / total).coerceIn(0f, 1f)
    }

    /**
     * mask 外接框占画面宽度超过这个比例 → 判为"泛滥",不拿保留率评判裁剪。
     *
     * 实测依据(24031PN0DC,室内人像):u2netp 给出的主体框是
     * `[0.000, 0.156, 0.906, 0.625]` —— **横跨 90% 画面宽**,把书桌和显示器都框了进去。
     * 此时"保留率"实际在问"你有没有留住那张桌子",而裁掉杂乱背景恰恰是好构图该做的事,
     * 这条罚会与评价目标**反向**。
     */
    const val MASK_TRUST_MAX_WIDTH = 0.85f

    /**
     * mask 在自身外接框内的填充率下限:低于此值说明框里大部分不是主体。
     *
     * 与宽度判据互补 —— 宽度只拦"横跨整幅"的情况,填充率拦"细长条/散点"的 mask。
     */
    const val MASK_TRUST_MIN_FILL = 0.35f

    /**
     * 这份 mask 是否可信到可以用"保留率"去评判裁剪。
     *
     * 不可信的三种情况(都返回 false,调用方据此**跳过**保留率罚):
     * 1. 没有 mask / 尺寸不符 —— 无证据;
     * 2. 外接框宽度 ≥ [MASK_TRUST_MAX_WIDTH] —— 主体框泛滥,大概率把背景框进来了;
     * 3. 框内填充率 < [MASK_TRUST_MIN_FILL] —— 框里大部分格子不是主体。
     *
     * 设计原则与本包其它地方一致:**没有可信证据就不给判断**,而不是"给个凑合的判断"。
     * 跳过罚的代价是"漏掉一次可能的截断",而错误罚的代价是"把正确裁切压掉"——
     * 后者更贵,因为它会让整张照片退化成"不裁"。
     *
     * @param bounds 已算好的 [subjectBounds] 结果(复用,避免重复遍历);传 null 会重新算。
     */
    fun maskTrustworthy(
        mask: FloatArray?, maskSize: Int, bounds: FloatArray? = null,
    ): Boolean {
        if (mask == null || maskSize <= 0 || mask.size < maskSize * maskSize) return false
        val b = bounds ?: subjectBounds(mask, maskSize) ?: return false
        if (b.size < 4) return false
        val w = b[2] - b[0]
        val h = b[3] - b[1]
        if (w <= 0f || h <= 0f) return false
        if (w >= MASK_TRUST_MAX_WIDTH) return false

        var mass = 0f
        for (i in 0 until maskSize * maskSize) {
            val v = mask[i]
            if (v >= 0.5f) mass += v
        }
        val bboxCells = (w * maskSize) * (h * maskSize)
        if (bboxCells <= 0f) return false
        return mass / bboxCells >= MASK_TRUST_MIN_FILL
    }

    // ---------- 人脸解剖学包络:给污染 mask 做"不换模型"的净化 ----------

    /**
     * 包络只对"主体级人脸"生效(脸高 ≥ 画面高 6%),与 [NECK_MIN_FACE_HEIGHT] 同口径。
     * 人群/街拍里的小脸不构成人体尺度参照,拿它去推肩宽会把画面裁成一条竖带。
     */
    const val ENVELOPE_MIN_FACE_HEIGHT = 0.06f

    /** 头顶上方留白:超过 0.35 脸高以上的 mask 一律清零(吊灯/画框/吊柜)。 */
    const val ENVELOPE_TOP_CLEARANCE = 0.35f

    /** 肩宽半宽(以脸宽 W_f 为单位):正常成人肩宽 ≈ 2 脸宽,含自然摆臂留到 ±1.8。 */
    const val ENVELOPE_SHOULDER_HALF = 1.8f

    /**
     * 可用于推导包络的人脸框**最大宽度**(占画面宽比例)。
     *
     * 为什么要有这条闸:真机实测 ML Kit 在一张半身人像上给出的脸框是
     * `[0.163, 0.200, 0.829, 0.658]` —— **宽 66%**。拿它推肩宽,包络半径是 1.2 倍画面宽,
     * 等于"什么都不拦",净化静默失效;更糟的是如果这种错框**偏离**真人(检测到背景物件),
     * 包络会以错误中心去掐真人。所以超尺寸的脸框一律不参与包络 ——
     * 反正真正的特写(脸占半幅)本来也不需要包络,整幅都是人。
     */
    const val ENVELOPE_MAX_FACE_WIDTH = 0.5f

    /**
     * 肩宽包络的衰减 σ(单位同上)。
     *
     * 0.6 的选择是让"阈值 0.5 的等效截断"落在 `1.8 + √(2·0.6²·ln2) ≈ 2.51 W_f` 处:
     * 仍然远宽于真实肩宽(±1.0 W_f),但足以把横跨整幅的书桌/显示器压到 0.5 以下。
     * σ 越小切得越硬,越容易在"人物侧身/举手"时误删真手臂,故不取更小值。
     */
    const val ENVELOPE_SHOULDER_SIGMA = 0.6f

    /**
     * 人像 mask 的**解剖学包络净化**(2026-11-09,vc185 / 规划 §1.2)。
     *
     * ## 为什么需要
     * `u2netp` 在室内坐姿人像上给出的 32×32 显著性网格会把人物面前的**书桌、
     * 显示器、椅背**一起算成前景,实测 `bodyBox = [0.000, 0.156, 0.906, 0.625]`
     * ——横向占满 90% 画幅。连锁故障有两个:
     * 1. `bodyH / faceH = 4.08` 让膝盖禁区判不出"这是个站/坐姿全身";
     * 2. 任何"裁掉两侧桌面、聚焦人物"的合理裁剪都被 [subjectRetention] 记成
     *    "切掉了大片主体",把好裁切压成"不裁"。
     *
     * ## 做法
     * 不换模型、不改训练,只用**人体解剖学先验**给 mask 乘一层空间权重:
     * - 头顶上方 [ENVELOPE_TOP_CLEARANCE] 脸高以外 → 0(人头顶不会有躯干);
     * - 水平方向按"偏离主脸中心的归一化距离 d_x"给高斯肩宽包络,`d_x ≤ 1.8`
     *   全保留,之外按 [ENVELOPE_SHOULDER_SIGMA] 衰减。
     * - 多张主体级人脸取**逐点最大值**(不是求和):合照里两个人各自有自己的
     *   肩宽包络,取 max 才不会把旁人抹掉。
     *
     * ## 边界(重要的"不做什么")
     * - **绝不修改**传给 `CompositionRules.subjectIsolation` 的原始 mask —— 原图
     *   全幅构图评分指纹必须逐位不变(第 ⑤ 条不变量)。本函数只在 [subjectSafety]
     *   这条"减分"路径上用。
     * - 没有主体级人脸 → 返回 `null`(调用方回落到原始 mask):风光/静物/微距
     *   没有解剖学参照,硬套包络只会凭空编出一条不存在的判断。
     * - 没有任何像素被改变 → 返回 `null`:避免为"本来就干净"的 mask 白拷一遍
     *   1024 个 float(每个候选一次,候选量大时是纯浪费)。
     *
     * @return 净化后的新数组(调用方负责持有);不适用时 `null`。
     */
    fun anatomicalEnvelope(
        mask: FloatArray?, maskSize: Int, faceBoxes: List<FloatArray>,
    ): FloatArray? {
        if (mask == null || maskSize <= 0 || mask.size < maskSize * maskSize) return null
        // 只保留"主体级"人脸,并预先算好中心/宽/高,避免在双层循环里反复取下标
        var faces: MutableList<FloatArray>? = null
        for (f in faceBoxes) {
            if (f.size < 4) continue
            val w = f[2] - f[0]
            val h = f[3] - f[1]
            if (w <= 0f || h <= 0f) continue
            if (h < ENVELOPE_MIN_FACE_HEIGHT) continue
            // 超尺寸脸框 = 检测器出错(真机见过 66% 宽的框),按"无脸"处理
            if (w > ENVELOPE_MAX_FACE_WIDTH) continue
            val cx = (f[0] + f[2]) * 0.5f
            val headTop = f[1]                       // 脸框顶 ≈ 发际线,头顶再往上留白
            if (faces == null) faces = ArrayList(2)
            faces.add(floatArrayOf(cx, headTop, w, h))
        }
        val tuned = faces ?: return null

        val n = maskSize.toFloat()
        val out = FloatArray(maskSize * maskSize)
        var touched = false
        val sigma2 = 2f * ENVELOPE_SHOULDER_SIGMA * ENVELOPE_SHOULDER_SIGMA
        for (y in 0 until maskSize) {
            val cy = (y + 0.5f) / n
            val rowBase = y * maskSize
            for (x in 0 until maskSize) {
                val src = mask[rowBase + x]
                if (src <= 0f) continue
                val cx = (x + 0.5f) / n
                var keep = 0f
                for (i in tuned.indices) {
                    val f = tuned[i]
                    // 头顶以上:该脸认为这一行不可能是躯干
                    if (cy < f[1] - ENVELOPE_TOP_CLEARANCE * f[3]) continue
                    val d = abs(cx - f[0]) / f[2]
                    val w = if (d <= ENVELOPE_SHOULDER_HALF) {
                        1f
                    } else {
                        val e = d - ENVELOPE_SHOULDER_HALF
                        exp(-(e * e) / sigma2).toFloat()
                    }
                    if (w > keep) keep = w
                    if (keep >= 1f) break
                }
                out[rowBase + x] = src * keep
                // 只有"可能进外接框/进保留率统计"的像素被削掉了才算真的改了
                if (!touched && src >= 0.5f && keep < 1f) touched = true
            }
        }
        return if (touched) out else null
    }

    /** 便于调用方与诊断日志复用:"如果包络生效,安全判定实际用的是哪份 mask"。 */
    fun safetyMask(
        mask: FloatArray?, maskSize: Int, faceBoxes: List<FloatArray>,
    ): FloatArray? = anatomicalEnvelope(mask, maskSize, faceBoxes) ?: mask

    /**
     * 保留率的**薄片切割**区间上限:只切走主体 0~8% 质量。
     *
     * 为什么单独一档:观感上"切掉一个角/半只手"比"整块不要"更刺眼——后者是
     * 刻意构图(只拍风光),前者是**没留神切到了**。所以在这个区间里罚得比
     * 保留率 0 的保守下限更重,形成一个"V 形凹口"。
     */
    const val EDGE_CUT_BAND = 0.08f

    /**
     * 薄片凹口的最深深度(从线性线上再往下压多少)。
     *
     * 旧值 0.25 让凹口底落到 0.606,即单条候选百分制 −20 分,比"完全排除主体"
     * 还重 —— 方向对但幅度失控,与 [RETENTION_PENALTY_FLOOR] 是同一个病。
     * 压到 0.10 后凹口底 = `0.9712 − 0.10 = 0.871`,仍**明显重于**完全排除的 0.97,
     * 但不再主导排序。
     */
    const val EDGE_CUT_DEPTH = 0.10f

    /** 凹口底部的硬地板,防止任何情况下罚到失衡。取值 = 凹口理论底 0.871 略下取整。 */
    const val EDGE_CUT_MIN_PENALTY = 0.87f

    /**
     * 保留率 → 排序罚系数。
     *
     * 线性从 1 降到 [RETENTION_PENALTY_FLOOR],再在 `(0, EDGE_CUT_BAND]` 上叠一个
     * `sin` 凹口:凹口两端与线性线**严格连续**(r=0 与 r=0.08 处 sin=0),最深处
     * 落在 r=4%(约 [EDGE_CUT_MIN_PENALTY])。
     *
     * 用 sin 而非 `if (r <= 0.08) 0.60`:阶梯会在 r=0.08 处跳变 30 个百分点,
     * 而 mask 是 32×32 量化网格,单格权重就接近 0.1%——一个边界格子的归属
     * 不同就能把同一候选的 subjectSafety 换掉一大截,排序会随机抖。sin 窗在
     * r≈0.001 时只压 0.4%,量化噪声被吸收,而 r=4% 时仍然全额生效。
     */
    fun retentionPenalty(retention: Float): Float {
        val r = retention.coerceIn(0f, 1f)
        val linear = RETENTION_PENALTY_FLOOR + (1f - RETENTION_PENALTY_FLOOR) * r
        if (r <= 0f || r >= EDGE_CUT_BAND) return linear
        val hit = sin(PI * r / EDGE_CUT_BAND).toFloat()
        return (linear - EDGE_CUT_DEPTH * hit).coerceAtLeast(EDGE_CUT_MIN_PENALTY)
    }

    /**
     * 多人照:取**所有**被截断人脸中最重的一档罚。
     *
     * 只保护主脸是不够的——合照里裁掉旁边那个人的半张脸,和裁掉主脸一样是硬伤
     * (规划 §C「多人合照优先保全人物」)。完全在框外的脸依旧不罚(可能刻意排除)。
     *
     * 入参用 [FloatArray] 的 `[l, t, r, b]`(归一化)而不是 RectF:单测里 RectF
     * 的方法返回默认值,只有纯 float 才测得了。
     */
    fun worstFaceTruncationPenalty(
        faceBoxes: List<FloatArray>,
        cropLeft: Float, cropTop: Float, cropRight: Float, cropBottom: Float,
        margin: Float = DEFAULT_MARGIN,
    ): Float {
        if (faceBoxes.isEmpty()) return 1f
        var worst = 1f
        for (f in faceBoxes) {
            if (f.size < 4) continue
            val p = faceTruncationPenalty(
                f[0], f[1], f[2], f[3],
                cropLeft, cropTop, cropRight, cropBottom, margin,
            )
            if (p < worst) worst = p
        }
        return worst
    }

    /**
     * 人脸截断罚系数(1 = 不罚)。
     *
     * 参数一律用归一化 float 而不是 RectF:单测里 RectF 的方法返回默认值
     * (构造器也是 no-op),用 RectF 写这段逻辑根本测不了。
     */
    fun faceTruncationPenalty(
        faceLeft: Float, faceTop: Float, faceRight: Float, faceBottom: Float,
        cropLeft: Float, cropTop: Float, cropRight: Float, cropBottom: Float,
        margin: Float = DEFAULT_MARGIN,
    ): Float {
        val fw = faceRight - faceLeft
        val fh = faceBottom - faceTop
        if (fw <= 0f || fh <= 0f) return 1f          // 没有有效人脸框

        var expandedLeft = cropLeft - margin
        var expandedTop = cropTop - margin
        var expandedRight = cropRight + margin
        var expandedBottom = cropBottom + margin

        // 完整包含(带边距)→ 不罚
        val contained = faceLeft >= expandedLeft && faceRight <= expandedRight &&
            faceTop >= expandedTop && faceBottom <= expandedBottom
        if (contained) return 1f

        // 相交面积(纯 float,不用 RectF)
        val interW = minOf(faceRight, expandedRight) - maxOf(faceLeft, expandedLeft)
        val interH = minOf(faceBottom, expandedBottom) - maxOf(faceTop, expandedTop)
        if (interW <= 0f || interH <= 0f) return 1f   // 完全在外:视为刻意排除

        return FACE_TRUNCATION_PENALTY
    }

    // ---------- 关节禁区:别在下巴/脖子、膝盖上下刀 ----------

    /** 脖子禁区最深罚(下边缘落在下巴下方约 10% 脸高处)。 */
    const val NECK_CUT_PENALTY = 0.55f

    /** 脖子禁区向上延伸:下边缘切进下颌(下巴以上 25% 脸高)也算。 */
    const val NECK_BAND_ABOVE = 0.25f

    /** 脖子禁区向下延伸:下巴以下 45% 脸高之后进入胸口,半身构图允许。 */
    const val NECK_BAND_BELOW = 0.45f

    /**
     * 脖子规则只对"主体级人脸"生效(脸高 ≥ 画面高 6%)。
     *
     * 人群/街拍里几十张小脸各自带一个脖子禁区,几乎任意一个裁剪下边缘都会
     * 落在某张脸的脖子上——那会把"穿过人群"这种正常构图误判成硬伤。
     */
    const val NECK_MIN_FACE_HEIGHT = 0.06f

    /** 膝盖禁区最深罚(比脖子轻:膝盖下刀只是别扭,不破坏人脸信息)。 */
    const val KNEE_CUT_PENALTY = 0.82f

    /** 膝盖禁区在身高中占的比例窗口(以主体外接框顶为 0,底为 1)。 */
    const val KNEE_BAND_FROM = 0.66f
    const val KNEE_BAND_TO = 0.82f

    /** 身高/脸高比下限:低于此值说明大概只是头像/胸口以上,膝盖根本不在画面里。 */
    const val KNEE_MIN_BODY_FACE_RATIO = 4.5f

    /**
     * 主体(mask)外接框,归一化 `[l, t, r, b]`;有效质量不足时返回 null。
     *
     * 阈值 0.5 用来剔掉软边权重:分割 mask 在对象边缘是渐变值,把 0.01 的
     * 像素也算进外接框会让框一路吃到画面边角。
     */
    fun subjectBounds(mask: FloatArray?, maskSize: Int, minMass: Float = 0.004f): FloatArray? {
        if (mask == null || maskSize <= 0 || mask.size < maskSize * maskSize) return null
        var left = maskSize
        var top = maskSize
        var right = -1
        var bottom = -1
        var mass = 0f
        for (y in 0 until maskSize) {
            val rowBase = y * maskSize
            for (x in 0 until maskSize) {
                val w = mask[rowBase + x]
                if (w < 0.5f) continue
                mass += w
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
            }
        }
        if (right < 0 || mass < minMass * maskSize * maskSize) return null
        val n = maskSize.toFloat()
        return floatArrayOf(left / n, top / n, (right + 1) / n, (bottom + 1) / n)
    }

    /**
     * 脖子禁区罚(1 = 不罚)。
     *
     * 观感常识:人物照的下边缘应该落在**胸口/腰/大腿中段**,而不是下巴下面
     * 一点点(看着像"没脖子"),也不是脖子正中间(像被掐住)。因此把"下边缘
     * 相对下巴的偏移"归一化成脸高的倍数 `below`,在 `(-0.25, +0.45)` 开一个
     * sine 窗,窗中心(约 +0.10 脸高,即脖子里)罚到 [NECK_CUT_PENALTY]。
     *
     * 窗两侧严格收敛到 1:下巴以上 25% 脸高之外属于"脸被切",交给
     * [faceTruncationPenalty];下巴以下 45% 脸高之外已经是胸口,允许。
     */
    fun neckCutPenalty(
        faceLeft: Float, faceTop: Float, faceRight: Float, faceBottom: Float,
        cropLeft: Float, cropTop: Float, cropRight: Float, cropBottom: Float,
    ): Float {
        val fh = faceBottom - faceTop
        if (fh <= 0f || faceRight <= faceLeft) return 1f
        if (fh < NECK_MIN_FACE_HEIGHT) return 1f          // 太小的人脸不判
        if (faceRight < cropLeft || faceLeft > cropRight) return 1f   // 人不在框内
        if (cropTop >= faceBottom) return 1f              // 头整个在框上方,框里没有脖子

        val below = (cropBottom - faceBottom) / fh
        if (below <= -NECK_BAND_ABOVE || below >= NECK_BAND_BELOW) return 1f
        val u = (below + NECK_BAND_ABOVE) / (NECK_BAND_ABOVE + NECK_BAND_BELOW)
        val hit = sin(PI * u).toFloat()
        return 1f - (1f - NECK_CUT_PENALTY) * hit
    }

    /**
     * 膝盖禁区罚(1 = 不罚)。
     *
     * 需要在"能看到膝盖"的照片里才成立:主体外接框高 ≥ 4.5 倍脸高(约等于
     * 七分身或全身)。膝盖在身高约 0.72 处,因此下边缘落在 0.66~0.82 之间时
     * 按 sine 窗罚到 [KNEE_CUT_PENALTY]。
     *
     * [bodyBounds] 来自 [subjectBounds];没有 mask 时传 null → 不罚(不给无证据
     * 的判断)。
     */
    fun kneeCutPenalty(
        faceHeight: Float,
        bodyBounds: FloatArray?,
        cropLeft: Float, cropRight: Float, cropBottom: Float,
    ): Float {
        if (bodyBounds == null || bodyBounds.size < 4 || faceHeight <= 0f) return 1f
        val bodyTop = bodyBounds[1]
        val bodyBottom = bodyBounds[3]
        val bodyH = bodyBottom - bodyTop
        if (bodyH <= 0f || bodyH < KNEE_MIN_BODY_FACE_RATIO * faceHeight) return 1f
        if (bodyBounds[2] < cropLeft || bodyBounds[0] > cropRight) return 1f

        val rel = (cropBottom - bodyTop) / bodyH
        if (rel <= KNEE_BAND_FROM || rel >= KNEE_BAND_TO) return 1f
        val u = (rel - KNEE_BAND_FROM) / (KNEE_BAND_TO - KNEE_BAND_FROM)
        val hit = sin(PI * u).toFloat()
        return 1f - (1f - KNEE_CUT_PENALTY) * hit
    }

    /**
     * 关节下刀总罚:取**最重的一处**(不做乘法叠加——同一个人的脖子罚和膝盖罚
     * 不可能同时成立,而叠乘会把 0.55×0.82 压到 0.45,过罚)。
     */
    fun jointCutPenalty(
        faceBoxes: List<FloatArray>,
        bodyBounds: FloatArray?,
        cropLeft: Float, cropTop: Float, cropRight: Float, cropBottom: Float,
    ): Float {
        var worst = 1f
        var maxFaceH = 0f
        for (f in faceBoxes) {
            if (f.size < 4) continue
            val p = neckCutPenalty(
                f[0], f[1], f[2], f[3], cropLeft, cropTop, cropRight, cropBottom,
            )
            if (p < worst) worst = p
            val fh = f[3] - f[1]
            if (fh > maxFaceH) maxFaceH = fh
        }
        val knee = kneeCutPenalty(maxFaceH, bodyBounds, cropLeft, cropRight, cropBottom)
        if (knee < worst) worst = knee
        return worst
    }

    /**
     * 主体保护总罚(乘在 `finalScore` 上,1 = 不罚)。
     *
     * 结构:**最重的一处硬伤** × 保留率罚。
     *
     * - 硬伤 = min(人脸截断, 关节下刀)。两者是同一类"执行失误",取最重的一处
     *   即可,乘法叠加会让"切到下颌"同时吃截断罚和脖子罚,一路压到 0.5 以下,
     *   和"切掉半张脸"失去区分度。
     * - 保留率罚是另一类(**丢了多少主体**),独立相乘。
     *
     * 三个候选来源(常规裁剪 / 旋转裁剪 / AI 建议)必须走同一入口,否则同一
     * 张脸上的同一处硬伤在不同来源里的罚法不一样,排序就没有可比性。
     *
     * **解剖学包络在这里统一施加**(见 [anatomicalEnvelope]):主体框与保留率都按
     * 净化后的 mask 算,而原始 mask 仍原封不动交给构图评分——净化只影响"减分",
     * 不影响"加分",所以原图全幅的构图指纹逐位不变。
     */
    fun subjectSafety(
        faceBoxes: List<FloatArray>,
        mask: FloatArray?, maskSize: Int,
        cropLeft: Float, cropTop: Float, cropRight: Float, cropBottom: Float,
    ): Float {
        val truncation = worstFaceTruncationPenalty(
            faceBoxes, cropLeft, cropTop, cropRight, cropBottom,
        )
        // 有主体级人脸时用净化后的 mask 判"主体在哪/丢了多少";否则原样使用。
        val analysis = anatomicalEnvelope(mask, maskSize, faceBoxes) ?: mask
        val bounds = subjectBounds(analysis, maskSize)
        val joint = jointCutPenalty(
            faceBoxes, bounds, cropLeft, cropTop, cropRight, cropBottom,
        )
        val hard = if (joint < truncation) joint else truncation
        // mask 不可信时**跳过**保留率罚(见 maskTrustworthy):与其拿一张把背景也算成
        // 主体的 mask 去评判裁剪(会把正确裁切压成"不裁"),不如不给判断。
        // 包络净化后多数"框入背景"的 mask 已经收敛回真人体,闸门只在净化也救不回来
        // (无脸、脸太小、被遮挡)时才真正拦一次。
        val retention = if (maskTrustworthy(analysis, maskSize, bounds)) {
            retentionPenalty(subjectRetention(analysis, maskSize, cropLeft, cropTop, cropRight, cropBottom))
        } else {
            1f
        }
        return hard * retention
    }
}
