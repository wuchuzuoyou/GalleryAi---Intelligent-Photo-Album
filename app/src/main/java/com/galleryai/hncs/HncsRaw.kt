package com.galleryai.hncs

/**
 * HNCS RAW 解码 JNI 入口。
 *
 * LibRaw 0.22.1 @ b860248（与 PC 端 rawpy 0.27.1 打包源码同 commit），
 * 参数对齐 rawpy.postprocess(use_camera_wb=True, output_bps=8, no_auto_bright=False)。
 * 对拍结论：E2E 50MP max diff=6（F:/HNCS/phonetest/解码对拍报告.md）。
 */
object HncsRaw {

    init {
        System.loadLibrary("hncsraw")
    }

    /**
     * 解码 DNG 并按长边降采样（native 双线性），返回 ARGB_8888 位图字节流（RGBA 序）。
     * dims[0]/[1] 回填输出宽高。降采样在 native 完成，Java 堆零压力。
     */
    external fun decodeDngScaled(path: String, longEdge: Int, dims: IntArray): ByteArray?

    /** 全分辨率解码一步到位：native 创建并填充 ARGB_8888 Bitmap（Java 堆零压力）。 */
    external fun decodeDngFull(path: String): android.graphics.Bitmap?

    /** RAW 头中的等效焦距与物理焦距。仅读取元数据，不解码像素。 */
    external fun readRawFocalLengths(path: String): FloatArray?

    internal const val LINEAR_META_SIZE = 11
    internal const val BASELINE_EXPOSURE_INDEX = 8
    internal const val LINEAR_HEADROOM_INDEX = 9
    internal const val METER_EV100_INDEX = 10

    /**
     * 4:4:4 JPEG 编码。原生编码器保留全分辨率色度。
     */
    external fun encodeJpeg444(bitmap: android.graphics.Bitmap, quality: Int, path: String): Boolean

    /**
     * **线性 RAW 解码**（v4.12.0，RAW 胶片链路专用）：输出相机空间的 16bit RGB，
     * 不乘白平衡、不过色彩矩阵、不自动提亮、不套 gamma。
     *
     * 有 DNG 镜头增益表时，在去马赛克前校正 Bayer 数据。
     *
     * @param longEdge 长边上限，>0 时在 native 做双线性降采样；<=0 全分辨率。
     *   50MP DNG 全解会占用 300MB 级以上（uint16×3），预览务必传目标长边。
     * @param dims 长度 2，回填输出宽高。
     * @param meta 回填 `[cam_mul0..3, black, white, flip, colors, baselineExposure, headroom, ev100]`。
     * @param correctDng 可在解码对照测试中关闭镜头校正和高光重建。
     * @param awbSamples 可选的单元素输出，回填 M9 在全尺寸传感器坐标取样的 RGB 窗口。
     * @return uint16 交错 RGB（w*h*3），失败 null。
     */
    external fun decodeDngLinear16(
        path: String, longEdge: Int, dims: IntArray, meta: FloatArray,
        correctDng: Boolean = true,
        awbSamples: Array<ShortArray?>? = null,
    ): ShortArray?

    /**
     * Bitmap 零拷贝直转 Lab 四平面(2026-11-07 vc174)。
     *
     * 直接锁 Bitmap 像素缓冲,单遍完成「传递函数 → XYZ → Lab」并写入四张单通道平面;
     * 同时把透明像素的黑底合成下沉到寄存器。取代
     * `Utils.bitmapToMat(RGBA) → cvtColor(BGR) → cvtColor(Lab) → split` 这条链
     * (50MP 上省掉 RGBA 200MB + BGR 150MB + Lab 150MB + split 150MB 的中间分配)。
     *
     * @param isDisplayP3 源位图是 Display P3 时切 P3→XYZ 矩阵。**输出仍是 sRGB**:
     *   调用方不得给结果位图打 P3 标签,否则同一组数字被当成更宽色域 → 颜色过饱和。
     * @return 是否成功(Bitmap 非 RGBA_8888 或加锁失败返回 false)
     */
    external fun nativeBitmapToLabPlanes(
        bitmap: android.graphics.Bitmap, isDisplayP3: Boolean,
        l8DataAddr: Long, l8Step: Int,
        lOrig8DataAddr: Long, lOrig8Step: Int,
        a8DataAddr: Long, a8Step: Int,
        b8DataAddr: Long, b8Step: Int,
    ): Boolean

    /**
     * Ultra HDR Gainmap 能量守恒重构(原地改写 [gainmapBitmap] 像素)。
     *
     * 输入是 HNCS 管线**处理前/后**的两张 8bit L 平面地址(OpenCV Mat.dataAddr()),
     * 以及 Gainmap 元数据(R 通道的 ratioMin/ratioMax/gamma)。native 侧按逐像素
     * 提亮比 r=L_final/L_orig 衰减对数增益,只降不升。
     *
     * @return 是否执行成功(位图格式/参数不合法返回 false,调用方应保留原 Gainmap)
     */
    external fun nativeRebuildGainmap(
        gainmapBitmap: android.graphics.Bitmap,
        lFinalDataAddr: Long, lFinalStepBytes: Int,
        lOrigDataAddr: Long, lOrigStepBytes: Int,
        fullW: Int, fullH: Int,
        ratioMin: Float, ratioMax: Float, gamma: Float, dampingAlpha: Float,
    ): Boolean

    /** 查询 native 库是否完成加载并初始化加速查找表。 */
    external fun nativePing(): Int

    /** FotuFilm 相机线性 RGB → 65³ 光谱物理查表 → P3 → sRGB ARGB 像素批处理。 */
    external fun fotuRenderCameraBand(
        camera: ShortArray,
        startPixel: Int,
        count: Int,
        camToPp: FloatArray,
        ppToSrgb: FloatArray,
        srcHueSat: FloatArray?,
        srcDims: IntArray?,
        srcSrgb: Boolean,
        kScene: Float,
        lattice: FloatArray,
        latticeN: Int,
        outPixels: IntArray,
    ): Boolean

    /** FotuFilm 含光晕/颗粒的 65³ 编码数组 → P3 → sRGB ARGB 像素批处理。 */
    external fun fotuEvalLatticeSrgbBand(
        codeRgb: FloatArray,
        count: Int,
        ppToSrgb: FloatArray,
        lattice: FloatArray,
        latticeN: Int,
        outPixels: IntArray,
        dstOffset: Int,
    ): Boolean

    /** OPPO 大师模式 64³ 3D LUT 三线性查表批处理。 */
    external fun oppoTrilinearBand(
        lut: FloatArray,
        size: Int,
        src: FloatArray,
        startPixel: Int,
        count: Int,
        out: FloatArray,
    ): Boolean

    /** OPPO 大师模式条带 P3 SDR → sRGB ARGB 批处理。 */
    external fun oppoFinishStripBand(
        sdrP3: FloatArray,
        width: Int,
        rows: Int,
        p3ToSrgb: FloatArray,
        outPixels: IntArray,
        dstOffset: Int,
    ): Boolean
}
