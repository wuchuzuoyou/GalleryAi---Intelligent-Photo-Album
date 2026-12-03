package com.galleryai.hncs

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfInt
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * HNCS 品牌色彩管线（Lab L 通道高保真路径）。
 *
 * 契约（已真机对拍验证，见 F:/HNCS/推进报告-20260928.md）：
 *   输入/输出均为 BGR 8bit Mat。
 *   内部：BGR→Lab(8bit, OpenCV 编码) → 依次重放 stages[] → Lab→BGR。
 *   stages 算子：
 *     lut      —— 256 项 uint8 表，直接索引 L 通道
 *     clahe    —— cv2.createCLAHE(clip, tile) 等价实现，作用于 L
 *     sat_mult —— Lab→BGR→HSV，S×value（numpy 语义：clip 后向零截断）→BGR
 *
 * 铁律：
 *   1. stages 顺序来自 JSON，不可调换（哈苏系 CLAHE→曲线；pro_neg_hi 曲线→CLAHE→饱和度）。
 *   2. CLAHE 结果与图像分辨率相关：预览与导出分辨率不同时各自计算（视觉一致）。
 *   3. 解码基线必须与 PC 对齐（libraw use_camera_wb=1，8bit sRGB 输出，[HncsRaw] 已保证）。
 */
object HncsPipeline {

    sealed class Stage {
        class Lut(val data: ByteArray) : Stage()
        class Clahe(val clip: Double, val tile: Size) : Stage()
        class SatMult(val value: Double) : Stage()

        /**
         * 输入域饱和度（2026-09-28 多品牌扩容）：HSV S×value 作用在**管线输入 BGR**
         * 上（Lab 转换之前），对应上游 fuji.apply_pro_neg_std 的头部 desaturation
         * （S×0.85）。与 [SatMult] 的区别：SatMult 作用于 L 管线**之后**的 BGR。
         * numpy 语义：S = clip(S×v, 0, 255) 向零截断。
         */
        class SatPre(val value: Double) : Stage()

        /** 彩度补偿:按「最终 L / 原始 L」提亮比的 κ 次幂放大 a/b(围绕 128 中性点),
         *  抵消 Lab 提亮对彩度的被动稀释(发灰根因)。必须作为收尾段。 */
        class ChromaComp(val kappa: Double) : Stage()

        /**
         * 浮点 L 链(单段,2026-09-28 色带环修复,语义母本 scripts/hncs_hifi.py):
         * gamma(float) → 浮点 CLAHE(bins 细直方图) → curve(float) → 末级 ±0.5/255
         * 抖动量化。全程只有末级一次量化,消除 8-bit LUT 链在平滑渐变(天空/暗场)
         * 上的等亮度轮廓环。ChromaComp/sat_mult 照旧收尾。
         *
         * 两种构造模式(执行器统一):
         * - 幂函数模式(adaptive):[liftLut?, gammaLut, clahe?, curveLut] 折叠为
         *   FloatTone(liftGamma=lift×gamma 合并指数),curve 用内置 filmCurve;
         * - 表模式(faithful 静态 JSON):[Lut, Clahe, Lut] 三段折叠(见
         *   [buildFaithfulHifiStages]),gammaTable/curveTable 取自 JSON byte 表
         *   float 化执行(消除中间量化;curve 上采样 16bit,残余台阶 ≤1 级被 dither 覆盖)。
         *
         * @param claheClip CLAHE clipLimit,≤0 = 跳过 CLAHE
         */
        class FloatTone(
            /** 幂函数模式 gamma 指数(lift×gamma 合并);表模式时忽略。 */
            val liftGamma: Double = 1.0,
            val claheClip: Double,
            /** 表模式 gamma:JSON LUT 256 项(byte),float 化执行。 */
            val gammaTable: ByteArray? = null,
            /** 表模式 curve:JSON LUT 256 项(byte),线性插值上采样 16bit 执行。 */
            val curveTable: ByteArray? = null,
            /** CLAHE 网格(gy=gx),JSON tile 与 adaptive 均为 8。 */
            val tile: Int = 8,
            val bins: Int = 1024,
            val dither: Boolean = true,
            /**
             * 8-bit 输入专用的梯度门控微平滑(2026-11-07 vc174,仅 RASTER)。
             *
             * 手机 JPG 的 L 通道只有 256 级且已被 ISP 拉过曲线,天空/背景墙这类
             * 缓变区域会留下等亮度台阶;大斜率 tone 曲线把它放大成可见色带环。
             * 开启后:邻域(|ΔL|≤2)平坦处用 3×3 高斯加权均值,并以**小数**下标在
             * gamma 表上线性插值 —— 台阶被转成连续输入,色带消失;邻域极差 >2
             * (发丝/边缘/纹理)100% 保持原值,不损锐度。
             *
             * 代价:需要一份独立的 8bit 输出平面(不能原地写,否则 3×3 邻域会读到
             * 已被改写的行),50MP 多 50MB;逐像素多 8 次邻域读取。
             */
            val smoothFlat: Boolean = false,
        ) : Stage()
    }

    class Spec(val name: String, val type: String, val stages: List<Stage>)

    private var cache: Map<String, Spec>? = null

    /** 从 assets/hncs_pipeline/ 读取管线 JSON（lutpack 生成物，勿手改），结果常驻。 */
    @Synchronized
    fun loadSpecs(context: Context): Map<String, Spec> {
        cache?.let { return it }
        val out = LinkedHashMap<String, Spec>()
        for (file in context.assets.list(ASSET_DIR)!!.filter { it.endsWith(".json") }) {
            val json = context.assets.open("$ASSET_DIR/$file").bufferedReader().use { it.readText() }
            val spec = parse(json)
            out[spec.name] = spec
        }
        cache = out
        return out
    }

    fun parse(json: String): Spec {
        val root = JSONObject(json)
        val stages = ArrayList<Stage>()
        val arr: JSONArray = root.getJSONArray("stages")
        for (i in 0 until arr.length()) {
            val st = arr.getJSONObject(i)
            when (st.getString("op")) {
                "lut" -> {
                    val data = st.getJSONArray("data")
                    val bytes = ByteArray(256)
                    for (k in 0 until 256) bytes[k] = data.getInt(k).toByte()
                    stages.add(Stage.Lut(bytes))
                }
                "clahe" -> stages.add(
                    Stage.Clahe(
                        st.getDouble("clip"),
                        Size(st.getJSONArray("tile").getDouble(0), st.getJSONArray("tile").getDouble(1)),
                    ),
                )
                "sat_mult" -> stages.add(Stage.SatMult(st.getDouble("value")))
                "sat_pre" -> {
                    // 契约:sat_pre 必须是首段(头部 desaturation 语义)。非首段的
                    // sat_pre 会被 apply() 前移执行,静默改变与 PC 端的段序一致性
                    // ——这里显式报警而不是静默放行(2026-10-31 复盘修复)。
                    if (i != 0) {
                        android.util.Log.w(
                            "HncsPipeline",
                            "sat_pre not first in ${root.optString("look")} (index=$i) — will be hoisted to head",
                        )
                    }
                    stages.add(Stage.SatPre(st.getDouble("value")))
                }
                else -> throw IllegalArgumentException("unknown stage op: ${st.getString("op")}")
            }
        }
        return Spec(root.getString("look"), root.getString("type"), stages)
    }

    // ---- 场景自适应参数生成 ----
    // 依据:apply_hncs 完全静态(PC/手机已证忠实),但其参数(gamma 0.8 提亮 +
    // CLAHE 1.25)按偏暗样张校准;日间亮场景会整体发灰 + 平滑天空出现 CLAHE
    // 环状伪影。按 L 通道中位数在「忠实暗场景参数」与「中性亮场景参数」间
    // 线性过渡:gamma 0.8→1.0、CLAHE clip 1.25→0,film curve 恒定保留胶片影调。
    // medianL ≤ DARK_MAX 时与烘焙 JSON 完全一致(夜景对拍基准不受影响)。

    /** film_curve 移植(core/curve.py,apply_hncs 调用参数 toe=0, shoulder=0.5, wp=1.0)。 */
    fun filmCurve(x: Double): Double {
        if (x < 0.1) return x / 0.1 * 0.1          // toe_lift=0: 线性 [0,0.1]→[0,0.1]
        if (x > 0.5) {                              // smoothstep shoulder
            val t2 = (x - 0.5) / 0.5
            return 0.5 + (t2 * t2 * (3 - 2 * t2)) * 0.5
        }
        return x
    }

    /** 场景自适应 stage 序列(替代静态 JSON 的三段)。判据 = L 通道 P75。
     *  定标:夜景 P75=69(→t=0 忠实), 日间停车场 P75=154(→t=1 中性)。 */
    fun buildAdaptiveStages(p75L: Float): List<Stage> = buildAdaptiveStages(255f, p75L)

    /** 兼容旧签名(legacy 8-bit 链)。 */
    fun buildAdaptiveStages(p50L: Float, p75L: Float): List<Stage> =
        buildAdaptiveStages(p50L, p75L, hifi = false)    /**
     * 场景自适应 + 暗场提亮一体化。
     *
     * 暗场分支(2026-09-28, PC 四变体对比定标):大光比逆光图解码后 L P50 可低至 5
     * (半数像素亮度<2%),原始 look 的 gamma 0.8+CLAHE 只能提到 14 → 死黑。
     * PC 初定 gamma 0.75 前置(P50→27)仍偏暗;用带 ChromaComp 的手机链路四档模拟
     * (0.75/0.66/0.60/0.55)复定标:**0.66 为甜点**(P50 5→36,暗部恢复,ChromaComp
     * 压住提亮灰感,墙面无 CLAHE 环;0.60 起可见环,0.55 环明显)。
     * 定标三样张 L P50:桌面逆光 98(正常)、魔方暗场 37(正常)、卧室大光比 5(死黑)。
     * 判据 = P50:LIFT_P50_MAX 及以上不提亮(魔方 37 留安全余量),LIFT_P50_MIN 及
     * 以下满量,中间线性渐入。lift LUT 插入 stages[0],ChromaComp 的提亮比
     * 因此覆盖 lift,彩度补偿完整。lift 是单调映射,P75 直接数学变换,无需二次直方图。
     *
     * hifi=true:四段 8-bit L 链替换为单段 [Stage.FloatTone] 浮点链
     * (lift×gamma 合并指数 → 浮点 CLAHE → curve → 末级抖动量化),消除色带环;
     * 参数语义(lift/gamma/clip 过渡窗)与 legacy 完全一致,仅执行精度不同。
     */
    fun buildAdaptiveStages(
        p50L: Float,
        p75L: Float,
        hifi: Boolean,
        /** true = 常规照片(已过手机 ISP),四项参数按 De-ISP 阻尼修正。 */
        isRaster: Boolean = false,
    ): List<Stage> {
        // De-ISP(2026-11-07 vc173):RAW 的默认参数按高宽容度、平淡的 libraw 解码结果
        // 标定;常规 JPG/HEIC 已过手机 ISP 的多帧合成 + 局部色调映射 + 边缘锐化,
        // 直接套用会出现局部反差过载、暗部 DCT 块被拉亮、锐化白边被放大。
        // 三项阻尼的取值见下方常量;deviation 与验证结论见
        // outputs/HNCS-UltraHDR-可行性与落地报告-2026-11-07.md。
        val maxLiftDrop = if (isRaster) DARK_LIFT_DROP_RASTER else DARK_LIFT_DROP
        val gammaMin = if (isRaster) GAMMA_MIN_RASTER else GAMMA_MIN
        val lift = darkLiftGamma(p50L, maxLiftDrop)
        val p75Eff = (255.0 * Math.pow((p75L / 255.0).coerceIn(0.0, 1.0), lift)).toFloat()
        val t = ((p75Eff - DARK_MAX) / (BRIGHT_MIN - DARK_MAX)).coerceIn(0f, 1f)
        val gamma = gammaMin + (1.0 - gammaMin) * t
        val rawClip = CLAHE_CLIP_BASE * (1.0 - t)
        val clip = if (isRaster) rawClip * CLAHE_DAMP_RASTER else rawClip
        val stages = ArrayList<Stage>()
        if (hifi) {
            // 微平滑默认**关**:实现与几何安全边界已验证(t18/t22),但 12.6MP 实测
            // 代价 +408ms(+26% 管线)、只改动 4.9% 字节(平均差 0.057、最大 11 级)——
            // 收益是"轻微抖动化 8bit 台阶",换不来 0.4s 的导出延迟。需要时把下面这个
            // 常量改成 true(或临时按图开启),代码路径与测试都在。
            stages.add(
                Stage.FloatTone(lift * gamma, clip, smoothFlat = isRaster && FLAT_SMOOTH_ENABLED),
            )
            // 彩度补偿常开:凡 gamma 提亮必有 Lab→RGB 彩度稀释,按提亮比补偿 70%
            stages.add(Stage.ChromaComp(0.7))
            return stages
        }
        if (lift < 1.0 - 1e-6) {
            val liftLut = ByteArray(256) { i ->
                val v = Math.pow(i / 255.0, lift) * 255.0
                Math.round(Math.max(0.0, Math.min(255.0, v))).toInt().toByte()
            }
            stages.add(Stage.Lut(liftLut))
        }
        val gammaLut = ByteArray(256) { i ->
            val v = Math.pow(i / 255.0, gamma) * 255.0
            Math.max(0.0, Math.min(255.0, v)).toInt().toByte()
        }
        stages.add(Stage.Lut(gammaLut))
        if (clip >= 0.05) stages.add(Stage.Clahe(clip, Size(8.0, 8.0)))
        val curveLut = ByteArray(256) { i -> (filmCurve(i / 255.0) * 255.0).toInt().toByte() }
        stages.add(Stage.Lut(curveLut))
        // 彩度补偿常开:凡 gamma 提亮必有 Lab→RGB 彩度稀释,按提亮比补偿 70%
        stages.add(Stage.ChromaComp(0.7))
        return stages
    }

    /** 暗场提亮 gamma(1.0=不提亮,0.66=满量)。判据 L P50,定标见 [buildAdaptiveStages]。 */
    fun darkLiftGamma(p50L: Float, maxDrop: Double = DARK_LIFT_DROP): Double {
        val u = ((LIFT_P50_MAX - p50L) / (LIFT_P50_MAX - LIFT_P50_MIN)).coerceIn(0f, 1f)
        return 1.0 - maxDrop * u
    }

    /**
     * faithful 浮点化:把静态 JSON stages 中的连续段 `[Lut(gamma), Clahe, Lut(curve)]`
     * 折叠为一个 [Stage.FloatTone](表模式),sat_mult/ChromaComp 等其他段原样保留。
     * 折叠后 look 参数语义与 JSON 完全一致(表来自同一份烘焙产物),仅执行精度不同——
     * 中间 8-bit 量化全部消失,末级唯一量化带抖动。未匹配三段模式的结构原样返回
     * (保守:不认识的序列绝不静默改写)。
     */
    fun buildFaithfulHifiStages(stages: List<Stage>): List<Stage> {
        val out = ArrayList<Stage>(stages.size)
        var i = 0
        while (i < stages.size) {
            // 三段模式 [Lut(gamma), Clahe, Lut(curve)]（哈苏系）
            val tri = run {
                val a = stages.getOrNull(i) as? Stage.Lut ?: return@run null
                val c = stages.getOrNull(i + 1) as? Stage.Clahe ?: return@run null
                val b = stages.getOrNull(i + 2) as? Stage.Lut ?: return@run null
                Stage.FloatTone(
                    claheClip = c.clip,
                    gammaTable = a.data,
                    curveTable = b.data,
                    tile = c.tile.width.toInt().coerceAtLeast(1),
                )
            }
            // 两段模式 [Clahe, Lut(curve)]（population-fit 品牌:leica/nikon/6 新品牌/
            // fuji provia/cc_v2/nostalgic_neg_v3）——恒等 gamma + 浮点 CLAHE + 表 curve
            val duo = run {
                val c = stages.getOrNull(i) as? Stage.Clahe ?: return@run null
                val b = stages.getOrNull(i + 1) as? Stage.Lut ?: return@run null
                Stage.FloatTone(
                    liftGamma = 1.0,
                    claheClip = c.clip,
                    curveTable = b.data,
                    tile = c.tile.width.toInt().coerceAtLeast(1),
                )
            }
            when {
                tri != null -> { out.add(tri); i += 3 }
                duo != null -> { out.add(duo); i += 2 }
                else -> { out.add(stages[i]); i++ }
            }
        }
        return out
    }

    /** L 通道百分位(0-255),直方图法,任意分辨率 O(n)。 */
    fun percentileL(bgr: Mat, q: Float): Float {
        val lab = Mat()
        Imgproc.cvtColor(bgr, lab, Imgproc.COLOR_BGR2Lab)
        val ch = ArrayList<Mat>()
        Core.split(lab, ch)
        val pct = percentileLOfL(ch[0], q)
        lab.release()
        ch.forEach { it.release() }
        return pct
    }

    /**
     * 单通道 L(8bit)的百分位，直方图法 O(n)，不做色彩转换。
     *
     * 2026-11-06(B2 决策源统一)：把「统计」从 [percentileL] 里剥出来，好让调用方
     * 在**已经算过 Lab 的基准代理图**上直接取值，避免对 50MP 全幅重复做
     * `BGR2Lab`(那一步比直方图本身贵一个量级)。
     */
    fun percentileLOfL(l8: Mat, q: Float): Float {
        require(l8.channels() == 1) {
            "percentileLOfL 需要单通道 L(实际 ${l8.channels()} 通道);" +
                "整图统计请用 percentileL(bgr, q)"
        }
        val hist = Mat()
        Imgproc.calcHist(listOf(l8), MatOfInt(0), Mat(), hist, MatOfInt(256), MatOfFloat(0f, 256f))
        val total = l8.total().toFloat()
        var acc = 0f
        var pct = 0f
        val hd = FloatArray(256)
        hist.get(0, 0, hd)
        for (i in 0 until 256) {
            acc += hd[i]
            if (acc >= total * q) { pct = i.toFloat(); break }
        }
        hist.release()
        return pct
    }

    /**
     * 场景统计基准代理图：把 BGR 缩到**长边 ≤ [longEdge]** 后取 L 通道。
     *
     * 存在理由(2026-11-06)：场景自适应参数(gamma/clip/lift)与 CLAHE 网格都依赖
     * 直方图，而直方图形状随分辨率变化。旧实现让预览(2400px)与导出(50MP)各自统计，
     * 同一张 RAW 会得到两组不同的 p50/p75 → **同一张照片的预览和导出观感对不上**。
     * 现在两条路都从这里取数，参数必然一致。
     *
     * 契约：
     * - 输入长边已 ≤ [longEdge] 时**不缩放**，直接取该图 L → 预览路径的统计结果
     *   与旧实现逐位相同(预览输出不变)；
     * - 缩放用 INTER_AREA(缩小专用)，不引入额外振铃；
     * - 返回的是新分配的 Mat，调用方负责 release。
     */
    fun canonicalProxyL(bgr: Mat, longEdge: Int = CANONICAL_LONG_EDGE): Mat {
        val long = Math.max(bgr.cols(), bgr.rows())
        val scaled = if (longEdge > 0 && long > longEdge) {
            val s = longEdge.toDouble() / long
            val w = Math.max(1, Math.round(bgr.cols() * s).toInt())
            val h = Math.max(1, Math.round(bgr.rows() * s).toInt())
            val small = Mat()
            Imgproc.resize(bgr, small, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            small
        } else {
            bgr
        }
        val lab = Mat()
        Imgproc.cvtColor(scaled, lab, Imgproc.COLOR_BGR2Lab)
        val ch = ArrayList<Mat>()
        Core.split(lab, ch)
        val l = ch[0]
        ch.forEach { if (it !== l) it.release() }
        lab.release()
        if (scaled !== bgr) scaled.release()
        return l
    }

    /** 兼容旧名:中位数。 */
    fun medianL(bgr: Mat): Float = percentileL(bgr, 0.5f)

    /**
     * [canonicalProxyL] 的「已拆平面」版本(2026-11-07 vc174,零拷贝入口用)。
     *
     * 零拷贝路径手上直接就是 L 平面,不必再经 BGR→Lab。语义保持一致:长边超过
     * [longEdge] 才用 INTER_AREA 缩小,统计口径与预览/RAW 导出同源。
     *
     * 返回新分配的 Mat(无缩放时是 clone),调用方负责 release。
     */
    fun canonicalProxyLOfL(l8: Mat, longEdge: Int = CANONICAL_LONG_EDGE): Mat {
        require(l8.channels() == 1) {
            "canonicalProxyLOfL 需要单通道 L(实际 ${l8.channels()} 通道)"
        }
        val long = Math.max(l8.cols(), l8.rows())
        if (longEdge <= 0 || long <= longEdge) return l8.clone()
        val s = longEdge.toDouble() / long
        val w = Math.max(1, Math.round(l8.cols() * s).toInt())
        val h = Math.max(1, Math.round(l8.rows() * s).toInt())
        val small = Mat()
        Imgproc.resize(l8, small, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        return small
    }

    /** 8bit 梯度门控微平滑的**总开关**(2026-11-07 vc174 实测后默认关,理由见 buildAdaptiveStages)。 */
    const val FLAT_SMOOTH_ENABLED = false

    /** 对 BGR 8bit Mat 应用品牌管线(静态 JSON 规格)。 */
    fun apply(bgr: Mat, spec: Spec): Mat = apply(bgr, spec.stages)

    /** 对 BGR 8bit Mat 应用任意 stage 序列(管线核心)。 */
    fun apply(
        bgr: Mat,
        stages: List<Stage>,
        /**
         * true = 常规照片(JPG/HEIC):开启 ChromaComp 暗部彩噪软门控。
         * RAW 路径必须传 false —— 该分支的输出与 vc172 逐位一致。
         */
        isRaster: Boolean = false,
        /**
         * Ultra HDR 源图自带的 Gainmap(API 34+)。非空时在管线收尾按 SDR 提亮比
         * 做能量守恒衰减,原地改写其 contents 像素;调用方负责随后挂回输出 Bitmap。
         */
        gainmap: android.graphics.Gainmap? = null,
    ): Mat {
        // sat_pre 段:HSV S×value 作用在管线输入 BGR 上(Lab 转换之前,
        // fuji.apply_pro_neg_std 头部 desaturation 语义)。契约要求 sat_pre 为首段。
        val satPre = stages.filterIsInstance<Stage.SatPre>().firstOrNull()
        val preMat = if (satPre != null) hsvDesaturate(bgr, satPre.value) else null
        val src = preMat ?: bgr
        val lab = Mat()
        Imgproc.cvtColor(src, lab, Imgproc.COLOR_BGR2Lab)
        val ch = ArrayList<Mat>()
        Core.split(lab, ch)
        lab.release()
        // 原始 L 快照:循环里 l.release() 会释放当前 L,ChromaComp 需要原始 L 做提亮比。
        val origL = ch[0].clone()
        val done = applyLabPlanes(ch[0], ch[1], ch[2], origL, stages, isRaster, gainmap)
        preMat?.release()
        return done
    }

    /**
     * 从**已拆好的 Lab 四平面**执行管线(2026-11-07 vc174,零拷贝入口)。
     *
     * 契约:四个 Mat 的所有权交给本函数,返回前全部 release;返回的 BGR Mat 由调用方释放。
     * 与 [apply] 共用同一套 stage 执行逻辑,仅入口不同 —— 用于 RASTER 全幅导出:
     * 平面由 [HncsRaw.nativeBitmapToLabPlanes] 直锁 Bitmap 一步产出,跳过
     * RGBA/BGR/Lab 三次全图中转。
     *
     * 注意:含 [Stage.SatPre] 的 spec 不能走这里(该段语义在 BGR 域,平面已无 BGR)。
     */
    fun applyLabPlanes(
        lIn: Mat,
        aIn: Mat,
        bIn: Mat,
        origL: Mat,
        stages: List<Stage>,
        isRaster: Boolean = false,
        gainmap: android.graphics.Gainmap? = null,
    ): Mat {
        require(stages.none { it is Stage.SatPre }) {
            "applyLabPlanes 不支持 SatPre 段(该段在 BGR 域执行,请改走 apply(bgr, …))"
        }
        var l = lIn
        var a = aIn
        var b = bIn

        for (st in stages) {
            when (st) {
                is Stage.Lut -> {
                    val lut = Mat(256, 1, CvType.CV_8UC1)
                    lut.put(0, 0, st.data)
                    val nl = Mat()
                    Core.LUT(l, lut, nl)
                    l.release()
                    l = nl
                }
                is Stage.Clahe -> {
                    val clahe = Imgproc.createCLAHE(st.clip, st.tile)
                    val nl = Mat()
                    clahe.apply(l, nl)
                    l.release()
                    l = nl
                }
                is Stage.FloatTone -> {
                    val nl = applyFloatTone(l, st)
                    if (nl !== l) l.release()
                    l = nl
                }
                is Stage.SatMult -> {
                    val labM = Mat()
                    Core.merge(listOf(l, a, b), labM)
                    val bm = Mat()
                    Imgproc.cvtColor(labM, bm, Imgproc.COLOR_Lab2BGR)
                    labM.release()
                    val hsv = Mat()
                    Imgproc.cvtColor(bm, hsv, Imgproc.COLOR_BGR2HSV)
                    bm.release()
                    val hc = ArrayList<Mat>()
                    Core.split(hsv, hc)
                    val s = hc[1]
                    val n = (s.total()).toInt()
                    val sd = ByteArray(n)
                    s.get(0, 0, sd)
                    val mult = st.value.toFloat()
                    for (k in 0 until n) {
                        val v = sd[k].toInt() and 0xFF
                        // numpy: clip(v*mult,0,255).astype(uint8) = 向零截断
                        val nv = (Math.min(255f, Math.max(0f, v * mult))).toInt()
                        sd[k] = nv.toByte()
                    }
                    s.put(0, 0, sd)
                    Core.merge(hc, hsv)
                    hc.forEach { it.release() }
                    val bgrOut = Mat()
                    Imgproc.cvtColor(hsv, bgrOut, Imgproc.COLOR_HSV2BGR)
                    hsv.release()
                    // 续链修复(2026-10-31 复盘):旧实现把结果存进 done 后 l/a/b 不再
                    // 同步,任何后随段(如 ChromaComp)作用于过期通道,最终 done!=null
                    // 直接返回 → 后随段效果被静默丢弃。现在把饱和度结果重新导出为
                    // l/a/b,后续段继续在真实数据上执行(8bit Lab 往返舍入 ±1,可忽略)。
                    val labR = Mat()
                    Imgproc.cvtColor(bgrOut, labR, Imgproc.COLOR_BGR2Lab)
                    bgrOut.release()
                    val newCh = ArrayList<Mat>()
                    Core.split(labR, newCh)
                    labR.release()
                    val oldL = l; val oldA = a; val oldB = b
                    l = newCh[0]
                    a = newCh[1]
                    b = newCh[2]
                    oldL.release(); oldA.release(); oldB.release()
                }
                is Stage.ChromaComp -> { /* 收尾段,循环后统一处理(见下) */ }
                is Stage.SatPre -> { /* 契约禁止;require 已拦截 */ }
            }
        }
        // ChromaComp 收尾:ratio = clip(L_final / max(L_orig,1), 0.2..3)^κ,
        // a/b 围绕 128 中性点按 ratio 放大。分带 float 处理控内存(50MP 适配)。
        val kappa = stages.filterIsInstance<Stage.ChromaComp>().firstOrNull()?.kappa
        if (kappa != null && kappa > 0.0) {
            val w = l.cols()
            val h = l.rows()
            val band = 512
            // 暗部彩噪软门控(RASTER 专用):按原始 L 做 smoothstep 权重,压住 YUV 4:2:0
            // 暗部色度噪点的放大。用 256 项 8bit LUT 查表,不额外引入逐像素除法。
            val gateLutMat = if (isRaster) {
                val gate = ByteArray(256) { i ->
                    val lo = i.toDouble()
                    val g = ((lo - CHROMA_SHADOW_GATE_MIN) /
                        (CHROMA_SHADOW_GATE_MAX - CHROMA_SHADOW_GATE_MIN)).coerceIn(0.0, 1.0)
                    val smooth = g * g * (3.0 - 2.0 * g)
                    Math.round(smooth * 255.0).toInt().toByte()
                }
                Mat(256, 1, CvType.CV_8UC1).also { it.put(0, 0, gate) }
            } else null
            var y0 = 0
            while (y0 < h) {
                val y1 = Math.min(h, y0 + band)
                val rows = y1 - y0
                val lo8 = origL.rowRange(y0, y1)
                val lf = Mat(); l.rowRange(y0, y1).convertTo(lf, CvType.CV_32F)
                val `of` = Mat(); lo8.convertTo(`of`, CvType.CV_32F)
                // origL = max(origL, 1)
                Core.max(`of`, Scalar(1.0), `of`)
                val ratio = Mat()
                Core.divide(lf, `of`, ratio)                       // L'/L
                Core.min(ratio, Scalar(3.0), ratio)
                Core.max(ratio, Scalar(0.2), ratio)
                Core.pow(ratio, kappa, ratio)
                if (gateLutMat != null) {
                    val g8 = Mat()
                    Core.LUT(lo8, gateLutMat, g8)
                    val g = Mat()
                    g8.convertTo(g, CvType.CV_32F, 1.0 / 255.0)
                    // ratio = 1 + (ratio - 1) * gate
                    Core.subtract(ratio, Scalar(1.0), ratio)
                    Core.multiply(ratio, g, ratio)
                    Core.add(ratio, Scalar(1.0), ratio)
                    g8.release(); g.release()
                }
                for (idx in 1..2) {
                    val c = (if (idx == 1) a else b).rowRange(y0, y1)
                    val cf = Mat(); c.convertTo(cf, CvType.CV_32F)
                    Core.subtract(cf, Scalar(128.0), cf)           // 去中性点 128
                    Core.multiply(cf, ratio, cf)                   // 彩度补偿
                    Core.add(cf, Scalar(128.0), cf)
                    val c8 = Mat()
                    cf.convertTo(c8, CvType.CV_8UC1)               // convertTo 自带 0..255 饱和
                    c8.copyTo(c)
                    c8.release(); cf.release()
                }
                lf.release(); `of`.release(); ratio.release()
                y0 = y1
            }
            gateLutMat?.release()
        }
        // ---- Ultra HDR Gainmap 能量守恒重构(2026-11-07 vc173)----
        // 放在最后一步:L 已定稿、origL 仍在手,衰减用的提亮比才有意义。
        // 必须是**可变** contents(HncsGainmapHelper.ensureMutableContents 已保证);
        // native 返回 false 时不抛错,保留原 Gainmap —— 退化为"亮度略有偏差的 HDR"
        // 好过导出直接失败。
        if (gainmap != null && android.os.Build.VERSION.SDK_INT >= 34 &&
            HncsGainmapHelper.isSdrToHdr(gainmap)
        ) {
            val gmContents = gainmap.gainmapContents
            if (gmContents.isMutable && l.channels() == 1 && origL.channels() == 1) {
                val rMin = gainmap.ratioMin
                val rMax = gainmap.ratioMax
                val gam = gainmap.gamma
                val ok = runCatching {
                    HncsRaw.nativeRebuildGainmap(
                        gainmapBitmap = gmContents,
                        lFinalDataAddr = l.dataAddr(), lFinalStepBytes = l.step1(0).toInt(),
                        lOrigDataAddr = origL.dataAddr(), lOrigStepBytes = origL.step1(0).toInt(),
                        fullW = l.cols(), fullH = l.rows(),
                        ratioMin = rMin[0], ratioMax = rMax[0], gamma = gam[0],
                        dampingAlpha = GAINMAP_DAMPING_ALPHA,
                    )
                }.getOrDefault(false)
                android.util.Log.i(
                    "HncsPipeline",
                    "gainmap rebuild ok=$ok gm=${gmContents.width}x${gmContents.height} " +
                        "l=${l.cols()}x${l.rows()} rMin=${rMin[0]} rMax=${rMax[0]} " +
                        "gamma=${gam[0]} alpha=$GAINMAP_DAMPING_ALPHA",
                )
            } else {
                android.util.Log.w(
                    "HncsPipeline",
                    "gainmap skip: mutable=${gmContents.isMutable} " +
                        "channels=${l.channels()}/${origL.channels()}",
                )
            }
        }
        // 最终合成:统一从(可能经 SatMult 续链的)l/a/b 走 Lab→BGR,单一出口。
        val labM = Mat()
        Core.merge(listOf(l, a, b), labM)
        val done = Mat()
        Imgproc.cvtColor(labM, done, Imgproc.COLOR_Lab2BGR)
        labM.release()
        l.release()
        a.release()
        b.release()
        origL.release()
        return done
    }

    /**
     * BGR→HSV→S×value(向零截断)→BGR。与 numpy `hsv[:,:,1]=clip(S*v)` 后
     * astype(uint8) 逐位同语义(复用 SatMult 的字节循环口径)。
     */
    private fun hsvDesaturate(bgr: Mat, value: Double): Mat {
        val hsv = Mat()
        Imgproc.cvtColor(bgr, hsv, Imgproc.COLOR_BGR2HSV)
        val ch = ArrayList<Mat>()
        Core.split(hsv, ch)
        val s = ch[1]
        val n = (s.total()).toInt()
        val sd = ByteArray(n)
        s.get(0, 0, sd)
        val mult = value.toFloat()
        for (k in 0 until n) {
            val v = sd[k].toInt() and 0xFF
            sd[k] = (Math.min(255f, Math.max(0f, v * mult))).toInt().toByte()
        }
        s.put(0, 0, sd)
        Core.merge(ch, hsv)
        ch.forEach { it.release() }
        val out = Mat()
        Imgproc.cvtColor(hsv, out, Imgproc.COLOR_HSV2BGR)
        hsv.release()
        return out
    }

    /**
     * 浮点 L 链执行(in-place 替换 [l] 内容)。语义对齐 scripts/hncs_hifi.py:
     *
     *   l01 = (L/255) ^ liftGamma            # gamma float LUT(输入仅 256 个离散值,输出不量化)
     *   l01 = clahe_float(l01, clip, 8×8)    # bins 细直方图,连续 CDF,4 邻 tile 中心双线性
     *   l01 = film_curve(l01)                # 16bit LUT(中间 16bit 平台不可见)
     *   L8  = round(l01×255 + U(-0.5,0.5))   # 唯一一次量化,带抖动
     *
     * 内存:50MP float 全图 ≈200MB 不可行 → 分带(band=512 行)两遍扫描:
     *   pass1 分带累计 64 tile × bins 直方图(clip≤0 跳过);
     *   pass2 分带逐像素 混合→curve→抖动→写回。缓冲区跨带复用,无逐带大分配。
     * 列几何(fx/x0/x1/wx)整图预计算一次;行几何(fy/wy)逐行算(除法/ floor 每行一次)。
     * 抖动用 4096 项均匀噪声表循环取用(与图像内容无关联,统计上等效连续均匀)。
     */
    private fun applyFloatTone(src: Mat, st: Stage.FloatTone): Mat {
        val w = src.cols()
        val h = src.rows()
        val gy = st.tile
        val gx = st.tile
        val bins = st.bins
        val band = 512
        val doClahe = st.claheClip > 0.0

        // gamma float 映射:表模式 = JSON byte 表 float 化(值不 round,消除中间量化);
        // 幂函数模式 = (i/255)^liftGamma。两者输入都只有 256 个离散值 → 零成本消除 gamma 平台。
        val gammaF = if (st.gammaTable != null) {
            FloatArray(256) { (st.gammaTable[it].toInt() and 0xFF) / 255f }
        } else {
            FloatArray(256) { Math.pow(it / 255.0, st.liftGamma).toFloat() }
        }
        // curve float 映射:表模式 = 256 项 JSON 表线性插值上采样 16bit(8bit 烘制拐点
        // 残余 ≤1 级,且 curve 位于链尾不再被 CLAHE 放大,dither 覆盖);
        // 幂函数模式 = filmCurve 连续采样。
        val curveF = if (st.curveTable != null) {
            val t = st.curveTable
            FloatArray(65536) { k ->
                val p = k / 65535.0 * 255.0
                val i0 = p.toInt().coerceIn(0, 255)
                val i1 = Math.min(255, i0 + 1)
                val fr = p - i0
                ((t[i0].toInt() and 0xFF) * (1.0 - fr) + (t[i1].toInt() and 0xFF) * fr).toFloat()
            }
        } else {
            FloatArray(65536) { filmCurve(it / 65535.0).toFloat() }
        }
        // 抖动表:±0.5/255 均匀噪声,固定种子(与 PC hncs_hifi.py seed 纪律一致,结果可复现)
        val rng = java.util.Random(0x484E4353L)
        val jitter = FloatArray(4096) { (rng.nextDouble() - 0.5).toFloat() }

        // ---- CLAHE LUT(64 tile × bins,值域 [0,1]):pass1 直方图 → 裁剪重分配 → CDF ----
        val luts = if (doClahe) FloatArray(gy * gx * bins) else null
        val th = h.toDouble() / gy
        val tw = w.toDouble() / gx
        if (doClahe && luts != null) {
            val hist = IntArray(gy * gx * bins)
            val buf = ByteArray(w)
            var y = 0
            while (y < h) {
                val rows = Math.min(band, h - y)
                val ty = Math.min(gy - 1, (y / th).toInt()) * gx
                for (r in 0 until rows) {
                    src.get(y + r, 0, buf)
                    for (x in 0 until w) {
                        val g = gammaF[buf[x].toInt() and 0xFF]
                        val idx = Math.min(bins - 1, (g * (bins - 1)).toInt())
                        val tx = Math.min(gx - 1, (x / tw).toInt())
                        hist[(ty + tx) * bins + idx]++
                    }
                }
                y += rows
            }
            // 裁剪(thresh = clip×tileArea/bins,超出均匀重分配) → CDF 归一化(cdf/tileArea ∈ [0,1])
            val tileArea = th * tw
            val thresh = st.claheClip * tileArea / bins
            val h2 = DoubleArray(bins)
            for (t in 0 until gy * gx) {
                val base = t * bins
                var excess = 0.0
                for (b in 0 until bins) {
                    val hv = hist[base + b].toDouble()
                    val d = hv - thresh
                    if (d > 0) { excess += d; h2[b] = thresh } else h2[b] = hv
                }
                val redist = excess / bins
                var cdf = 0.0
                for (b in 0 until bins) {
                    cdf += h2[b] + redist
                    luts[base + b] = (cdf / tileArea).toFloat()
                }
            }
        }

        // ---- pass2:分带逐像素(4 邻 tile 中心双线性 → curve → 抖动量化) ----
        // 列几何整图预计算一次(OpenCV 同款中心几何:(x+0.5)/tile-0.5,越界侧权重置 0)
        val x0a = IntArray(w)
        val x1a = IntArray(w)
        val wxa = DoubleArray(w)
        for (x in 0 until w) {
            val f = (x + 0.5) / tw - 0.5
            val x0 = Math.max(0, Math.min(gx - 1, Math.floor(f).toInt()))
            x0a[x] = x0
            x1a[x] = Math.min(x0 + 1, gx - 1)
            wxa[x] = if (f < 0) 0.0 else Math.min(1.0, Math.max(0.0, f - Math.floor(f)))
        }
        // 梯度门控平滑必须写独立平面:原地写会让下一行的 3×3 邻域读到已改写的行
        // (分带边界还会出现 512 行一见的缝)。不开启时仍原地写,省掉这块内存。
        val dst = if (st.smoothFlat) Mat(h, w, CvType.CV_8UC1) else null
        val buf = ByteArray(w)
        val rowPrev = if (st.smoothFlat) ByteArray(w) else null
        val rowNext = if (st.smoothFlat) ByteArray(w) else null
        val out = ByteArray(w * Math.min(band, h))
        var pix = 0
        var y2 = 0
        while (y2 < h) {
            val rows = Math.min(band, h - y2)
            var o = 0
            for (r in 0 until rows) {
                val yy = y2 + r
                // buf = 当前行(原始输入,未被改写)
                src.get(yy, 0, buf)
                val smoothOn = st.smoothFlat && rowPrev != null && rowNext != null && w >= 3
                if (smoothOn) {
                    if (yy > 0) src.get(yy - 1, 0, rowPrev!!) else System.arraycopy(buf, 0, rowPrev!!, 0, w)
                    if (yy < h - 1) src.get(yy + 1, 0, rowNext!!) else System.arraycopy(buf, 0, rowNext!!, 0, w)
                }
                val f = (yy + 0.5) / th - 0.5
                val y0 = Math.max(0, Math.min(gy - 1, Math.floor(f).toInt()))
                val y1 = Math.min(y0 + 1, gy - 1)
                val wy = if (f < 0) 0.0 else Math.min(1.0, Math.max(0.0, f - Math.floor(f)))
                val rowY0 = y0 * gx
                val rowY1 = y1 * gx
                val gwy = 1.0 - wy
                for (x in 0 until w) {
                    val c0 = buf[x].toInt() and 0xFF
                    var v: Double
                    if (smoothOn && x > 0 && x < w - 1) {
                        // 梯度门控:4 邻域与中心极差 ≤2 = 8bit 量化台阶区,做亚像素平均;
                        // 否则原值通过(边缘/纹理一像素都不动)。
                        val lN = buf[x - 1].toInt() and 0xFF
                        val rN = buf[x + 1].toInt() and 0xFF
                        val uN = rowPrev!![x].toInt() and 0xFF
                        val dN = rowNext!![x].toInt() and 0xFF
                        val maxDiff = Math.max(
                            Math.max(Math.abs(lN - c0), Math.abs(rN - c0)),
                            Math.max(Math.abs(uN - c0), Math.abs(dN - c0)),
                        )
                        if (maxDiff <= FLAT_SMOOTH_MAX_DIFF) {
                            val ul = rowPrev!![x - 1].toInt() and 0xFF
                            val ur = rowPrev!![x + 1].toInt() and 0xFF
                            val dl = rowNext!![x - 1].toInt() and 0xFF
                            val dr = rowNext!![x + 1].toInt() and 0xFF
                            // 3×3 高斯 [1,2,1;2,4,2;1,2,1]/16 —— 与 OpenCV 同核
                            val avg = (4.0 * c0 + 2.0 * (lN + rN + uN + dN) + (ul + ur + dl + dr)) / 16.0
                            val i0 = Math.min(254, avg.toInt())
                            val fr = avg - i0
                            v = gammaF[i0] * (1.0 - fr) + gammaF[i0 + 1] * fr
                        } else {
                            v = gammaF[c0].toDouble()
                        }
                    } else {
                        v = gammaF[c0].toDouble()
                    }
                    if (luts != null) {
                        val idx = Math.min(bins - 1, (v * (bins - 1)).toInt())
                        val wx = wxa[x]
                        val gwx = 1.0 - wx
                        val v00 = luts[(rowY0 + x0a[x]) * bins + idx]
                        val v01 = luts[(rowY0 + x1a[x]) * bins + idx]
                        val v10 = luts[(rowY1 + x0a[x]) * bins + idx]
                        val v11 = luts[(rowY1 + x1a[x]) * bins + idx]
                        v = gwy * (gwx * v00 + wx * v01) + wy * (gwx * v10 + wx * v11)
                    }
                    val k = Math.max(0, Math.min(65535, Math.round(v * 65535.0).toInt()))
                    var lf = curveF[k] * 255f
                    if (st.dither) {
                        lf += jitter[pix and 4095]
                        pix++
                    }
                    out[o++] = Math.round(Math.max(0f, Math.min(255f, lf))).toByte()
                }
            }
            if (dst != null) dst.put(y2, 0, out, 0, w * rows) else src.put(y2, 0, out, 0, w * rows)
            y2 += rows
        }
        return dst ?: src
    }

    /** RGBA 位图字节流 → BGR Mat（HNCS 管线入口格式）。 */
    fun rgbaBytesToBgrMat(rgba: ByteArray, w: Int, h: Int): Mat {
        val rgbaMat = Mat(h, w, CvType.CV_8UC4)
        rgbaMat.put(0, 0, rgba)
        val bgr = Mat()
        Imgproc.cvtColor(rgbaMat, bgr, Imgproc.COLOR_RGBA2BGR)
        rgbaMat.release()
        return bgr
    }

    /** ARGB_8888 Bitmap → BGR Mat（导出链路入口，50MP 大图在 native 堆）。 */
    fun rgbaBitmapToBgrMat(bmp: android.graphics.Bitmap): Mat {
        val rgba = Mat()
        org.opencv.android.Utils.bitmapToMat(bmp, rgba)
        val bgr = Mat()
        Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
        rgba.release()
        return bgr
    }

    /** BGR Mat → ARGB_8888 Bitmap。 */
    fun bgrMatToBitmap(bgr: Mat): android.graphics.Bitmap {
        val rgba = Mat()
        Imgproc.cvtColor(bgr, rgba, Imgproc.COLOR_BGR2RGBA)
        val bmp = android.graphics.Bitmap.createBitmap(rgba.cols(), rgba.rows(), android.graphics.Bitmap.Config.ARGB_8888)
        org.opencv.android.Utils.matToBitmap(rgba, bmp)
        rgba.release()
        return bmp
    }

    const val ASSET_DIR = "hncs_pipeline"
    const val DEFAULT_LOOK = "hasselblad_hncs"

    /**
     * 场景统计基准代理图长边(2026-11-06 B2)。与预览解码长边同值——预览图本身就
     * 是这个尺寸，故预览路径的统计与旧实现**逐位相同**，只有导出(50MP)改成先缩到
     * 这个尺寸再统计。改这个值等于改所有已定标参数(gamma/clip/lift)的输入分布，
     * 必须重跑三张定标样张(P50=98/37/5)。
     */
    const val CANONICAL_LONG_EDGE = 2400

    // 场景自适应过渡窗(L P75 0-255):≤DARK_MAX 走忠实暗场景参数,≥BRIGHT_MIN 走中性亮场景参数
    // 定标:夜景 P75=69(→t=0 忠实), 日间停车场 P75=154(→t=1 中性);室内暗景魔方 P75=67→t=0
    const val DARK_MAX = 90f
    const val BRIGHT_MIN = 150f

    // 暗场提亮判据(L P50 0-255):≥LIFT_P50_MAX 不提亮,≤LIFT_P50_MIN 满量
    // 定标(2026-09-28):桌面逆光 P50=98/魔方暗场 P50=37(正常,不触发),卧室大光比 P50=5(死黑,满量)
    const val LIFT_P50_MIN = 10f
    const val LIFT_P50_MAX = 35f

    // 满量提亮幅度:gamma 1.0→0.66(手机链路四档模拟定标,见 buildAdaptiveStages 注释)
    const val DARK_LIFT_DROP = 0.34

    // ---- RASTER(已过 ISP 的 JPG/HEIC)De-ISP 阻尼(2026-11-07 vc173)----
    // 依照 docs 方案二落地。四项的取值逻辑:
    //  · 提亮幅度减半(0.34→0.16,最低 gamma 0.66→0.84):暗部 8×8 DCT 块在
    //    γ=0.66 的强提亮下会被放大成可见方块,普通照片不需要这么大的救援量;
    //  · 基础 gamma 下限 0.80→0.88:保护手机 ISP 已经调好的中间调层次;
    //  · CLAHE clip ×0.65:避免与 ISP 的局部色调映射(LTM)叠加出"发脆"的局部反差;
    //  · 暗部彩噪软门控(见 CHROMA_SHADOW_GATE_MIN/MAX):YUV 4:2:0 半采样的色度
    //    在暗部本就不可靠,按亮度门控不做彩度放大。
    const val DARK_LIFT_DROP_RASTER = 0.16
    const val GAMMA_MIN = 0.80
    const val GAMMA_MIN_RASTER = 0.88
    const val CLAHE_CLIP_BASE = 1.25
    const val CLAHE_DAMP_RASTER = 0.65

    /** 暗部彩度放大门控区间(L_orig,0-255):≤4 完全不放大,≥24 全量,中间 smoothstep。 */
    const val CHROMA_SHADOW_GATE_MIN = 4.0
    const val CHROMA_SHADOW_GATE_MAX = 24.0

    /**
     * 梯度门控微平滑的邻域极差阈值(8bit L 级)。
     * ≤2 判为 8bit 量化台阶区(快触发,但 3 级以上的真实细节会被判成台阶而抹平);
     * ≥2 才动手会把 JPEG 的自然噪声也算进台阶。取 2 是「台阶最大跨度就是 2 级」的
     * 直接推论:曲线拉伸前的台阶本身极少超过 2 级。
     */
    const val FLAT_SMOOTH_MAX_DIFF = 2

    /**
     * Gainmap 衰减的阻尼系数 α(0..1):SDR 提亮 1 档时,对数增益回落 α 档。
     * 取 0.8 而非 1.0 —— 满量对冲等于「HDR 观感完全跟随 SDR 提亮」,高光通透感会被
     * 一起抹掉;0.8 只压住过曝风险,保留原有高光层次。改这个值必须重跑 t10。
     */
    const val GAINMAP_DAMPING_ALPHA = 0.80f
}
