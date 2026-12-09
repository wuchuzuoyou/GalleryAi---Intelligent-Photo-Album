package com.galleryai.composition.engine

import com.galleryai.composition.model.CompositionScore
import com.galleryai.composition.model.PhotoCritique
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.max

/**
 * Turns numeric composition metrics into short, human-readable advice lines (Chinese).
 */
@Singleton
class CompositionAdvisor @Inject constructor() {

    // ---------- 评分校准 ----------

    /**
     * NIMA(AVA 数据集)原始分对普通照片高度聚在 4.5~5.5,直接展示毫无区分度。
     * 锚定映射到 0-100:5 分→60(及格偏上)、6→72、7→82、4→45,
     * 让"顺眼的照片"落在 65~80,"随手拍"落在 45~60,符合直觉。
     */
    fun nimaTo100(nima: Float): Int = piecewise(
        nima,
        listOf(
            0f to 5f, 3f to 25f, 4f to 45f, 5f to 60f, 6f to 72f,
            7f to 82f, 8f to 92f, 9f to 98f, 10f to 100f,
        ),
    ).toInt().coerceIn(1, 100)

    private fun piecewise(x: Float, pts: List<Pair<Float, Float>>): Float {
        if (x <= pts.first().first) return pts.first().second
        for (i in 0 until pts.lastIndex) {
            val (x0, y0) = pts[i]
            val (x1, y1) = pts[i + 1]
            if (x <= x1) return y0 + (y1 - y0) * (x - x0) / (x1 - x0)
        }
        return pts.last().second
    }

    /** S 曲线:0.5 不变,向两端拉开区分度——平庸和优秀不再挤在一个窄区间。 */
    private fun sCurve(v: Float): Float {
        val t = v.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** 雷达图八轴校准值:第 1 轴取三分/黄金较大者(与总评口径一致)。 */
    fun calibratedAxes(score: CompositionScore): List<Float> = listOf(
        sCurve(max(score.ruleOfThirds, score.goldenRatio)),
        sCurve(score.goldenRatio),
        score.visualBalance.coerceIn(0f, 1f),
        sCurve(score.subjectIsolation),
        sCurve(score.colorHarmony),
        sCurve(score.boundarySimplicity),
        sCurve(score.technicalQuality),
        sCurve(score.horizonSymmetry),
    )

    /**
     * 综合 0-100 分:校准 NIMA(权重 55%)+ 校准构图六轴均值(45%)。
     *
     * [nimaAvailable] = false(模型未加载/推理失败)时**只输出构图规则分**,
     * 不用虚构的 NIMA 占位值凑权重——那样的分数看起来是"审美 5 分",
     * 实际是模型根本不在场。此时该分数与 NIMA 口径的分数不可直接比较,
     * 展示侧必须标注"仅构图规则"。
     */
    fun overallScore(nima: Float, composition: CompositionScore, nimaAvailable: Boolean = true): Int {
        val comp100 = calibratedAxes(composition).average().toFloat() * 100f
        if (!nimaAvailable) return comp100.toInt().coerceIn(1, 100)
        return (0.55f * nimaTo100(nima) + 0.45f * comp100).toInt().coerceIn(1, 100)
    }

    // ---------- 原图犀利点评 ----------

    /**
     * 原图点评:所有结论都从实测数值生成(位置百分比/各项得分/亮度/人脸数),
     * 保证"说到照片本身"而不是套话。
     */
    fun critiqueOriginal(
        subjectX: Float,
        subjectY: Float,
        composition: CompositionScore,
        nima: Float,
        aspectLabel: String,
        overall: Int,
        brightness: Float = 0.5f,
        faceCount: Int = 0,
        edgeFace: Boolean = false,
        sceneLabel: String? = null,
        gazeFrontMargin: Float? = null,
        /** 主体外接框面积占画面比例(0~1);null = 无主体框,不做景别判断 */
        subjectAreaFraction: Float? = null,
        /** 亮度低于 0.06 的像素占比(《摄影画面语言》暗部不失层次) */
        shadowClip: Float = 0f,
        /** 亮度高于 0.94 的像素占比(《摄影画面语言》亮部不失质感) */
        highlightClip: Float = 0f,
        /** 是否存在至少一个优于原图的推荐裁剪方案（用于抑制“建议重拍”与下方推荐方案打架） */
        hasViableCrop: Boolean = false,
    ): PhotoCritique {
        val placement = max(composition.ruleOfThirds, composition.goldenRatio)
        val sx = subjectX.coerceIn(0f, 1f)
        val sy = subjectY.coerceIn(0f, 1f)
        val centered = abs(sx - 0.5f) < 0.06f && abs(sy - 0.5f) < 0.06f
        val thirdsDist = minDistanceToGrid(sx, sy, listOf(1f / 3f, 2f / 3f))

        // 实测数字:主体现处于画面的哪个方位、离最近三分交点多远
        val hPos = when {
            sx < 0.33f -> "左"
            sx > 0.67f -> "右"
            else -> "中"
        }
        val vPos = when {
            sy < 0.33f -> "上"
            sy > 0.67f -> "下"
            else -> "中"
        }
        val posText = "主体落在画面${hPos}${vPos}部(${(sx * 100).toInt()}%, ${(sy * 100).toInt()}%)"
        val gapText = "距最近三分交点 ${(thirdsDist * 100).toInt()}%"

        val strengths = mutableListOf<String>()
        val weaknesses = mutableListOf<String>()
        val suggestions = mutableListOf<String>()

        // ---- 优点(带数据,夸得有凭据) ----
        if (placement >= 0.62f) strengths += "${posText},${gapText}——主体总算站在了该站的地方。"
        if (composition.subjectIsolation >= 0.5f) strengths += "主体隔离度 ${(composition.subjectIsolation * 100).toInt()}%，能从背景里蹦出来，层次立得住。"
        if (composition.colorHarmony >= 0.6f) strengths += "色彩和谐 ${(composition.colorHarmony * 100).toInt()}%，颜色之间是商量过的。"
        if (composition.boundarySimplicity >= 0.55f) strengths += "边缘简洁度 ${(composition.boundarySimplicity * 100).toInt()}%，没有东西被拦腰截断。"
        // 视觉平衡的阈值按**实测分布**定,不能拍脑袋(vc185 / 规划 §1.3-D13)。
        // 实测(24 张基准,全画幅,`tools/composition_fingerprint.py`):
        //   min 0.766 / p10 0.834 / p50 0.934 / p75 0.955 / p90 0.981
        // 也就是说旧阈值 0.62 意味着**每一张照片都拿到"重心是稳的"这句夸赞**——
        // 一条恒真的夸奖等于没有信息量,还会稀释真正的优点。
        if (composition.visualBalance >= 0.95f) strengths += "视觉平衡 ${(composition.visualBalance * 100).toInt()}%，重心是稳的。"
        if (brightness in 0.35f..0.68f) strengths += "平均亮度 ${(brightness * 100).toInt()}%，曝光扎实，不欠不过。"
        if (faceCount in 1..3) strengths += "检测到 $faceCount 张人脸，人物主体明确，读者知道该看谁。"
        if (nima >= 6.5f) strengths += "NIMA 给了 ${String.format("%.1f", nima)}/10——它阅图百万，这个分数算它点头了。"
        if (composition.sharpness >= 0.7f) strengths += "锐度 ${(composition.sharpness * 100).toInt()}%，焦点扎实，细节经得起放大。"
        if (composition.noiseFree >= 0.75f) strengths += "干净度 ${(composition.noiseFree * 100).toInt()}%，噪点控制得住。"
        if (composition.horizonSymmetry >= 0.8f) strengths += "水平与对称 ${(composition.horizonSymmetry * 100).toInt()}%，横平竖直的秩序感。"

        // ---- 缺点(带数据,说到具体照片;语料池随机措辞,重复分析不重样) ----
        val seed = (sx * 1000).toInt() + (sy * 733).toInt() + (composition.composite * 10000).toInt()
        if (edgeFace) weaknesses += CritiquePhrases.edgeFace()
        if (centered && placement < 0.55f) weaknesses += CritiquePhrases.centeredWeak(seed)
        if (!centered && placement < 0.45f) weaknesses += CritiquePhrases.placementWeak(seed)
        // 《电影镜头设计》第十五章:主体撑满画面时的切边可能是"开放式构图",
        // 是让观众入场的语法,不该和"没管住边缘"同罪(旧实现一律扣分)。
        val scale = CompositionLanguage.shotScale(subjectAreaFraction)
        val openFraming = scale?.size == CompositionLanguage.ShotSize.CLOSE_UP
        when {
            composition.boundarySimplicity < 0.45f && openFraming ->
                suggestions += "边缘切进了主体之外的东西;主体已占 ${scale.percent}%，" +
                    "这类切断若服务于写实可以保留，只把毫无信息的那半截收掉。"
            composition.boundarySimplicity < 0.3f -> weaknesses += "边界简洁度只有 ${(composition.boundarySimplicity * 100).toInt()}%," + CritiquePhrases.boundaryWeak(seed).first()
            composition.boundarySimplicity < 0.45f -> weaknesses += "边界简洁度 ${(composition.boundarySimplicity * 100).toInt()}%，边缘杂物开始抢戏了。"
        }
        // 旧阈值 0.45 在这条轴上**永不触发**(实测 p10 就有 0.834),是纯死代码;
        // 改绑实测 p10(0.834)略下取整到 0.80 —— 只提醒"真的偏了"的那一成。
        if (composition.visualBalance < 0.80f) weaknesses += "视觉平衡 ${(composition.visualBalance * 100).toInt()}%," + CritiquePhrases.balanceWeak(seed).first()
        // 隔离度低:文案池里有一条"纵深没有展开,画面是平的"。纵深轴(vc170)
        // 上线后这句话可能**自相矛盾**——实测纵深成立(≥0.72,近实远虚的梯度明确)
        // 却因为主体轮廓融进背景而判隔离低时,问题在明暗/边缘对比,不在层次。
        // 所以有纵深证据时换一句,别让点评同时说"有纵深"和"纵深没展开"。
        if (composition.subjectIsolation < 0.3f) {
            weaknesses += if (composition.depthLayering >= 0.72f)
                "主体与背景的分界只有 ${(composition.subjectIsolation * 100).toInt()}%，" +
                    "第一眼找不到主角在哪；但纵深是成立的(近实远虚)，问题在明暗对比而不在层次。"
            else CritiquePhrases.isolationWeak(seed).first()
        }

        when {
            brightness > 0.75f -> weaknesses += CritiquePhrases.overExposed((brightness * 100).toInt())
            brightness < 0.22f -> weaknesses += CritiquePhrases.underExposed((brightness * 100).toInt())
            brightness < 0.32f -> weaknesses += CritiquePhrases.darkish((brightness * 100).toInt())
        }
        if (composition.colorHarmony <= 0.5f) weaknesses += "色彩和谐仅 ${(composition.colorHarmony * 100).toInt()}%," + CritiquePhrases.colorWeak(seed).first()
        if (faceCount >= 5) weaknesses += CritiquePhrases.manyFaces(faceCount)
        if (nima < 4.5f) weaknesses += CritiquePhrases.nimaLow(nima, seed)
        if ((aspectLabel == "9:16" || aspectLabel == "2:3") && faceCount == 0)
            weaknesses += "竖幅 $aspectLabel 却没有纵向主体支撑，构图像张加长截图。"
        if (strengths.isEmpty()) weaknesses += CritiquePhrases.noStrength(seed)

        // ---- M3 新轴点评(技术质量/水平对称) ----
        if (composition.sharpness < 0.35f)
            weaknesses += "锐度只有 ${(composition.sharpness * 100).toInt()}%——手抖还是没对上焦?这张糊得没商量。"
        if (composition.noiseFree < 0.4f)
            weaknesses += "干净度 ${(composition.noiseFree * 100).toInt()}%，噪点明显，放大全是颗粒，别指望裁剪抢救。"
        if (composition.horizonSymmetry in 0.2f..0.38f)
            weaknesses += "水平线明显歪斜，地平线都站不住了——校正一下再发也不迟。"
        if (composition.sharpness in 0.35f..0.5f)
            weaknesses += "锐度 ${(composition.sharpness * 100).toInt()}% 只是勉强，放大看细节都在雾里。"

        // ---- M6 新轴点评(地平线位置/视线留白) ----
        if (composition.horizonPosition <= 0.25f)
            weaknesses += "地平线正好卡在画面正中间，上下一刀切两半，呆板是写好了的。"
        when {
            gazeFrontMargin != null && gazeFrontMargin < 0.08f ->
                weaknesses += "人物视线快贴到画框了(${(gazeFrontMargin * 100).toInt()}%)，前方憋得慌，留白去哪了?"
            gazeFrontMargin != null && gazeFrontMargin in 0.20f..0.45f ->
                strengths += "视线前方留白 ${(gazeFrontMargin * 100).toInt()}%，人物往哪儿看画面就往哪儿呼吸。"
        }

        // ---- M7 新轴点评(引导线/亮斑) ----
        if (composition.leadingLines < 0.25f)
            weaknesses += "画面里最强的线条没引向主体——路也好栏杆也好，全在把视线往外带。"
        else if (composition.leadingLines >= 0.6f)
            strengths += "引导线在线率 ${(composition.leadingLines * 100).toInt()}%，线条是替主体说话的。"

        // ---- 2026-11-07 构图语言:景别与影调两端 ----
        // 《电影镜头设计》sp-01:主体占比决定观众是介入还是旁观。
        // 《摄影画面语言》lm-01:亮部不失质感、暗部不失层次——用分布两端判定,
        // 与"平均亮度"是两回事(均值正常也可能两端同时塌)。
        if (scale != null) {
            when (scale.size) {
                CompositionLanguage.ShotSize.CLOSE_UP ->
                    strengths += "主体占画面 ${scale.percent}%，特写的亲密距离——观众被按在人物跟前，" +
                        "细节得经得起这个尺度。"
                CompositionLanguage.ShotSize.LONG ->
                    weaknesses += "主体只占 ${scale.percent}%，远景是旁观的叙述；" +
                        "若这张照片本意不是交代环境，这个距离就太客气了。"
                else -> Unit
            }
        }
        CompositionLanguage.toneVerdict(shadowClip, highlightClip)?.let { v ->
            when (v.problem) {
                CompositionLanguage.ToneProblem.HIGHLIGHT_LOST ->
                    if (brightness <= 0.75f)
                        weaknesses += "高光成片 ${v.percent}%，亮部已经不剩质感——" +
                            "亮部不失质感、暗部不失层次，这条先从亮部失守了。"
                CompositionLanguage.ToneProblem.SHADOW_LOST ->
                    if (brightness >= 0.22f)
                        weaknesses += "暗部 ${v.percent}% 压在纯黑里，层次交代不出来——黑不等于氛围。"
            }
        }

        // ---- M8 新轴点评(纵深分层 / 影调层次) ----
        // 纵深只在"有明确证据"时夸,不因缺纵深而骂:平光肖像、微距、平面构成
        // 本来就该是平的,拿纵深当及格线等于逼所有照片去拍风景。
        if (composition.depthLayering >= 0.72f)
            strengths += "纵深分层 ${(composition.depthLayering * 100).toInt()}%，近处实、远处退，" +
                "画面能往里走——这是空气透视替你做的工作。"
        // 影调层次低于 0.35 才是真低(高调/低调片实测仍在 0.5 以上,不会被误杀)
        //
        // 但"低"有两种来源,直方图分不开:灰蒙蒙(平光、没有黑白)与**极简**
        // (蓝天上的月亮、雾天留白——整幅只用得上一个色调是刻意的)。
        // 所以这里只报事实 + 两类解释,不给定罪结论;动作也必须是条件句。
        // 2026-11-07 离线复算踩出来的:img_12 就是蓝天上一轮月亮,旧措辞会
        // 判它"画面读起来是闷的",而它恰恰是极简构图的正面例子。
        if (composition.tonalStructure <= 0.35f) {
            weaknesses += "影调层次 ${(composition.tonalStructure * 100).toInt()}%——从亮到暗只用上了一小段。" +
                "若是雾天、留白或极简构图的刻意选择，这没问题；" +
                "若不是，画面会显得闷、没有重量。"
            suggestions += "若不是刻意极简:把黑场压到 5% 以下、白场抬到 95% 以上，" +
                "中间调才有地方展开;只加亮度不加对比救不了发灰。"
        }

        // ---- 建议(一条对应一条病灶) ----
        if (edgeFace || centered) suggestions += "构图时给主体留呼吸感：人脸别贴边，也别钉正中，挪到三分交点附近。"
        if (placement < 0.5f) suggestions += "重拍或裁剪时，把主体往三分线交点挪——第一课，现在补还来得及。"
        if (composition.boundarySimplicity < 0.45f && !openFraming) suggestions += "裁掉边缘半截的杂物，收紧画面，边界立刻干净。"
        // 旧 0.5 同样永不触发(vb 实测 p10=0.834)。建议取 p25(≈0.88)而不是 p10:
        // "建议"是可操作的温和提示,可以比"缺点"早一点出现,但也不能像旧值那样恒不出现。
        if (composition.visualBalance < 0.88f) suggestions += "裁剪框往轻的一侧挪，把歪掉的重心扶正。"
        if (composition.subjectIsolation < 0.35f) suggestions += "要么走近两步，要么上长焦/大光圈，把主体从背景里扒出来。"
        if (brightness > 0.75f) suggestions += "压一档曝光再拍，保住高光细节；后期把白色阶拉回来也行。"
        if (brightness < 0.32f) suggestions += "提亮 1~2 档，或者换个有光的位置——黑不等于氛围。"
        if (composition.colorHarmony <= 0.55f) suggestions += "统一色调，删掉互相打架的杂色再按快门。"
        if (faceCount >= 5) suggestions += "要么让人退后拍全景，要么靠近拍单人——别让画面当停车场。"
        if (composition.sharpness < 0.4f) suggestions += "拍稳一点：双手持机、快门连拍挑清晰的，糊片救不回来。"
        if (composition.noiseFree < 0.45f) suggestions += "暗光场景换夜景模式，别用普通快门硬熬噪点。"
        if (composition.horizonSymmetry in 0.2f..0.38f) suggestions += "开相册的水平校正，或以画面里的建筑/地平线为基准重新取景。"
        if (composition.horizonPosition <= 0.25f) suggestions += "地平线别放正中：天空好看往下压，地面好看往上抬，二选一。"
        if (gazeFrontMargin != null && gazeFrontMargin < 0.08f) suggestions += "裁剪时给视线前方留出 20%~40% 空间——人往哪看，空间就往哪留。"
        if (composition.leadingLines < 0.25f) suggestions += "让主导线条(路/河/栏杆)的末端指向主体，裁剪框沿着这个方向收。"
        if (scale?.size == CompositionLanguage.ShotSize.LONG)
            suggestions += "若想让观众介入，走近或换长焦，把主体撑到画面的四分之一以上。"
        if (suggestions.isEmpty()) suggestions += "底子不错(${overall} 分)。想再进一步，盯死边缘杂物和光线方向。"

        // 不及格轴计数,写进总评,让"分数"落到具体维度
        val axes = listOf(
            "主体落位" to placement,
            "视觉平衡" to composition.visualBalance,
            "主体隔离" to composition.subjectIsolation,
            "色彩和谐" to composition.colorHarmony,
            "边界简洁" to composition.boundarySimplicity,
            "技术质量" to composition.technicalQuality,
        )
        val failing = axes.filter { it.second < 0.45f }.joinToString("、") { it.first }
        val verdict = CritiquePhrases.verdict(overall, failing, hasViableCrop)

        return PhotoCritique(
            verdict = verdict,
            strengths = strengths.take(4),
            weaknesses = weaknesses.take(4),
            suggestions = suggestions.take(4),
        )
    }

    // ---------- 既有推荐语 ----------

    fun advise(
        subjectCenterX: Float,
        subjectCenterY: Float,
        composition: CompositionScore,
        nimaScore: Float?,
        aspectLabel: String,
        original: CompositionScore? = null,
        sceneLabel: String? = null,
        cropAreaFraction: Float? = null,
    ): List<String> {
        val lines = mutableListOf<String>()

        // 1) Overall verdict
        val composite = composition.composite
        lines += when {
            composite >= 0.72f -> "整体评价：构图优秀，主体突出、画面关系协调。"
            composite >= 0.58f -> "整体评价：构图良好，主体与画面的关系成立。"
            composite >= 0.45f -> "整体评价：构图尚可，还有微调空间。"
            else -> "整体评价：构图偏弱，建议调整主体位置或换一种裁剪。"
        }

        // 1.4) M7(fr-02):裁切幅度三档——保守/标准/大胆,按保留面积定档
        if (cropAreaFraction != null) {
            val (tier, note) = when {
                cropAreaFraction > 0.70f ->
                    "保守" to "画面元素基本保全，稳字当头"
                cropAreaFraction >= 0.40f ->
                    "标准" to "主体与环境兼顾"
                else ->
                    "大胆" to "主体放大突出，细节须经得起放大"
            }
            lines += "裁切幅度（$tier 档）：保留原图 ${(cropAreaFraction * 100).toInt()}%——$note。"
        }

        // 1.5) M6:题材判定说明(通用题材不占版面)
        if (sceneLabel != null && sceneLabel != "通用") {
            lines += "题材判定：$sceneLabel——已按题材优先对应画幅与评分权重。"
        }

        // 2) Overall delta vs the original photo
        if (original != null) {
            val dTotal = composite - original.composite
            if (dTotal >= 0.02f) {
                lines += "构图结构对比：规则维度提升 ${String.format("%.1f", dTotal * 10)} 分。"
            } else if (dTotal <= -0.02f) {
                lines += "构图结构对比：规则维度微降 ${String.format("%.1f", abs(dTotal) * 10)} 分（由审美张力补回）。"
            } else {
                lines += "构图结构对比：规则维度与原图持平。"
            }
        }

        // 3) Subject placement
        val sx = subjectCenterX.coerceIn(0f, 1f)
        val sy = subjectCenterY.coerceIn(0f, 1f)
        val thirdsDist = minDistanceToGrid(sx, sy, listOf(1f / 3f, 2f / 3f))
        val goldenDist = minDistanceToGrid(sx, sy, listOf(0.382f, 0.618f))
        val hPos = if (sx < 0.45f) "偏左" else if (sx > 0.55f) "偏右" else "居中"
        val placement = when {
            thirdsDist <= 0.09f -> "主体贴近三分线交点，符合三分法构图，视线引导自然"
            goldenDist <= 0.07f -> "主体接近黄金分割点，画面更有韵律感"
            abs(sx - 0.5f) < 0.08f && abs(sy - 0.5f) < 0.08f -> "主体居中，聚焦感强，适合特写表达"
            else -> "主体偏离构图热点，视线落点不够明确"
        }
        lines += "主体落位：$placement（水平$hPos）。"

        // 4) Aspect choice rationale
        val aspectText = when (aspectLabel) {
            "3:4", "2:3" -> "竖幅 $aspectLabel 突出主体的纵向形态，人像与特写的经典选择"
            "9:16" -> "竖幅 9:16 强化纵深感，适合全景人像或高耸主体"
            "4:3", "3:2" -> "横幅 $aspectLabel 是经典照片比例，主体与环境兼顾"
            "16:9" -> "宽幅 16:9 强调横向视野，适合风光与场景叙事"
            "1:1" -> "方形画幅聚焦中心，构图紧凑"
            else -> "当前画幅约 $aspectLabel"
        }
        lines += "画幅选择：$aspectText。"

        // 5) Strengths: top subscores
        val items = listOf(
            "主体落位" to maxOf(composition.ruleOfThirds, composition.goldenRatio),
            "视觉平衡" to composition.visualBalance,
            "主体与背景分离" to composition.subjectIsolation,
            "色彩和谐" to composition.colorHarmony,
            "边界简洁" to composition.boundarySimplicity,
            "引导线" to composition.leadingLines,
        )
        items.filter { it.second >= 0.62f }
            .sortedByDescending { it.second }
            .take(2)
            .forEach { (name, v) ->
                lines += "亮点：$name 得分 ${pct(v)}，${strengthNote(name)}。"
            }

        // 6) Biggest subscore improvements vs original
        if (original != null) {
            val deltas = listOf(
                "主体落位" to (maxOf(composition.ruleOfThirds, composition.goldenRatio) - maxOf(original.ruleOfThirds, original.goldenRatio)),
                "视觉平衡" to (composition.visualBalance - original.visualBalance),
                "主体与背景分离" to (composition.subjectIsolation - original.subjectIsolation),
                "色彩和谐" to (composition.colorHarmony - original.colorHarmony),
                "边界简洁" to (composition.boundarySimplicity - original.boundarySimplicity),
            ).sortedByDescending { it.second }
            deltas.filter { it.second >= 0.05f }
                .take(2)
                .forEach { (name, d) -> lines += "相比原图：$name 提升 ${pct(d)}。" }
        }

        // 7) Warnings
        if (composition.boundarySimplicity < 0.4f) {
            lines += "注意：画面边缘仍有较多杂乱细节，可尝试再收紧裁剪范围。"
        }
        if (composition.leadingLines < 0.25f) {
            lines += "注意：画面里的主导线条没有指向主体，微调裁剪让线条把视线带给主体。"
        }
        // 与上文 weaknesses 同一口径(vb 实测 p10=0.834 → 阈值 0.80):旧值 0.4 永不触发。
        if (composition.visualBalance < 0.80f) {
            lines += "注意：画面重心失衡，可将裁剪框向轻的一侧微调。"
        }
        if (maxOf(composition.ruleOfThirds, composition.goldenRatio) < 0.35f) {
            lines += "注意：主体未落在构图热点上，可开启参考线对齐三分线或黄金分割点。"
        }

        // 8) Aesthetics
        if (nimaScore != null) {
            lines += "美学评分（NIMA）：${String.format("%.1f", nimaScore)}/10。"
        }

        return lines
    }

    private fun strengthNote(name: String): String = when (name) {
        "视觉平衡" -> "画面重量分布均匀，不抢视线"
        "主体与背景分离" -> "主体从背景中清晰跳出"
        "色彩和谐" -> "色彩关系统一、耐看"
        "边界简洁" -> "裁切边缘干净，无杂乱元素切入"
        "引导线" -> "画面里的线条把视线送到了主体身上"
        else -> "主体位置落在构图热点上"
    }

    private fun minDistanceToGrid(sx: Float, sy: Float, grid: List<Float>): Float {
        var best = Float.MAX_VALUE
        for (x in grid) {
            for (y in grid) {
                val d = sqrt((sx - x) * (sx - x) + (sy - y) * (sy - y))
                if (d < best) best = d
            }
        }
        return best
    }

    private fun pct(v: Float): String = String.format("%.0f%%", v * 100)
}
