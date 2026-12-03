package com.galleryai.composition.engine

import android.graphics.Bitmap
import com.galleryai.composition.engine.lut.ColorStatsCalculator
import com.galleryai.composition.engine.lut.ColorToneSample
import com.galleryai.composition.model.CompositionScore
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sqrt

@Singleton
class CompositionRules @Inject constructor() {

    /**
     * 诊断:debug 包首次评分时输出各轴耗时(每个进程一次)。
     * 规则评分是单候选最贵的一环,不测到轴级就只能猜哪个函数慢。
     */
    private val profileBudget = java.util.concurrent.atomic.AtomicInteger(1)

    fun scoreWithCrop(
        bitmap: Bitmap,
        cropRect: android.graphics.RectF,
        subjectCenterX: Float,
        subjectCenterY: Float,
        subjectBBox: android.graphics.RectF? = null,
        subjectMask: FloatArray? = null,
        subjectMaskSize: Int = 0,
        faceBox: android.graphics.RectF? = null,
        faceFacingDir: Int = 0,
    ): CompositionScore {
        val w = bitmap.width
        val h = bitmap.height
        val prof = EngineLog.enabled && profileBudget.getAndDecrement() > 0
        var tPrev = if (prof) System.nanoTime() else 0L
        val parts = if (prof) StringBuilder() else null
        fun mark(label: String) {
            if (!prof) return
            val now = System.nanoTime()
            if (parts!!.isNotEmpty()) parts.append(' ')
            parts.append(label).append('=').append((now - tPrev) / 1000).append("us")
            tPrev = now
        }

        // Map crop rect to pixels
        val cx = (cropRect.left * w).toInt().coerceIn(0, w - 1)
        val cy = (cropRect.top * h).toInt().coerceIn(0, h - 1)
        val cw = ((cropRect.right - cropRect.left) * w).toInt().coerceIn(1, w - cx)
        val ch = ((cropRect.bottom - cropRect.top) * h).toInt().coerceIn(1, h - cy)

        if (cw < 2 || ch < 2) return CompositionScore()

        val cropped = Bitmap.createBitmap(bitmap, cx, cy, cw, ch)

        // Cap resolution for scoring speed; normalized ratios are unaffected
        val work = if (minOf(cw, ch) > 384) {
            val f = 384f / minOf(cw, ch)
            Bitmap.createScaledBitmap(
                cropped,
                (cw * f).toInt().coerceAtLeast(2),
                (ch * f).toInt().coerceAtLeast(2),
                true,
            )
        } else cropped
        mark("crop+scale")

        // Subject position relative to crop
        val relX = ((subjectCenterX * w - cx) / cw).coerceIn(0f, 1f)
        val relY = ((subjectCenterY * h - cy) / ch).coerceIn(0f, 1f)

        // 主体框映射进裁剪区(P1):裁剪截断主体 → 框不完整 → 落位/隔离分自动降低
        val subjectBoxInCrop = subjectBBox?.let { b ->
            android.graphics.RectF(
                ((b.left * w - cx) / cw).coerceIn(0f, 1f),
                ((b.top * h - cy) / ch).coerceIn(0f, 1f),
                ((b.right * w - cx) / cw).coerceIn(0f, 1f),
                ((b.bottom * h - cy) / ch).coerceIn(0f, 1f),
            )
        }

        // 缓冲区复用(见 Scratch):数组部分零分配,契约是"长度可能大于 w×h"
        val s = scratch.get()
        fillGrayscale(work, s)
        mark("gray")
        val gray = s.gray
        val edges = s.edges
        fillSobel(gray, work.width, work.height, edges)
        mark("sobel")
        val weights = s.weights
        // §2.4:主脸框映射进裁剪坐标系(不夹到 [0,1] —— 越界的脸本来就该由
        // 像素边界裁掉;夹紧反而会把"脸在框外"的候选错算成"脸贴边")
        val faceBoxInCrop = faceBox?.let { b ->
            floatArrayOf(
                (b.left * w - cx) / cw,
                (b.top * h - cy) / ch,
                (b.right * w - cx) / cw,
                (b.bottom * h - cy) / ch,
            )
        }
        fillVisualWeights(
            gray, edges, work.width, work.height, weights,
            px = s.pixels,
            faceBoxes = if (faceBoxInCrop != null) listOf(faceBoxInCrop) else emptyList(),
        )
        mark("weights")
        // M3 新轴:技术质量(锐度/噪点/曝光)与水平线/对称性
        val quality = evaluateQualityAxes(gray, edges, work.width, work.height)
        mark("qualityAxes")
        // M7(rc-02):边界带亮斑罚项——平坦突兀亮块占比
        val brightPenalty = (brightSpotFraction(gray, work.width, work.height) * 2f).coerceIn(0f, 0.5f)
        mark("brightSpot")
        // 边界简洁 = 原边缘密度分 × (1 - mask 截断罚) × (1 - 亮斑罚)
        val boundaryRaw = if (subjectMask != null && subjectMaskSize > 0) {
            val cut = maskCutFractionOnBorder(
                work.width, work.height,
                cropRect.left, cropRect.top, cropRect.width(), cropRect.height(),
                subjectMask, subjectMaskSize,
            )
            mark("maskCut")
            (scoreBoundarySimplicity(edges, work.width, work.height) * (1f - cut.coerceAtMost(1f)))
                .coerceIn(-1f, 1f)
        } else scoreBoundarySimplicity(edges, work.width, work.height)
        mark("boundary")
        // 软膝下限(见 softFloor):边界比内部还密时保留排序而不是一律夹成 0
        val boundaryFinal = softFloor(boundaryRaw * (1f - brightPenalty))
        // M7(ln-05):引导线——主导线族延伸指向主体的质量占比。
        // 直接复用上面已算好的 edges:旧路径经 leadingLinesFromGray 又跑了一遍
        // 全图 Sobel(实测单候选 ~114ms/221k 像素),纯重复计算。
        val leading = scoreLeadingLines(gray, edges, work.width, work.height, relX, relY)
        mark("leadingLines")
        val isolation = when {
            subjectMask != null && subjectMaskSize > 0 -> scoreIsolationByMask(
                edges, work.width, work.height,
                cropRect.left, cropRect.top, cropRect.width(), cropRect.height(),
                subjectMask, subjectMaskSize
            )
            subjectBoxInCrop != null && subjectBoxInCrop.width() > 0.01f ->
                scoreIsolationByBox(edges, work.width, work.height, subjectBoxInCrop.left, subjectBoxInCrop.top, subjectBoxInCrop.right, subjectBoxInCrop.bottom)
            else -> scoreSubjectIsolation(edges, work.width, work.height, relX, relY)
        }
        mark("isolation")
        val colorHarmony = scoreColorHarmony(work)
        mark("colorHarmony")

        val score = CompositionScore(
            ruleOfThirds = if (subjectBoxInCrop != null && subjectBoxInCrop.width() > 0.01f)
                scoreBoxToPoints(
                    subjectBoxInCrop.left, subjectBoxInCrop.top,
                    subjectBoxInCrop.right, subjectBoxInCrop.bottom,
                    THIRD_POINTS
                )
            else scoreRuleOfThirds(relX, relY),
            goldenRatio = if (subjectBoxInCrop != null && subjectBoxInCrop.width() > 0.01f)
                scoreBoxToPoints(
                    subjectBoxInCrop.left, subjectBoxInCrop.top,
                    subjectBoxInCrop.right, subjectBoxInCrop.bottom,
                    GOLDEN_POINTS
                )
            else scoreGoldenRatio(relX, relY),
            visualBalance = scoreVisualBalance(weights, work.width, work.height),
            subjectIsolation = isolation,
            colorHarmony = colorHarmony,
            // P1 + M7:mask 截断罚 × 亮斑罚
            boundarySimplicity = boundaryFinal,
            technicalQuality = 0.45f * quality[0] + 0.30f * quality[1] + 0.25f * quality[2],
            // M5:0.4·方向对齐度 + 0.3·水平线 + 0.3·对称——倾斜图在此轴被惩罚,
            // 拉直候选被奖励,旋转推荐因此能真正胜出
            horizonSymmetry = 0.4f * quality[5] + 0.3f * quality[3] + 0.3f * quality[4],
            // M6(gl-03):地平线位置——居中禁区罚分、上/下 1/3 加分
            horizonPosition = scoreHorizonPosition(quality[6]),
            // M6(ws-01):视线/运动方向前方留白 20%~40% 加分,撞边罚分
            negativeSpace = scoreGazeSpace(faceBox, faceFacingDir, cropRect),
            // M7(ln-05):引导线指向主体的质量占比
            leadingLines = leading,
            // M8:纵深分层(卡茨 空气透视)与影调层次(唐东平 影调语素)
            depthLayering = quality[7],
            tonalStructure = quality[8],
            // 非加权:给候选生成用的几何证据(地平线压三分线)
            horizonY = quality[6],
            sharpness = quality[0],
            noiseFree = quality[1],
            exposure = quality[2],
            horizon = quality[3],
            symmetry = quality[4],
        )
        mark("assemble")
        if (prof) EngineLog.i(
            "Rules",
            "axis profile [${work.width}x${work.height}] ${parts.toString()}"
        )
        // M8 诊断(debug 包每条候选一次):两个新轴只有分值、没有证据时无法区分
        // "算法错了"和"这张图确实平",所以把原始量一起打出来——
        // 三带对比度与峰值 bin 占比是排查误判的唯一线索(release 包被 EngineLog 关掉)。
        if (EngineLog.enabled) {
            fun f(v: Float, p: String) = String.format(java.util.Locale.US, p, v)
            EngineLog.i(
                "RulesAxes",
                "depth=${f(quality[7], "%.3f")} tonal=${f(quality[8], "%.3f")} " +
                    "nearC=${f(quality[9], "%.1f")} midC=${f(quality[10], "%.1f")} " +
                    "farC=${f(quality[11], "%.1f")} peak=${f(quality[12], "%.2f")} " +
                    "compose=${f(score.composite, "%.3f")}"
            )
        }

        if (work !== cropped) work.recycle()
        // full-frame crops alias the source bitmap — never recycle it
        if (cropped !== bitmap) cropped.recycle()
        return score
    }

    /**
     * **调色微评采样**(审美升维 §3.1):只算"套 LUT 会变"的三个轴 + 否决四指标。
     *
     * 与 [scoreWithCrop] 的区别不是"少算一点",而是**根本不算几何**:
     * 不建 Bitmap、不缩放、不跑 Sobel/引导线/对称性,直接在调用方已有的像素缓冲上
     * 单趟扫描(步长 2)。原实现每个候选要 createBitmap + createScaledBitmap
     * + setPixels 三次大分配,1024² 源下光拷贝就是数 MB,重评 8 个候选直接
     * 把 GC 打满——这是"delta 分辨率低"之外更值钱的收益。
     *
     * 口径说明:
     *  - 亮度/肤色阈值与 ColorStatsCalculator 同源(0.98 溢出、肤色 hue 10~50°);
     *  - 色彩和谐复用 [harmonyFromBins],与 [scoreColorHarmony] 同一套模板规则;
     *  - 影调层次复用 [scoreTonalStructure](同一 16 档直方图口径)。
     * 采样步长 2 只影响统计噪声(约 ±0.01),不影响"套之前 vs 套之后"的差值——
     * 两侧用同一个采样器,系统误差抵消。
     *
     * @param mask 主体 mask(覆盖整幅归一化区域),null = 不算主体分离(给 0.5)
     */
    internal fun sampleColorTone(
        px: IntArray,
        w: Int,
        h: Int,
        mask: FloatArray? = null,
        maskSize: Int = 0,
    ): ColorToneSample {
        if (w < 2 || h < 2 || px.size < w * h) {
            return ColorToneSample(0.5f, 0.5f, 0.5f, 0f, 0f, 0f, 0f)
        }
        val lumHist = IntArray(256)
        val hueHist = FloatArray(36)
        var samples = 0
        var clipHi = 0
        var skinCount = 0
        var skinHueSum = 0f
        var hueWeightSum = 0f
        var inSum = 0.0
        var inCnt = 0
        var outSum = 0.0
        var outCnt = 0
        val useMask = mask != null && maskSize > 0 && mask.size >= maskSize * maskSize
        val m = if (useMask) mask!! else FloatArray(0)

        for (y in 0 until h step 2) {
            val my = if (useMask) ((y + 0.5f) / h * maskSize).toInt().coerceIn(0, maskSize - 1) else 0
            val rowBase = my * maskSize
            val rowOff = y * w
            for (x in 0 until w step 2) {
                val p = px[rowOff + x]
                val r = (p shr 16 and 0xFF) / 255f
                val g = (p shr 8 and 0xFF) / 255f
                val b = (p and 0xFF) / 255f
                val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
                samples++
                lumHist[(lum * 255f).toInt().coerceIn(0, 255)]++
                if (lum > 0.98f) clipHi++

                val mx = maxOf(r, g, b)
                val mn = minOf(r, g, b)
                val chroma = mx - mn
                if (chroma > 0.02f) {
                    val hue = ColorStatsCalculator.hueOf(r, g, b, mx, chroma)
                    hueHist[(hue / 10f).toInt().coerceIn(0, 35)] += chroma
                    hueWeightSum += chroma
                    if (hue in 10f..50f && chroma in 0.10f..0.60f && lum in 0.20f..0.95f) {
                        skinCount++
                        skinHueSum += hue
                    }
                }
                if (useMask) {
                    val mxc = ((x + 0.5f) / w * maskSize).toInt().coerceIn(0, maskSize - 1)
                    if (m[rowBase + mxc] >= 0.5f) { inSum += lum; inCnt++ } else { outSum += lum; outCnt++ }
                }
            }
        }
        if (samples == 0) return ColorToneSample(0.5f, 0.5f, 0.5f, 0f, 0f, 0f, 0f)

        // 16 档影调直方图由 256 档合并,避免第二趟扫描
        val hist16 = IntArray(16)
        for (i in 0 until 256) hist16[i * 16 / 256] += lumHist[i]
        val tonal = scoreTonalStructure(hist16, samples)

        val harmony = if (hueWeightSum <= 0f) 0.6f else harmonyFromBins(hueHist)

        val isolation = if (!useMask || inCnt == 0 || outCnt == 0) 0.5f else {
            val iMean = (inSum / inCnt).toFloat()
            val oMean = (outSum / outCnt).toFloat()
            if (iMean <= 1e-4f) 0.5f else ((iMean - oMean) / iMean).coerceIn(0f, 1f)
        }

        return ColorToneSample(
            colorHarmony = harmony,
            tonalStructure = tonal,
            subjectIsolation = isolation,
            clipHighlight = clipHi.toFloat() / samples,
            p05Lum = percentileOf(lumHist, samples, 5.0),
            skinRatio = skinCount.toFloat() / samples,
            skinWarmth = if (skinCount > 0) ((skinHueSum / skinCount) - 30f) / 30f else 0f,
        )
    }

    /**
     * 36 档色相直方图 → 和谐分(与 [scoreColorHarmony] 同一套规则)。
     *
     * 邻近色(<40°)0.85 / 互补(160~200°)0.90 / 三色(100~140°)0.80 /
     * 无法归类的双峰 0.50 / 单峰 0.60。阈值沿用 M8 按真机样本调过的值,
     * 这里只是把"算分"从"采样"里剥出来供两条路径复用。
     */
    internal fun harmonyFromBins(hist: FloatArray): Float {
        val maxBin = hist.maxOrNull() ?: 0f
        if (maxBin <= 0f) return 0.5f
        for (i in hist.indices) hist[i] /= maxBin
        val peaks = hist.mapIndexed { i, v -> i to v }
            .filter { it.second > 0.5f }
            .sortedByDescending { it.second }
        if (peaks.size < 2) return 0.6f
        val angleDiff = abs(peaks[0].first - peaks[1].first) * 10f
        val harmonyAngle = min(angleDiff, 360f - angleDiff)
        return when {
            harmonyAngle < 40f -> 0.85f
            harmonyAngle in 160f..200f -> 0.9f
            harmonyAngle in 100f..140f -> 0.8f
            else -> 0.5f
        }
    }

    /** 256 档直方图分位数(nearest-rank,与 ColorStatsCalculator 同口径)。 */
    private fun percentileOf(hist: IntArray, total: Int, p: Double): Float {
        if (total <= 0) return 0f
        val rank = kotlin.math.ceil(p / 100.0 * total).toInt().coerceIn(1, total)
        var acc = 0
        for (i in hist.indices) {
            acc += hist[i]
            if (acc >= rank) return ((i + 0.5f) / 255f).coerceAtMost(1f)
        }
        return 1f
    }

    // 热点点位集中定义(三分/黄金),供点距与框交叠两种口径共用
    private val THIRD_POINTS = listOf(1f / 3f, 2f / 3f)
    private val GOLDEN_POINTS = listOf(0.382f, 0.618f)

    /**
     * P1/Q5:主体**框中心**到构图热点的距离,按主体尺寸归一——
     * 大主体允许更大的绝对偏差(Q5:不再误罚),小主体要求更严。
     * 分数 = 4 个热点中最大的 (1 - 距离/宽容度)。纯数学,可单测。
     */
    internal fun scoreBoxToPoints(
        left: Float, top: Float, right: Float, bottom: Float,
        points: List<Float>,
    ): Float {
        val bcx = (left + right) / 2f
        val bcy = (top + bottom) / 2f
        val bw = (right - left).coerceAtLeast(1e-4f)
        val bh = (bottom - top).coerceAtLeast(1e-4f)
        val subjectSize = maxOf(bw, bh)
        val tolerance = 0.35f + subjectSize * 0.9f
        var best = 0f
        for (px in points) {
            for (py in points) {
                val d = sqrt((bcx - px) * (bcx - px) + (bcy - py) * (bcy - py))
                val s = (1f - d / tolerance).coerceIn(0f, 1f)
                if (s > best) best = s
            }
        }
        return best
    }

    /**
     * P1/Q5:主体框内 vs 框外的边缘密度比——框内越聚焦、框外越有信息量,
     * 分离度越高。纯统计,可单测。
     */
    internal fun scoreIsolationByBox(
        edges: FloatArray, w: Int, h: Int,
        left: Float, top: Float, right: Float, bottom: Float,
    ): Float {
        val x0 = (left * w).toInt().coerceIn(0, w - 1)
        val x1 = (right * w).toInt().coerceIn(1, w)
        val y0 = (top * h).toInt().coerceIn(0, h - 1)
        val y1 = (bottom * h).toInt().coerceIn(1, h)
        var inSum = 0f; var inCnt = 0
        var outSum = 0f; var outCnt = 0
        for (y in 0 until h) {
            val inY = y in y0 until y1
            for (x in 0 until w) {
                val e = edges[y * w + x]
                if (inY && x in x0 until x1) { inSum += e; inCnt++ }
                else { outSum += e; outCnt++ }
            }
        }
        val inMean = if (inCnt > 0) inSum / inCnt else 0f
        val outMean = if (outCnt > 0) outSum / outCnt else 0f
        if (inMean <= 0f) return if (outMean > 0f) 0.15f else 0.5f
        if (outMean <= 0f) return 1f
        return ((inMean - outMean) / inMean).coerceIn(0f, 1f)
    }

    /**
     * P1 收尾:mask 口径的主体隔离度——主体(mask 置信区)边缘密度 vs 背景
     * (非 mask 区)边缘密度。mask 覆盖整幅原图,所以工作图坐标必须先乘
     * 裁剪框宽高再偏移(cropLeft + u * cropW),否则采样点会整体偏离真实位置。
     * 注意热路径:直接内联 mask 索引计算,不走 lambda 采样(每候选 ~15 万次调用)。
     */
    private fun scoreIsolationByMask(
        edges: FloatArray, w: Int, h: Int,
        cropLeft: Float, cropTop: Float, cropW: Float, cropH: Float,
        mask: FloatArray, maskSize: Int,
    ): Float {
        var inSum = 0f; var inCnt = 0
        var outSum = 0f; var outCnt = 0
        // 工作图坐标 → 原图归一化:必须乘裁剪框宽高(CropGeometry.cropLocalToSource
        // 的等价内联形式)。循环外预算比例,热路径上仍是乘加。
        val xScale = cropW / w
        val yScale = cropH / h
        for (y in 0 until h) {
            val fy = cropTop + (y + 0.5f) * yScale
            val my = (fy * maskSize).toInt().coerceIn(0, maskSize - 1)
            val rowBase = my * maskSize
            for (x in 0 until w) {
                val fx = cropLeft + (x + 0.5f) * xScale
                val mx = (fx * maskSize).toInt().coerceIn(0, maskSize - 1)
                val e = edges[y * w + x]
                if (mask[rowBase + mx] >= 0.5f) { inSum += e; inCnt++ }
                else { outSum += e; outCnt++ }
            }
        }
        val inMean = if (inCnt > 0) inSum / inCnt else 0f
        val outMean = if (outCnt > 0) outSum / outCnt else 0f
        if (inMean <= 0f) return if (outMean > 0f) 0.15f else 0.5f
        if (outMean <= 0f) return 1f
        return ((inMean - outMean) / inMean).coerceIn(0f, 1f)
    }

    /** P1 收尾:裁剪边界带(12%)上 mask 像素占比——占比高即"裁掉了主体"。 */
    private fun maskCutFractionOnBorder(
        w: Int, h: Int,
        cropLeft: Float, cropTop: Float, cropW: Float, cropH: Float,
        mask: FloatArray, maskSize: Int,
    ): Float {
        val bandX = (w * 0.12f).toInt().coerceAtLeast(1)
        val bandY = (h * 0.12f).toInt().coerceAtLeast(1)
        var onBorder = 0
        var borderCnt = 0
        val xScale = cropW / w
        val yScale = cropH / h
        for (y in 0 until h) {
            val inBandY = y < bandY || y >= h - bandY
            val fy = cropTop + (y + 0.5f) * yScale
            val my = (fy * maskSize).toInt().coerceIn(0, maskSize - 1)
            val rowBase = my * maskSize
            for (x in 0 until w) {
                if (!inBandY && x >= bandX && x < w - bandX) continue
                borderCnt++
                val fx = cropLeft + (x + 0.5f) * xScale
                val mx = (fx * maskSize).toInt().coerceIn(0, maskSize - 1)
                if (mask[rowBase + mx] >= 0.5f) onBorder++
            }
        }
        return if (borderCnt > 0) onBorder.toFloat() / borderCnt else 0f
    }

    // Rule of thirds: distance from subject to nearest 1/3 intersection

    /**
     * M3/Q6+Q7:技术质量与水平/对称轴。
     * 返回 [锐度, 干净度(噪点反向), 曝光, 水平线, 对称性],全部 0..1。
     * - 锐度:Laplacian 方差,log 标定(var 8→0, 800→1);
     * - 干净度:平坦区(低梯度)高频能量——噪点反向指标;
     * - 曝光:直方图两端(≤10 / ≥245)死黑/死白占比,越少越好;
     * - 水平线:行梯度能量剖面找主导水平边,梯度方向一致性=水平度;
     *   无主导水平边时中性 0.5(不奖不罚);
     * - 对称性:左右镜像差。
     */
    private fun evaluateQualityAxes(
        gray: IntArray, edges: FloatArray, w: Int, h: Int,
    ): FloatArray {
        val inner = (w - 2) * (h - 2).coerceAtLeast(1)
        var lapSum = 0.0
        var lapSqSum = 0.0
        var lapCnt = 0
        var flatLapSum = 0f
        var flatCnt = 0
        var low = 0
        var high = 0
        var symDiff = 0.0
        var symCnt = 0
        // M5:梯度方向对齐度——轴对齐(0°/90°)边缘的质量占比。
        // 倾斜的图整体边缘方向偏离坐标轴 → 低;拉直后 → 高,
        // 这让"旋转拉直"在推荐排序中真正可被奖励。
        var axisMass = 0f
        var totalMass = 0f
        // M8:影调层次(16 档直方图)与纵深分层(上/中/下三带的边缘能量与亮度)。
        // 都在同一趟循环里累积——两轴零额外遍历,慢路径(单候选 ~25ms)不受影响。
        val hist = IntArray(16)
        var farE = 0f; var midE = 0f; var nearE = 0f
        var farG = 0L; var midG = 0L; var nearG = 0L
        var farN = 0; var midN = 0; var nearN = 0
        // 画面下部 = 近景,上部 = 远景(空气透视的通行假定,见 scoreDepthLayering)
        val bandFar = h / 3
        val bandNear = (h * 2) / 3

        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                val g = gray[i]
                val lap = (4f * g - gray[i - 1] - gray[i + 1] - gray[i - w] - gray[i + w])
                lapSum += lap
                lapSqSum += lap.toDouble() * lap
                lapCnt++
                val edge = edges[i]
                if (edge < 20f) {
                    flatLapSum += abs(lap)
                    flatCnt++
                }
                if (g <= 10) low++
                if (g >= 245) high++
                hist[(g * 16 / 256).coerceIn(0, 15)]++
                if (y < bandFar) { farE += edge; farG += g; farN++ }
                else if (y < bandNear) { midE += edge; midG += g; midN++ }
                else { nearE += edge; nearG += g; nearN++ }
                val mirror = gray[y * w + (w - 1 - x)]
                symDiff += abs(g - mirror)
                symCnt++
                if (edge > 40f) {
                    val dxv = (gray[i + 1] - gray[i - 1]).toFloat()
                    val dyv = (gray[i + w] - gray[i - w]).toFloat()
                    val mag = sqrt(dxv * dxv + dyv * dyv)
                    if (mag > 1e-3f) {
                        // a∈[0,1]:1=纯水平边缘,0=纯垂直,0.5=45° 对角
                        val a = abs(dxv) / (abs(dxv) + abs(dyv) + 1e-3f)
                        axisMass += abs(a - 0.5f) * 2f * mag
                        totalMass += mag
                    }
                }
            }
        }
        val lapMean = lapSum / lapCnt.coerceAtLeast(1)
        val lapVar = (lapSqSum / lapCnt - lapMean * lapMean).coerceAtLeast(0.0)
        val sharpness = ((log10(lapVar + 1.0) - log10(8.0)) / (log10(800.0) - log10(8.0)))
            .toFloat().coerceIn(0f, 1f)
        val flatNoise = if (flatCnt > 0) flatLapSum / flatCnt else 0f
        val noiseFree = (1f - (flatNoise - 1.5f) / 20f).coerceIn(0f, 1f)
        val exposure = (1f - (low.toFloat() / inner * 3f + high.toFloat() / inner * 3f))
            .coerceIn(0f, 1f)
        val symmetry = (1f - ((symDiff / symCnt.coerceAtLeast(1)) / 96f).toFloat())
            .coerceIn(0f, 1f)

        // 水平线:行垂直梯度能量剖面,主能量行显著高于均值时才判定存在
        var bestRowE = 0f
        var rowESum = 0f
        var rowCount = 0
        var bestConsistency = 0.5f
        var bestRowY = -1
        for (y in 2 until h - 2) {
            var rowE = 0f
            var cons = 0f
            var cnt2 = 0
            for (x in 2 until w - 2 step 2) {
                val dyv = abs(gray[(y + 1) * w + x] - gray[(y - 1) * w + x]).toFloat()
                val dxv = abs(gray[y * w + x + 1] - gray[y * w + x - 1]).toFloat()
                rowE += dyv
                if (dyv > 40f || dxv > 40f) {
                    cons += dyv / (dyv + dxv + 1e-3f)
                    cnt2++
                }
            }
            rowESum += rowE / (w / 2)
            rowCount++
            if (rowE > bestRowE) {
                bestRowE = rowE
                bestRowY = y
                bestConsistency = if (cnt2 > 0) cons / cnt2 else 0.5f
            }
        }
        val meanRowE = if (rowCount > 0) rowESum / rowCount else 0f
        val horizonExists = bestRowE > meanRowE * 2.5f && bestRowE > 8f
        val horizon = if (horizonExists)
            bestConsistency.coerceIn(0f, 1f) else 0.5f

        // M5:方向对齐度归一——均匀方向分布期望 ≈0.44,强轴对齐 ≈0.7+;
        // 12° 倾斜会把 0° 边缘推到 12°(align≈0.63),水平/垂直混合内容
        // 实测落差 0.15~0.2,足够让拉直在 0.12 权重轴上拉开差距。
        val alignRaw = if (totalMass > 0f) axisMass / totalMass else 0.5f
        val alignment = ((alignRaw - 0.44f) / 0.30f).coerceIn(0f, 1f)

        // M6(gl-03):主导水平线的归一化 y 位置(-1 = 无主导水平线),
        // 供地平线位置轴使用—— rooftline/桥线等强水平结构同样适用
        val horizonY = if (horizonExists && bestRowY >= 0)
            (bestRowY + 0.5f) / h else -1f
        // M8:纵深分层——三带对比度(Sobel 均值)与亮度(/255)
        val nearCv = nearE / nearN.coerceAtLeast(1)
        val midCv = midE / midN.coerceAtLeast(1)
        val farCv = farE / farN.coerceAtLeast(1)
        val depth = scoreDepthLayering(
            nearContrast = nearCv,
            midContrast = midCv,
            farContrast = farCv,
            nearLuma = (nearG.toFloat() / nearN.coerceAtLeast(1)) / 255f,
            midLuma = (midG.toFloat() / midN.coerceAtLeast(1)) / 255f,
            farLuma = (farG.toFloat() / farN.coerceAtLeast(1)) / 255f,
        )
        // M8:影调层次——16 档直方图跨度与平坦度
        val tonal = scoreTonalStructure(hist, lapCnt)
        val peakBin = (hist.maxOrNull() ?: 0).toFloat() / lapCnt.coerceAtLeast(1)

        // 索引约定:0 锐度 1 干净度 2 曝光 3 水平线 4 对称 5 方向对齐 6 地平线 y
        //           7 纵深 8 影调层次 9~11 三带对比度(诊断用) 12 峰值 bin 占比(诊断用)
        return floatArrayOf(
            sharpness, noiseFree, exposure, horizon, symmetry, alignment, horizonY,
            depth, tonal, nearCv, midCv, farCv, peakBin,
        )
    }

    /**
     * 纵深分层分(卡茨《电影镜头设计》第 12–14 章:纵深调度三手段)。
     *
     * 判据:真实纵深会在画面上留下**空气透视**的痕迹——近景(下部)对比度高于
     * 远景(上部),而远景被大气散射抬亮。用三带的单调性 + 落差幅度度量。
     *
     * 四个刻意的设计约束(改这条轴前先读完):
     * 1. **无证据给中性 0.5,不是 0**:画面整体很平(三带对比度都低于 [minContrast])
     *    时不做判断。判"没有纵深"需要证据,而证据恰恰是"有梯度"。
     * 2. **分数只向上开口(0.5~1.0)**:纵深是手段不是义务。室内肖像、微距、
     *    平面构成本来就该是平的——按"缺纵深"扣分等于逼所有照片去拍风景。
     *    逆梯度(前景虚化、远景清晰)是极常见的好照片,同样落回 0.5,不罚。
     * 3. **对比度取 Sobel 均值而非方差**:均值对大面积天空的过曝更稳,
     *    方差会被一小块高反差纹理主导。
     * 4. 亮度项只奖励"远亮近暗"这一种方向——反向(近亮远暗)在日落、
     *    逆光剪影里完全合法,不罚。
     * 5. **证据强度按"离门槛多远"折算**:刚过门槛(对比度 12 左右)的画面本身
     *    就很软,梯度判断不可信,只能拿到一半权重;要拿到满分夸奖得三带里
     *    对比度足够高(≥24)。没有这条,一张近处 13、远处 9 的糊片会拿到
     *    0.81 的"纵深"——点评就开始撒谎了。
     */
    internal fun scoreDepthLayering(
        nearContrast: Float, midContrast: Float, farContrast: Float,
        nearLuma: Float, midLuma: Float, farLuma: Float,
        minContrast: Float = 12f,
    ): Float {
        val maxC = maxOf(nearContrast, midContrast, farContrast)
        if (!(maxC >= minContrast)) return 0.5f
        // 对比度递减:近>中、中>远、近>远
        val cPairs = (if (nearContrast > midContrast) 1 else 0) +
            (if (midContrast > farContrast) 1 else 0) +
            (if (nearContrast > farContrast) 1 else 0)
        // 亮度递增:远>中、中>近、远>近
        val lPairs = (if (farLuma > midLuma) 1 else 0) +
            (if (midLuma > nearLuma) 1 else 0) +
            (if (farLuma > nearLuma) 1 else 0)
        val mono = 0.5f * (cPairs / 3f) + 0.5f * (lPairs / 3f)
        // 落差:近处对比度相对远端的富余,0.5 = "近处是远端两倍"
        val gap = ((nearContrast - farContrast) /
            (nearContrast + farContrast + 1e-3f) / 0.5f).coerceIn(0f, 1f)
        // 证据强度:刚过门槛只有一半可信度,两倍门槛以上才全信
        val evidence = ((maxC - minContrast) / minContrast).coerceIn(0f, 1f)
        val quality = ((0.6f * mono + 0.4f * gap) * (0.5f + 0.5f * evidence))
            .coerceIn(0f, 1f)
        return (0.5f + 0.5f * quality).coerceIn(0f, 1f)
    }

    /**
     * 影调层次分(唐东平《摄影画面语言》:影调是画面的语素,层次是它的语法)。
     *
     * 专治一类现有轴集体看不见的废片:**灰蒙蒙**。它既没有死黑死白(曝光轴罚不到),
     * 也不缺锐度(技术质量罚不到),但从亮到暗被压缩在中间一小段——读者只觉得"闷"。
     *
     * - **跨度** = (p99 - p01) / 15,两端各丢 1% 尾巴,防止几十个像素的镜面反光
     *   把跨度撑满(这类亮点在手机上极其常见)。
     * - **平坦度** = 最大 bin 占比:≤15% 视为展开,≥55% 视为单峰堆叠。
     *   这两个数是按真机样本定的,不是想的——正常曝光的照片峰值 bin 常在 20%~35%,
     *   若按"≤12% 才满分"卡,合格照片会被压到 0.6 以下(实测过,已改)。
     *
     * 高调/低调片不会被误杀:白底人像即使 90% 像素落在亮部,只要还有 10% 暗部
     * 细节,跨度依然够(实测低至 0.5 附近,不是 0)。真·纯白背景才会判低,
     * 而那确实没有影调层次可言。
     */
    internal fun scoreTonalStructure(hist: IntArray, total: Int): Float {
        if (total <= 0 || hist.size != 16) return 0.5f
        val cut = (total * 0.01f).toInt().coerceAtLeast(1)
        var acc = 0
        var p01 = 0
        for (i in 0 until 16) {
            acc += hist[i]
            if (acc >= cut) { p01 = i; break }
        }
        acc = 0
        var p99 = 15
        for (i in 15 downTo 0) {
            acc += hist[i]
            if (acc >= cut) { p99 = i; break }
        }
        val span = ((p99 - p01).toFloat() / 15f).coerceIn(0f, 1f)
        val spanScore = ((span - 0.25f) / 0.55f).coerceIn(0f, 1f)
        val peak = (hist.maxOrNull() ?: 0).toFloat() / total
        val flat = ((0.55f - peak) / 0.40f).coerceIn(0f, 1f)
        return (0.6f * spanScore + 0.4f * flat).coerceIn(0f, 1f)
    }

    /**
     * M6(gl-03):地平线位置分。
     * - 无地平线(入参 < 0)→ 中性 0.5,不奖不罚;
     * - 居中禁区 0.42~0.58 → 0.10~0.45(居中平分画面最差);
     * - 禁区外:0.55 起步,越贴近上/下 1/3 线分越高,贴线 = 1.0。
     * 纯函数,可单测。
     */
    internal fun scoreHorizonPosition(horizonY: Float): Float {
        if (horizonY < 0f) return 0.5f
        val dCenter = abs(horizonY - 0.5f)
        return if (dCenter <= 0.08f) {
            0.10f + (dCenter / 0.08f) * 0.35f
        } else {
            val dThird = min(abs(horizonY - 1f / 3f), abs(horizonY - 2f / 3f))
            0.55f + 0.45f * (1f - dThird / 0.17f).coerceIn(0f, 1f)
        }
    }

    /**
     * M6(ws-01):视线/运动方向前方留白分。
     * - 无脸或朝向未知(0)→ 中性 0.5;
     * - 前方留白(占裁剪宽比例)< 5% 视为撞边,重罚 0.1;
     * - 20%~40% 为黄金区间 = 1.0;过宽(>70%)略降但优于撞边。
     */
    internal fun scoreGazeSpace(
        faceBox: android.graphics.RectF?,
        facingDir: Int,
        cropRect: android.graphics.RectF,
    ): Float {
        if (faceBox == null || facingDir == 0 || faceBox.width() <= 0f) return 0.5f
        return gazeSpaceScore(
            faceLeft = faceBox.left, faceRight = faceBox.right,
            facingDir = facingDir,
            cropLeft = cropRect.left, cropRight = cropRect.right,
        )
    }

    /**
     * gazeSpaceScore 的基本类型口径(纯 JVM 可测,RectF 在单测未 mock 会抛异常):
     * 前方空间 = 朝左时(脸左缘-裁剪左边)/裁剪宽,朝右时(裁剪右边-脸右缘)/裁剪宽。
     */
    internal fun gazeSpaceScore(
        faceLeft: Float,
        faceRight: Float,
        facingDir: Int,
        cropLeft: Float,
        cropRight: Float,
    ): Float {
        val faceW = faceRight - faceLeft
        if (faceW <= 0f || facingDir == 0) return 0.5f
        val cropW = cropRight - cropLeft
        val frontMargin = (if (facingDir < 0) faceLeft - cropLeft else cropRight - faceRight) / cropW
        return when {
            frontMargin < 0.05f -> 0.10f
            frontMargin < 0.20f -> 0.10f + (frontMargin - 0.05f) / 0.15f * 0.90f
            frontMargin <= 0.40f -> 1.0f
            frontMargin < 0.70f -> 1.0f - (frontMargin - 0.40f) / 0.30f * 0.45f
            else -> 0.55f
        }
    }

    /**
     * M7(rc-02):边界带亮斑占比——带内"平坦且显著亮于全图中位数"的像素比例。
     * 亮斑 = 突兀亮块(角落的灯、抢眼反光),是二次构图最常清掉的东西之一。
     * 返回 0..1(带内像素占比),供 boundarySimplicity 乘罚。
     */
    internal fun brightSpotFraction(gray: IntArray, w: Int, h: Int): Float {
        val n = w * h
        // 全图中位数(256 桶直方图)——按 w×h 遍历:gray 可能来自复用缓冲区,
        // 长度大于有效区间,尾段残留会污染中位数与后续占比
        val hist = IntArray(256)
        for (i in 0 until n) hist[gray[i].coerceIn(0, 255)]++
        val medianIdx = n / 2
        var cum = 0
        var median = 128
        for (v in 0..255) {
            cum += hist[v]
            if (cum >= medianIdx) { median = v; break }
        }
        val thresh = maxOf(median + 50, 190)

        val bandX = (w * 0.12f).toInt().coerceAtLeast(1)
        val bandY = (h * 0.12f).toInt().coerceAtLeast(1)
        var spots = 0
        var cnt = 0
        for (y in 0 until h) {
            val inBandY = y < bandY || y >= h - bandY
            for (x in 0 until w) {
                if (!inBandY && x >= bandX && x < w - bandX) continue
                cnt++
                val g = gray[y * w + x]
                if (g < thresh) continue
                // 平坦性:4 邻域 Laplacian 小 → 是块面不是纹理/线条
                if (x in 1 until w - 1 && y in 1 until h - 1) {
                    val i = y * w + x
                    val lap = abs(4 * g - gray[i - 1] - gray[i + 1] - gray[i - w] - gray[i + w])
                    if (lap < 12) spots++
                } else if (g >= thresh) spots++
            }
        }
        return if (cnt > 0) spots.toFloat() / cnt else 0f
    }

    /**
     * M7(ln-05):引导线轴(灰度口径,内部自算 Sobel,JVM 单测友好)。
     * 生产路径请用 [scoreLeadingLines] 并复用已有 edges——本函数会多跑一遍
     * 全图 Sobel(实测单候选 ~114ms/221k 像素)。
     */
    internal fun leadingLinesFromGray(
        gray: IntArray, w: Int, h: Int, sx: Float, sy: Float,
    ): Float {
        val edges = FloatArray(w * h)
        fillSobel(gray, w, h, edges)
        return scoreLeadingLines(gray, edges, w, h, sx, sy)
    }

    /**
     * M7(ln-05/pp-01):引导线分——主导线族(线方向直方图峰值 ±1 bin,
     * 占比 <10% 视为无主导线 → 中性 0.5)中,线条无限延伸线经过主体附近
     * (距对角线 <15%)的幅度占比。
     * "路/河/栏杆把视线引向主体"在此轴得高分;线条引向别处被轻罚。
     */
    internal fun scoreLeadingLines(
        gray: IntArray,
        edges: FloatArray,
        w: Int, h: Int,
        sx: Float, sy: Float,
    ): Float {
        val nb = 18   // 10°/bin,线方向(梯度方向 + 90°),圆周 180°
        val hist = FloatArray(nb)
        var total = 0f
        for (y in 1 until h - 1 step 2) {
            for (x in 1 until w - 1 step 2) {
                val e = edges[y * w + x]
                if (e < 120f) continue
                val dxv = (gray[y * w + x + 1] - gray[y * w + x - 1]).toFloat()
                val dyv = (gray[(y + 1) * w + x] - gray[(y - 1) * w + x]).toFloat()
                var deg = Math.toDegrees(kotlin.math.atan2(dyv.toDouble(), dxv.toDouble())).toFloat() + 90f
                deg = ((deg % 180f) + 180f) % 180f
                hist[(deg / 10f).toInt().coerceIn(0, nb - 1)] += e
                total += e
            }
        }
        if (total <= 0f) return 0.5f
        var best = 0
        for (k in 1 until nb) if (hist[k] > hist[best]) best = k
        val peakMass = hist[(best + nb - 1) % nb] + hist[best] + hist[(best + 1) % nb]
        if (peakMass < total * 0.10f) return 0.5f   // 无主导线族,中性

        // 主线族像素:其所在直线的无限延伸与主体的距离
        val subjX = sx * w
        val subjY = sy * h
        val diag = sqrt((w * w + h * h).toFloat())
        var pointed = 0f
        var cnt = 0f
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val e = edges[y * w + x]
                if (e < 120f) continue
                val dxv = (gray[y * w + x + 1] - gray[y * w + x - 1]).toFloat()
                val dyv = (gray[(y + 1) * w + x] - gray[(y - 1) * w + x]).toFloat()
                var deg = Math.toDegrees(kotlin.math.atan2(dyv.toDouble(), dxv.toDouble())).toFloat() + 90f
                deg = ((deg % 180f) + 180f) % 180f
                val bin = (deg / 10f).toInt().coerceIn(0, nb - 1)
                val d = (bin - best + nb) % nb
                if (d > 1 && d < nb - 1) continue   // 只统计峰 ±1 bin
                val len = sqrt(dxv * dxv + dyv * dyv) + 1e-3f
                // 线方向 = 梯度方向旋转 90°
                val ux = -dyv / len
                val uy = dxv / len
                val rx = subjX - x
                val ry = subjY - y
                val dist = abs(rx * uy - ry * ux) / diag
                cnt += e
                if (dist < 0.15f) pointed += e
            }
        }
        if (cnt <= 0f) return 0.5f
        return (pointed / cnt).coerceIn(0f, 1f)
    }
    private fun scoreRuleOfThirds(sx: Float, sy: Float): Float {
        val points = listOf(1f / 3, 2f / 3)
        var minDist = Float.MAX_VALUE
        for (px in points) {
            for (py in points) {
                val d = sqrt((sx - px) * (sx - px) + (sy - py) * (sy - py))
                if (d < minDist) minDist = d
            }
        }
        val maxDist = sqrt(2f) / 3f // max possible distance from a thirds point
        return (1f - minDist / maxDist).coerceIn(0f, 1f)
    }

    // Golden ratio: distance from subject to nearest phi intersection
    private fun scoreGoldenRatio(sx: Float, sy: Float): Float {
        val points = listOf(0.382f, 0.618f)
        var minDist = Float.MAX_VALUE
        for (px in points) {
            for (py in points) {
                val d = sqrt((sx - px) * (sx - px) + (sy - py) * (sy - py))
                if (d < minDist) minDist = d
            }
        }
        val maxDist = sqrt(0.236f * 0.236f + 0.236f * 0.236f)
        return (1f - minDist / maxDist).coerceIn(0f, 1f)
    }

    // Visual balance: quadrant weight symmetry
    private fun scoreVisualBalance(weights: FloatArray, w: Int, h: Int): Float {
        val midX = w / 2
        val midY = h / 2
        var tl = 0f; var tr = 0f; var bl = 0f; var br = 0f
        for (y in 0 until h) {
            for (x in 0 until w) {
                val v = weights[y * w + x]
                if (x < midX && y < midY) tl += v
                else if (x >= midX && y < midY) tr += v
                else if (x < midX && y >= midY) bl += v
                else br += v
            }
        }
        val total = tl + tr + bl + br + 1e-6f
        val hBal = 1f - abs(tl + bl - tr - br) / total
        val vBal = 1f - abs(tl + tr - bl - br) / total
        return ((hBal + vBal) / 2f).coerceIn(0f, 1f)
    }

    // Subject isolation: edge density near subject vs. periphery
    private fun scoreSubjectIsolation(
        edges: FloatArray, w: Int, h: Int, sx: Float, sy: Float
    ): Float {
        val cx = (sx * w).toInt().coerceIn(0, w - 1)
        val cy = (sy * h).toInt().coerceIn(0, h - 1)
        val r = (min(w, h) * 0.2f).toInt().coerceAtLeast(1)

        var subjectEdge = 0f; var subjectCount = 0
        var bgEdge = 0f; var bgCount = 0

        for (y in 0 until h) {
            for (x in 0 until w) {
                val e = edges[y * w + x]
                val dx = x - cx; val dy = y - cy
                if (dx * dx + dy * dy <= r * r) {
                    subjectEdge += e; subjectCount++
                } else {
                    bgEdge += e; bgCount++
                }
            }
        }

        val sMean = if (subjectCount > 0) subjectEdge / subjectCount else 0f
        val bMean = if (bgCount > 0) bgEdge / bgCount else 0f
        return if (sMean > 0f) ((sMean - bMean) / sMean).coerceIn(0f, 1f) else 0.5f
    }

    // Boundary simplicity: low edge density at crop borders = good
    private fun scoreBoundarySimplicity(edges: FloatArray, w: Int, h: Int): Float {
        val band = maxOf(2, min(w, h) / 20)
        var boundaryEdge = 0f; var count = 0
        var interiorEdge = 0f; var iCount = 0

        for (y in 0 until h) {
            for (x in 0 until w) {
                val e = edges[y * w + x]
                val isBoundary = x < band || x >= w - band || y < band || y >= h - band
                if (isBoundary) { boundaryEdge += e; count++ }
                else { interiorEdge += e; iCount++ }
            }
        }

        val bMean = if (count > 0) boundaryEdge / count else 0f
        val iMean = if (iCount > 0) interiorEdge / iCount else 1f
        // **不在这里夹到 0**:r ≥ 1(边界比内部还密)时 1−r 为负,实测 7/24 张都
        // 落在负区,而它们的 r 从 1.013 一路到 1.904 —— 夹零会把这段差异整段丢掉。
        // 负区由调用方 [softFloor] 做软膝收敛。
        if (iMean <= 0f) return 0.5f
        return (1f - bMean / iMean).coerceIn(-1f, 1f)
    }

    /**
     * 软膝下限:把 `[−1, BOUNDARY_FLOOR)` 这一段压进 `(0, BOUNDARY_FLOOR]`,保留排序。
     *
     * 不用硬地板 `max(0.12, v)` 的原因:硬地板把 1.01 和 1.90 的边界比压成同一个数,
     * 等于用"信息丢失"换"不死区";软膝两者都要 —— 0.12 以上原样通过,以下按
     * `0.12 / (1 + 超出量)` 收敛,永远为正且严格单调。
     */
    internal fun softFloor(v: Float): Float {
        val x = v.coerceAtMost(1f)
        if (x >= BOUNDARY_FLOOR) return x
        return BOUNDARY_FLOOR / (1f + (BOUNDARY_FLOOR - x))
    }

    // Color harmony: dominant hue angle relationships
    private fun scoreColorHarmony(bitmap: Bitmap): Float {
        val sampleW = 64; val sampleH = 64
        val small = Bitmap.createScaledBitmap(bitmap, sampleW, sampleH, true)

        val hues = mutableListOf<Float>()
        val pixels = IntArray(sampleW * sampleH)
        small.getPixels(pixels, 0, sampleW, 0, 0, sampleW, sampleH)
        if (small !== bitmap) small.recycle()

        for (px in pixels) {
            val r = (px shr 16 and 0xFF) / 255f
            val g = (px shr 8 and 0xFF) / 255f
            val b = (px and 0xFF) / 255f
            val maxC = maxOf(r, g, b); val minC = minOf(r, g, b)
            val sat = maxC - minC
            if (sat > 0.1f) {
                val hue = when (maxC) {
                    r -> 60f * (((g - b) / sat) % 6f)
                    g -> 60f * ((b - r) / sat + 2f)
                    else -> 60f * ((r - g) / sat + 4f)
                }
                hues.add(if (hue < 0) hue + 360f else hue)
            }
        }

        if (hues.size < 10) return 0.5f

        // Simple histogram-based harmony: check if dominant hues form known patterns
        val hist = FloatArray(36) // 10-degree bins
        for (h in hues) hist[(h / 10f).toInt().coerceIn(0, 35)] += 1f
        val maxBin = hist.max()
        if (maxBin > 0) for (i in hist.indices) hist[i] /= maxBin

        // 规则集中在 harmonyFromBins,两条采样路径(整图 64×64 / 重评直读缓冲)共用,
        // 否则"原图和谐度"与"套用后和谐度"会各自漂移,delta 就不可比了。
        return harmonyFromBins(hist)
    }

    // --- Helper functions ---

    /**
     * 评分用临时缓冲区(按线程复用)。
     *
     * 每候选原本要分配 2 个 IntArray(pixels + gray)与 2 个 FloatArray(edges /
     * weights),再加两张位图,合计约 6.9MB——82 个候选一次分析就是 ~566MB 的
     * 分配churn,ART 的 GC 与 STW 会把"单趟遍历"都拖到上百毫秒(实测 assemble
     * 这种纯算术步骤也要 125ms)。缓冲区复用把数组部分降到 0 分配。
     *
     * 契约:[gray]/[edges]/[weights] 的长度可能**大于** w×h,只有 [0, w×h)
     * 是本次有效数据。所有读取方必须显式按 w/h 遍历,禁止用 `array.size`、
     * `array.indices`、`array.max()`、`for (x in array)` 这类依赖长度的写法。
     */
    private class Scratch {
        var pixels = IntArray(0)
        var gray = IntArray(0)
        var edges = FloatArray(0)
        var weights = FloatArray(0)

        fun ensure(n: Int) {
            if (gray.size < n) {
                pixels = IntArray(n)
                gray = IntArray(n)
            }
            if (edges.size < n) edges = FloatArray(n)
            if (weights.size < n) weights = FloatArray(n)
        }
    }

    private val scratch = ThreadLocal.withInitial { Scratch() }

    /** 位图 → 灰度:写入 [s].gray 的 [0, w×h)。 */
    private fun fillGrayscale(bitmap: Bitmap, s: Scratch) {
        val w = bitmap.width
        val h = bitmap.height
        val n = w * h
        s.ensure(n)
        bitmap.getPixels(s.pixels, 0, w, 0, 0, w, h)
        val px = s.pixels
        val out = s.gray
        for (i in 0 until n) {
            val p = px[i]
            val r = p shr 16 and 0xFF
            val g = p shr 8 and 0xFF
            val b = p and 0xFF
            out[i] = (0.299f * r + 0.587f * g + 0.114f * b).toInt()
        }
    }

    /**
     * Sobel 边缘强度 → [out] 的 [0, w×h)。
     * 必须先把该区间清零:新建数组的边界像素恒为 0,复用缓冲区时会残留上一次
     * 候选的数据(尺寸更大时更明显),不清零等于给边界喂假边缘。
     */
    internal fun fillSobel(gray: IntArray, w: Int, h: Int, out: FloatArray) {
        val n = w * h
        java.util.Arrays.fill(out, 0, n, 0f)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val gx = -gray[(y - 1) * w + (x - 1)] + gray[(y - 1) * w + (x + 1)] +
                        -2 * gray[y * w + (x - 1)] + 2 * gray[y * w + (x + 1)] +
                        -gray[(y + 1) * w + (x - 1)] + gray[(y + 1) * w + (x + 1)]
                val gy = -gray[(y - 1) * w + (x - 1)] - 2 * gray[(y - 1) * w + x] - gray[(y - 1) * w + (x + 1)] +
                        gray[(y + 1) * w + (x - 1)] + 2 * gray[(y + 1) * w + x] + gray[(y + 1) * w + (x + 1)]
                out[y * w + x] = sqrt((gx * gx + gy * gy).toFloat())
            }
        }
    }

    /**
     * 视觉权重 → [out] 的 [0, w×h)。
     * 峰值只在有效区间内取:复用缓冲区的尾段是上一次候选的残留值,用
     * `edges.max()` 会把残留当成峰值,导致全图权重被系统性压小。
     *
     * §2.4 感知心理学升级(阿恩海姆《艺术与视知觉》的视觉重力法则):
     * - **色度显著性**:高饱和暖色(色相靠近 30° 的橙/琥珀)视觉重量放大,上限
     *   `1 + CHROMA_WARM_GAIN`。识别"万绿丛中一点红"这类靠色彩而非明度立住的重心;
     * - **人脸引力核**:人脸框内叠加加性权重(抛物线核,中心满额、框边归零)。
     *   人对人脸有绝对注意力捕获,一张小脸的实际视觉分量远大于它的像素占比。
     *
     * 门控:[px] 为 null 时完全跳过色度项,[faceBoxes] 为空时完全跳过引力核——
     * 两者都退化成旧口径的逐位一致结果(单测钉死)。
     *
     * @param px 与 [gray] 同源的原始 ARGB(长度需 ≥ w×h);null = 不做色度加权
     * @param faceBoxes **裁剪坐标系**下的人脸框 `[l, t, r, b]`(归一化,允许越界)
     */
    internal fun fillVisualWeights(
        gray: IntArray, edges: FloatArray, w: Int, h: Int, out: FloatArray,
        px: IntArray? = null,
        faceBoxes: List<FloatArray> = emptyList(),
    ) {
        val n = w * h
        var maxEdge = 1f
        for (i in 0 until n) if (edges[i] > maxEdge) maxEdge = edges[i]

        if (px == null) {
            for (i in 0 until n) {
                val saliency = gray[i] / 255f
                val edgeWeight = edges[i] / maxEdge
                out[i] = 0.5f * saliency + 0.5f * edgeWeight
            }
        } else {
            for (i in 0 until n) {
                val saliency = gray[i] / 255f
                val edgeWeight = edges[i] / maxEdge
                var v = 0.5f * saliency + 0.5f * edgeWeight
                val p = px[i]
                val r = p shr 16 and 0xFF
                val g = p shr 8 and 0xFF
                val b = p and 0xFF
                val mx = if (r > g) (if (r > b) r else b) else (if (g > b) g else b)
                if (mx > 0) {
                    val mn = if (r < g) (if (r < b) r else b) else (if (g < b) g else b)
                    val d = (mx - mn).toFloat()
                    if (d > 0f) {
                        val sat = d / mx
                        // 色相扇区(0..6) → 度数查表:避开全图级 atan2
                        val hh = when (mx) {
                            r -> (g - b) / d % 6f
                            g -> (b - r) / d + 2f
                            else -> (r - g) / d + 4f
                        }
                        val idx = (((hh * 60f).toInt() % 360) + 360) % 360
                        val warm = WARM_HUE_COS[idx]
                        if (warm > 0f) v *= 1f + CHROMA_WARM_GAIN * sat * warm
                    }
                }
                out[i] = v
            }
        }

        // 人脸引力核:只遍历人脸框内的像素,代价与脸面积成正比而非画面面积
        for (f in faceBoxes) {
            if (f.size < 4) continue
            val cx = (f[0] + f[2]) * 0.5f * w
            val cy = (f[1] + f[3]) * 0.5f * h
            val halfW = (((f[2] - f[0]) * 0.5f * w)).coerceAtLeast(0.5f)
            val halfH = (((f[3] - f[1]) * 0.5f * h)).coerceAtLeast(0.5f)
            val x0 = (cx - halfW).toInt().coerceIn(0, w - 1)
            val x1 = (cx + halfW).toInt().coerceIn(0, w - 1)
            val y0 = (cy - halfH).toInt().coerceIn(0, h - 1)
            val y1 = (cy + halfH).toInt().coerceIn(0, h - 1)
            if (x1 < x0 || y1 < y0) continue
            for (y in y0..y1) {
                val ny = (y + 0.5f - cy) / halfH
                val ny2 = ny * ny
                if (ny2 >= 1f) continue
                val row = y * w
                for (x in x0..x1) {
                    val nx = (x + 0.5f - cx) / halfW
                    val d2 = nx * nx + ny2
                    if (d2 >= 1f) continue
                    out[row + x] += FACE_GRAVITY * (1f - d2)
                }
            }
        }
    }

    companion object {
        /**
         * 边界简洁轴的软膝拐点(0 ~ 1)。
         *
         * `1 − 边界带边缘均值 / 内部边缘均值` 在边界比内部还密时变负,旧口径直接
         * 夹到 0。24 张基准图实测 **7 张**落在 0.000,而它们的边界/内部边缘比
         * `r` 从 **1.013 到 1.904** —— 也就是说夹紧那一刻起,这 7 张之间的差异
         * 就全丢了。给这条轴加权重(0.10→0.14)会把这块死区一起放大,所以必须
         * 先把下限做软。
         *
         * 拐点取 0.12:实测 `r` 的 p50 = 0.803,`1−r` 在 r≈0.88 处正好是 0.12,
         * 即"边界密度已经接近内部"的那一档;再往下才是"边界比内部还密"的负区。
         */
        const val BOUNDARY_FLOOR = 0.12f

        /** §2.4 色度显著性增益:暖色高饱和区域的视觉重量最多放大到 1.45 倍。 */
        const val CHROMA_WARM_GAIN = 0.45f

        /** 暖色峰所在色相(度)。橙/琥珀最"重",两端按余弦衰减到 0。 */
        const val WARM_HUE_PEAK_DEG = 30f

        /** 人脸引力核峰值(加性权重;典型脸面积 5% 时约挪动视觉重心 3~4%)。 */
        const val FACE_GRAVITY = 0.45f

        /**
         * `max(0, cos(H − 30°))` 的 360 项查表。
         *
         * 逐像素算 cos 或 atan2 会把权重这一趟从"纯算术"变成"全图三角函数",
         * 单候选多出几十毫秒;查表只多一次整形取模和一次数组访问。
         */
        private val WARM_HUE_COS = FloatArray(360) { deg ->
            val rad = Math.toRadians((deg - WARM_HUE_PEAK_DEG).toDouble())
            maxOf(0.0, kotlin.math.cos(rad)).toFloat()
        }
    }
}
