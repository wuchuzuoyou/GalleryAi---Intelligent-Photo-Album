package com.galleryai.hncs

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc

/**
 * HNCS 从零验证(2026-10-31 复盘,仪表化真机测试)。
 *
 * 目的:抛开既有结论,逐环节重新取证——
 *  1. RAW 家族解码(现网样本 = m9_src.dng,已推入 MediaStore);
 *  2. 常规照片(JPEG)解码 + EXIF 转正 + 不透明化;
 *  3. adaptive-hifi 管线端到端(分位数 → FloatTone 浮点链 → ChromaComp);
 *  4. faithful sat_mult 续链修复的数值证明(修复前 ChromaComp 静默无效,修复后有效);
 *  5. FloatTone 抖动确定性(固定种子 → 两次输出逐字节一致);
 *  6. 全分辨率双路径(RAW native 直写 / RASTER 8192 保护);
 *  7. 误标格式的优雅失败(LibRaw 拒绝 → null,不崩溃)。
 *  8. RGBA 字节 ↔ BGR Mat 往返无损。
 *  9. 场景统计基准代理图(B2:预览与导出同源统计的三条契约)。
 *
 * 输出:关键中间产物写入 app 外部 files/hncs_verify/ 供拉取比对;耗时走 logcat(tag=HncsVerify)。
 * 运行:gradlew :app:connectedDebugAndroidTest(需真机在线)。
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class HncsVerificationTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun log(msg: String) = android.util.Log.i("HncsVerify", msg)

    /** MediaStore 里按显示名找 uri。 */
    private fun uriByName(name: String): Uri? {
        val proj = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME)
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj,
            "${MediaStore.Images.Media.DISPLAY_NAME}=?", arrayOf(name), null,
        )?.use { c ->
            if (c.moveToFirst()) {
                val id = c.getLong(0)
                return android.content.ContentUris.withAppendedId(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id,
                )
            }
        }
        return null
    }

    /** 最近的若干 JPEG uri(倒序;最新一张可能是云端占位/未下载,逐张尝试)。
     *  [cameraOnly] = 只取 DCIM/Camera 下的相机原片 —— 相册最近的 JPEG 常被截图淹没
     *  (截图有大片纯黑/纯白 → p50 极低或极高),做观感/亮度类 A/B 必须排除。 */
    private fun recentJpegUris(limit: Int = 5, cameraOnly: Boolean = false): List<Uri> {
        val out = ArrayList<Uri>()
        val proj = arrayOf(MediaStore.Images.Media._ID)
        val mimeCol = MediaStore.Images.Media.MIME_TYPE
        val pathCol = MediaStore.Images.Media.RELATIVE_PATH
        val selection: String
        val args: Array<String>
        if (cameraOnly) {
            selection = "$mimeCol=? AND $pathCol LIKE ?"
            args = arrayOf("image/jpeg", "DCIM/Camera%")
        } else {
            selection = "$mimeCol=?"
            args = arrayOf("image/jpeg")
        }
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj,
            selection, args,
            "${MediaStore.Images.Media.DATE_ADDED} DESC",
        )?.use { c ->
            while (c.moveToNext() && out.size < limit) {
                out.add(
                    android.content.ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0),
                    ),
                )
            }
        }
        return out
    }

    private fun openCv() {
        assertTrue(OpenCVLoader.initLocal())
    }

    private fun saveOut(bmp: Bitmap, name: String) {
        try {
            val dir = context.getExternalFilesDir("hncs_verify")!!
            java.io.File(dir, name).outputStream().use {
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, it)
            }
        } catch (t: Throwable) {
            log("saveOut $name failed: ${t.message}")
        }
    }

    // ---- 1. RAW 家族解码 ----

    @Test
    fun t01_rawDecodeScaled() {
        openCv()
        val uri = uriByName("hncs_verify.dng")
        assertNotNull("hncs_verify.dng 不在 MediaStore(先推送并扫描)", uri)
        val dims = IntArray(2)
        val t0 = android.os.SystemClock.elapsedRealtime()
        val rgba = HncsSource.decodeScaled(context, uri!!, HncsSource.Kind.RAW, 2400, dims)
        val ms = android.os.SystemClock.elapsedRealtime() - t0
        assertNotNull("RAW 解码返回 null", rgba)
        assertEquals(dims[0] * dims[1] * 4, rgba!!.size)
        assertTrue("降采样未生效: ${dims[0]}x${dims[1]}", maxOf(dims[0], dims[1]) <= 2400)
        log("1 rawDecodeScaled ${dims[0]}x${dims[1]} in ${ms}ms bytes=${rgba.size}")
    }

    // ---- 2. 常规照片解码 ----

    @Test
    fun t02_rasterDecodeScaled() {
        openCv()
        val dims = IntArray(2)
        var ok: Pair<Uri, ByteArray>? = null
        val t0 = android.os.SystemClock.elapsedRealtime()
        for (u in recentJpegUris()) {
            val rgba = HncsSource.decodeScaled(context, u, HncsSource.Kind.RASTER, 2400, dims)
            if (rgba != null) { ok = u to rgba; break }
            log("2 skip undecodable jpeg: $u")
        }
        val ms = android.os.SystemClock.elapsedRealtime() - t0
        assertNotNull("5 张 JPEG 均解码失败(设备无可用本地 JPEG?)", ok)
        val rgba = ok!!.second
        assertEquals(dims[0] * dims[1] * 4, rgba.size)
        assertTrue(maxOf(dims[0], dims[1]) <= 2400)
        log("2 rasterDecodeScaled ${dims[0]}x${dims[1]} in ${ms}ms uri=${ok.first}")
    }

    // ---- 3. adaptive-hifi 端到端(RAW) ----

    @Test
    fun t03_pipelineAdaptiveHifiRaw() {
        openCv()
        val uri = uriByName("hncs_verify.dng")!!
        val dims = IntArray(2)
        val rgba = HncsSource.decodeScaled(context, uri, HncsSource.Kind.RAW, 2400, dims)!!
        val bgr = HncsPipeline.rgbaBytesToBgrMat(rgba, dims[0], dims[1])
        val t0 = android.os.SystemClock.elapsedRealtime()
        val p50 = HncsPipeline.percentileL(bgr, 0.5f)
        val p75 = HncsPipeline.percentileL(bgr, 0.75f)
        val stages = HncsPipeline.buildAdaptiveStages(p50, p75, hifi = true)
        val out = HncsPipeline.apply(bgr, stages)
        val ms = android.os.SystemClock.elapsedRealtime() - t0
        assertEquals(dims[0], out.cols())
        assertEquals(dims[1], out.rows())
        val bmp = HncsPipeline.bgrMatToBitmap(out)
        saveOut(bmp, "verify_adaptive_hifi_raw.jpg")
        bmp.recycle()
        log("3 pipelineAdaptiveHifiRaw p50=$p50 p75=$p75 stages=${stages.size} in ${ms}ms")
        bgr.release(); out.release()
    }

    // ---- 4. sat_mult 续链修复的数值证明 ----

    @Test
    fun t04_satMultRechain() {
        openCv()
        val uri = uriByName("hncs_verify.dng")!!
        val dims = IntArray(2)
        val rgba = HncsSource.decodeScaled(context, uri, HncsSource.Kind.RAW, 1200, dims)!!
        val bgr = HncsPipeline.rgbaBytesToBgrMat(rgba, dims[0], dims[1])
        // 构造 SatMult 位于中段 + ChromaComp 收尾(旧实现下 ChromaComp 静默无效)
        val liftLut = ByteArray(256) { (Math.pow(it / 255.0, 0.9) * 255.0).toInt().toByte() }
        val withComp = HncsPipeline.apply(
            bgr,
            listOf(
                HncsPipeline.Stage.Lut(liftLut),
                HncsPipeline.Stage.SatMult(0.6),
                HncsPipeline.Stage.ChromaComp(0.7),
            ),
        )
        val withoutComp = HncsPipeline.apply(
            bgr,
            listOf(
                HncsPipeline.Stage.Lut(liftLut),
                HncsPipeline.Stage.SatMult(0.6),
            ),
        )
        // 断言:两者显著不同(ChromaComp 生效 = 续链成功;修复前逐位相等)
        val w = withComp.cols(); val h = withComp.rows()
        var diff = 0L; var sum = 0L
        val n = w * h
        val dw = ByteArray(n * 3); withComp.get(0, 0, dw)
        val db = ByteArray(n * 3); withoutComp.get(0, 0, db)
        for (k in 0 until n * 3) {
            diff += Math.abs(dw[k] - db[k])
            sum += db[k].toInt() and 0xFF
        }
        val meanDiff = diff.toDouble() / n / 3
        log("4 satMultRechain meanDiff=$meanDiff meanBase=${sum.toDouble() / n / 3}")
        assertTrue("ChromaComp 在 SatMult 之后仍无效(续链未生效)", meanDiff > 0.5)
        withComp.release(); withoutComp.release(); bgr.release()
    }

    // ---- 5. FloatTone 抖动确定性 ----

    @Test
    fun t05_floatToneDeterministic() {
        openCv()
        val uri = uriByName("hncs_verify.dng")!!
        val dims = IntArray(2)
        val rgba = HncsSource.decodeScaled(context, uri, HncsSource.Kind.RAW, 800, dims)!!
        val bgr = HncsPipeline.rgbaBytesToBgrMat(rgba, dims[0], dims[1])
        val stages = HncsPipeline.buildAdaptiveStages(30f, 60f, hifi = true)
        val out1 = HncsPipeline.apply(bgr.clone(), stages)
        val out2 = HncsPipeline.apply(bgr.clone(), stages)
        val n = out1.rows() * out1.cols() * out1.channels()
        val a = ByteArray(n.toInt()); out1.get(0, 0, a)
        val b2 = ByteArray(n.toInt()); out2.get(0, 0, b2)
        assertTrue("两次处理结果不一致(抖动未固定种子)", a.contentEquals(b2))
        log("5 floatToneDeterministic ok (${n}B identical)")
        out1.release(); out2.release(); bgr.release()
    }

    // ---- 6. 全分辨率双路径 ----

    @Test
    fun t06_decodeFullBothPaths() {
        openCv()
        val uri = uriByName("hncs_verify.dng")!!
        val t0 = android.os.SystemClock.elapsedRealtime()
        val fullRaw = HncsSource.decodeFull(context, uri, HncsSource.Kind.RAW)
        val msRaw = android.os.SystemClock.elapsedRealtime() - t0
        assertNotNull(fullRaw)
        log("6a decodeFull RAW ${fullRaw!!.width}x${fullRaw.height} in ${msRaw}ms")
        val bgr = HncsPipeline.rgbaBitmapToBgrMat(fullRaw)
        fullRaw.recycle()
        val stages = HncsPipeline.buildAdaptiveStages(
            HncsPipeline.percentileL(bgr, 0.5f), HncsPipeline.percentileL(bgr, 0.75f), hifi = true,
        )
        val out = HncsPipeline.apply(bgr, stages)
        val bmp = HncsPipeline.bgrMatToBitmap(out)
        saveOut(bmp, "verify_fullres_raw.jpg")
        bmp.recycle(); out.release(); bgr.release()

        val t1 = android.os.SystemClock.elapsedRealtime()
        val fullJpg = recentJpegUris(5).asSequence()
            .mapNotNull { HncsSource.decodeFull(context, it, HncsSource.Kind.RASTER) }
            .firstOrNull()
        val msJpg = android.os.SystemClock.elapsedRealtime() - t1
        assertNotNull("RASTER 全分辨率解码失败(多张尝试)", fullJpg)
        val longEdge = maxOf(fullJpg!!.width, fullJpg.height)
        assertTrue("RASTER 全分辨率超保护上限: $longEdge", longEdge <= 8192)
        log("6b decodeFull RASTER ${fullJpg.width}x${fullJpg.height} in ${msJpg}ms (cap 8192)")
        fullJpg.recycle()
    }

    // ---- 7. 误标格式的优雅失败 ----

    @Test
    fun t07_gracefulFailureOnMismatch() {
        openCv()
        val jpeg = recentJpegUris().firstOrNull() ?: return
        // JPEG 内容伪装成 .cr3:LibRaw open 必然拒绝 → 返回 null,不得崩溃
        val fake = java.io.File(context.cacheDir, "hncs_fake.cr3")
        context.contentResolver.openInputStream(jpeg)!!.use { ins ->
            fake.outputStream().use { ins.copyTo(it) }
        }
        val out = HncsRaw.decodeDngScaled(fake.absolutePath, 2400, IntArray(2))
        fake.delete()
        assertEquals(null, out)
        log("7 gracefulFailureOnMismatch ok (null returned, no crash)")
    }

    // ---- 8. 管线契约冒烟:RGBA 字节 ↔ BGR Mat 往返无损 ----

    @Test
    fun t08_rgbaRoundtrip() {
        openCv()
        val dims = IntArray(2)
        val uri = uriByName("hncs_verify.dng")!!
        val rgba = HncsSource.decodeScaled(context, uri, HncsSource.Kind.RAW, 600, dims)!!
        val bgr = HncsPipeline.rgbaBytesToBgrMat(rgba, dims[0], dims[1])
        val bmp = HncsPipeline.bgrMatToBitmap(bgr)
        val rgba2 = HncsPipeline.rgbaBitmapToBgrMat(bmp)
        // 往返(BGR8 → Bitmap → BGR)应逐位一致
        assertEquals(bgr.rows(), rgba2.rows())
        assertEquals(bgr.cols(), rgba2.cols())
        val a = ByteArray(dims[0] * dims[1] * 3); bgr.get(0, 0, a)
        val b = ByteArray(dims[0] * dims[1] * 3); rgba2.get(0, 0, b)
        assertTrue("BGR↔Bitmap 往返不一致", a.contentEquals(b))
        log("8 rgbaRoundtrip ok")
        bgr.release(); rgba2.release(); bmp.recycle()
    }

    // ---- 9. 场景统计基准代理图(B2,2026-11-06) ----

    /**
     * 三条契约:
     *  1. 长边 > 2400 → 代理长边收敛到 2400 且保持长宽比;
     *  2. 长边 ≤ 2400 → 不缩放(代理就是自身尺寸);
     *  3. 同一张图的两条统计入口(整图 percentileL / 代理 percentileLOfL)逐位相等
     *     —— 否则「预览与导出同源」这个前提就是假的。
     */
    @Test
    fun t09_canonicalProxyContract() {
        openCv()
        // 1. 缩小契约(合成图,不依赖现网样本,确定性)
        val big = Mat(3000, 4000, CvType.CV_8UC3, Scalar(140.0, 120.0, 100.0))
        val pl = HncsPipeline.canonicalProxyL(big)
        assertEquals("代理长边未收敛到 2400", 2400, maxOf(pl.cols(), pl.rows()))
        assertEquals("代理长边像素比错", 1800, pl.rows())   // 3000×2400/4000
        assertEquals("代理必须是单通道 L", 1, pl.channels())
        val p50Solid = HncsPipeline.percentileLOfL(pl, 0.5f)
        assertTrue("纯色图 L 百分位异常: $p50Solid", p50Solid in 1f..254f)
        log("9a canonicalProxy 4000x3000 -> ${pl.cols()}x${pl.rows()} p50L=$p50Solid")
        big.release(); pl.release()

        // 2/3. 不缩小 + 同源统计(现网 RAW 预览尺寸)
        val uri = uriByName("hncs_verify.dng")!!
        val dims = IntArray(2)
        val rgba = HncsSource.decodeScaled(context, uri, HncsSource.Kind.RAW, 2400, dims)!!
        val bgr = HncsPipeline.rgbaBytesToBgrMat(rgba, dims[0], dims[1])
        val tiny = HncsPipeline.canonicalProxyL(bgr)
        assertEquals("长边已 ≤2400 时不应缩放(宽)", dims[0], tiny.cols())
        assertEquals("长边已 ≤2400 时不应缩放(高)", dims[1], tiny.rows())
        val a50 = HncsPipeline.percentileL(bgr, 0.5f)
        val b50 = HncsPipeline.percentileLOfL(tiny, 0.5f)
        val a75 = HncsPipeline.percentileL(bgr, 0.75f)
        val b75 = HncsPipeline.percentileLOfL(tiny, 0.75f)
        assertEquals("整图与代理的 P50 不一致(统计入口分叉)", a50, b50, 0f)
        assertEquals("整图与代理的 P75 不一致(统计入口分叉)", a75, b75, 0f)
        log("9b canonicalProxy noop ${dims[0]}x${dims[1]} p50=$b50 p75=$b75 (与整图统计一致)")
        tiny.release(); bgr.release()
    }

    // ---- 10~12. Ultra HDR (JPEG_R) 保真与 RASTER De-ISP(2026-11-07 vc173) ----

    /**
     * 合成一张「偏暗 + 带 Gainmap」的 Ultra HDR 测试图。
     * 源 L≈30(HNCS 会提亮),Gainmap 恒 200(log2G 在 min/max 之间约 78%)。
     */
    private fun syntheticHdr(w: Int, h: Int, argb: Int, gmValue: Int = 200): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(argb)
        val gmSize = maxOf(16, minOf(w, h) / 8)
        val contents = Bitmap.createBitmap(gmSize, gmSize, Bitmap.Config.ALPHA_8)
        contents.copyPixelsFromBuffer(
            java.nio.ByteBuffer.wrap(ByteArray(gmSize * gmSize) { gmValue.toByte() }),
        )
        val gm = android.graphics.Gainmap(contents).apply {
            setRatioMin(1f, 1f, 1f)
            setRatioMax(4f, 4f, 4f)
            setGamma(1f, 1f, 1f)
            setEpsilonSdr(0f, 0f, 0f)
            setEpsilonHdr(0f, 0f, 0f)
            displayRatioForFullHdr = 4f
            minDisplayRatioForHdrTransition = 1f
        }
        bmp.gainmap = gm
        return bmp
    }

    /**
     * 全链路:管线调制 Gainmap → compress 写 JPEG_R → 重新解码校验。
     * 断言两条:①Gainmap 存活(不被 compress/解码吃掉);②SDR 被提亮后增益确实衰减。
     */
    @Test
    fun t10_ultraHdrGainmapRoundtrip() {
        openCv()
        val src = syntheticHdr(512, 512, android.graphics.Color.rgb(30, 30, 30))
        val gm = src.gainmap
        assertNotNull("合成图未挂上 Gainmap(平台 API 不可用?)", gm)

        val bgr = HncsPipeline.rgbaBitmapToBgrMat(src)
        // p50=30 → 暗场提亮触发;hifi 浮点链;RASTER 参数
        val stages = HncsPipeline.buildAdaptiveStages(30f, 30f, hifi = true, isRaster = true)
        val out = HncsPipeline.apply(bgr, stages, isRaster = true, gainmap = gm)
        val outBmp = HncsPipeline.bgrMatToBitmap(out)
        outBmp.setGainmap(gm!!)

        val f = java.io.File(context.getExternalFilesDir("hncs_verify"), "verify_ultrahdr_hncs.jpg")
        f.outputStream().use { outBmp.compress(Bitmap.CompressFormat.JPEG, 100, it) }
        val fileSize = f.length()
        val decoded = android.graphics.BitmapFactory.decodeFile(f.absolutePath)
        assertNotNull("JPEG_R 解码失败", decoded)
        val reGm = decoded!!.gainmap
        assertNotNull("落盘后 Gainmap 丢失(JPEG_R 未写出或解码未挂载)", reGm)

        val reContents = reGm!!.gainmapContents
        val buf = java.nio.ByteBuffer.allocate(reContents.byteCount)
        reContents.copyPixelsToBuffer(buf)
        val meanGm = buf.array().map { it.toInt() and 0xFF }.average()
        log("10 ultraHdrRoundtrip file=${fileSize}B decoded=${decoded.width}x${decoded.height} " +
            "gm=${reContents.width}x${reContents.height} meanGm=$meanGm (init=200)")
        // 源 SDR 被提亮 → 对数增益必须回落(200 → 实测 ~158)
        assertTrue("Gainmap 未被衰减(mean=$meanGm,初始 200)", meanGm < 195.0)
        assertTrue("Gainmap 衰减过头(mean=$meanGm)", meanGm > 100.0)
        bgr.release(); out.release(); decoded.recycle()
    }

    /**
     * 解码路径:HncsSource.decodeFull(RASTER)必须把 Gainmap 带出来。
     * 这条守住「EXIF 转正 / 缩放不掉 Gainmap」与「黑底合成跳过」两处改动。
     */
    @Test
    fun t11_rasterDecodeKeepsGainmap() {
        openCv()
        val src = syntheticHdr(800, 600, android.graphics.Color.rgb(60, 70, 80))
        val f = java.io.File(context.cacheDir, "hncs_hdr_src.jpg")
        f.outputStream().use { src.compress(Bitmap.CompressFormat.JPEG, 100, it) }
        val uri = Uri.fromFile(f)

        val full = HncsSource.decodeFull(context, uri, HncsSource.Kind.RASTER)
        assertNotNull("decodeFull 返回 null", full)
        assertEquals(800, full!!.width)
        assertEquals(600, full.height)
        log("11 rasterDecodeKeepsGainmap ${full.width}x${full.height} hasGainmap=${full.hasGainmap()}")
        assertTrue("解码路径丢了 Gainmap(黑底合成/缩放吃掉了)", full.hasGainmap())
        full.recycle(); f.delete()
    }

    /** De-ISP:RASTER 的提亮幅度与 CLAHE 阻尼必须严格小于 RAW(同 p50/p75)。 */
    @Test
    fun t12_deIspDamping() {
        val raw = HncsPipeline.buildAdaptiveStages(5f, 30f, hifi = true, isRaster = false)
            .filterIsInstance<HncsPipeline.Stage.FloatTone>().first()
        val ras = HncsPipeline.buildAdaptiveStages(5f, 30f, hifi = true, isRaster = true)
            .filterIsInstance<HncsPipeline.Stage.FloatTone>().first()
        log("12 deIsp raw(liftGamma=${raw.liftGamma}, clip=${raw.claheClip}) " +
            "ras(liftGamma=${ras.liftGamma}, clip=${ras.claheClip})")
        assertTrue("RASTER 提亮应更保守: ${ras.liftGamma} <= ${raw.liftGamma}",
            ras.liftGamma > raw.liftGamma)
        // 两者 t 都落在 0(t=0 → clip 无过渡),故比值就是纯阻尼系数 0.65
        assertEquals("CLAHE 阻尼系数不是 0.65", 0.65, ras.claheClip / raw.claheClip, 1e-6)
    }

    /**
     * 复刻 HncsViewerViewModel.save() 的真实顺序(最容易翻车的一段):
     * decodeFull → 取 Gainmap → 转 Mat → **recycle 主图** → 管线调制 → 挂回 →
     * MediaStore compress → inheritExif 重写 EXIF → 回读。
     *
     * 这条同时守两件事:
     *  1. 主图 recycle 后 Gainmap 内容位图仍可改写(两者是不同 Bitmap 实例);
     *  2. `ImageUtils.inheritExif` 的 `ExifInterface.saveAttributes()` 重写 JPEG 时
     *     没有截断 EOI 之后的 gainmap 副图、没有打乱 MPF 偏移 —— 这是 JPEG_R 导出
     *     最可能失败的一环,必须实测而不是"应该没问题"。
     */
    @Test
    fun t13_exportPathSimulationKeepsHdr() {
        openCv()
        val src = syntheticHdr(1024, 768, android.graphics.Color.rgb(35, 35, 35))
        val srcFile = java.io.File(context.cacheDir, "hncs_hdr_export_src.jpg")
        srcFile.outputStream().use { src.compress(Bitmap.CompressFormat.JPEG, 100, it) }
        val srcUri = Uri.fromFile(srcFile)

        val full = HncsSource.decodeFull(context, srcUri, HncsSource.Kind.RASTER)
            ?: throw AssertionError("decodeFull 失败")
        val srcGm = HncsGainmapHelper.gainmapOf(full)
        assertNotNull("源 JPEG_R 无 Gainmap(合成图未写出 HDR?)", srcGm)
        val gm = HncsGainmapHelper.ensureMutableContents(srcGm!!)

        val bgr = HncsPipeline.rgbaBitmapToBgrMat(full)
        full.recycle()   // ← 风险点:主图回收后 Gainmap 是否仍可锁像素
        val stages = HncsPipeline.buildAdaptiveStages(35f, 35f, hifi = true, isRaster = true)
        val out = HncsPipeline.apply(bgr, stages, isRaster = true, gainmap = gm)
        val final = HncsPipeline.bgrMatToBitmap(out)
        val attached = runCatching { final.setGainmap(gm) }.isSuccess

        val name = "galleryai_hncs_verify_${System.currentTimeMillis()}.jpg"
        val saved = com.galleryai.composition.util.ImageUtils.saveBitmap(
            context, final, name, Bitmap.CompressFormat.JPEG,
        )
        assertNotNull("MediaStore 写入失败", saved)
        assertTrue("compress 未写出 JPEG_R(setGainmap=$attached)", final.hasGainmap())

        val exifOk = com.galleryai.composition.util.ImageUtils.inheritExif(
            context, srcUri, saved!!, final.width, final.height,
        )
        val survived = context.contentResolver.openInputStream(saved)?.use { ins ->
            android.graphics.BitmapFactory.decodeStream(ins, null, android.graphics.BitmapFactory.Options())
                ?.hasGainmap() ?: false
        } ?: false
        log("13 exportPath attached=$attached exifRewrite=$exifOk survived=$survived")
        context.contentResolver.delete(saved, null, null)
        srcFile.delete()
        bgr.release(); out.release()
        assertTrue("EXIF 重写后 Gainmap 丢失(inheritExif=$exifOk)", survived)
    }

    /** Gainmap 内容位图的均值(0-255),用于量化「衰减了多少」。 */
    private fun gainmapMean(gm: android.graphics.Gainmap?): Double {
        if (gm == null) return -1.0
        val c = gm.gainmapContents
        val buf = java.nio.ByteBuffer.allocate(c.byteCount)
        c.copyPixelsToBuffer(buf)
        val a = buf.array()
        var sum = 0L
        for (b in a) sum += (b.toInt() and 0xFF)
        return sum.toDouble() / a.size
    }

    /**
     * 真实源片终局验证:在设备最近的 JPEG 里找一张**真 Ultra HDR**(相机 HDR 模式拍的
     * JPEG_R),走完整导出链路(管线调制 → MediaStore compress → EXIF 重写 → 回读)。
     *
     * 找不到就只记日志、不判失败 —— 设备相册里没有 HDR 样本不该算代码问题。
     */
    @Test
    fun t14_realUltraHdrCapture() {
        openCv()
        var hit: Uri? = null
        var full: Bitmap? = null
        for (u in recentJpegUris(12, cameraOnly = true)) {
            val b = runCatching {
                HncsSource.decodeFull(context, u, HncsSource.Kind.RASTER)
            }.getOrNull() ?: continue
            if (b.hasGainmap()) { hit = u; full = b; break } else b.recycle()
        }
        if (hit == null || full == null) {
            log("14 realUltraHdr: 最近 12 张 JPEG 无 Ultra HDR 源片,跳过(不算失败)")
            return
        }
        val gm = HncsGainmapHelper.gainmapOf(full)!!
        val before = gainmapMean(gm)
        val gmReady = HncsGainmapHelper.ensureMutableContents(gm)
        val w = full.width
        val h = full.height
        val bgr = HncsPipeline.rgbaBitmapToBgrMat(full)
        full.recycle()

        val proxyL = HncsPipeline.canonicalProxyL(bgr)
        val p50 = HncsPipeline.percentileLOfL(proxyL, 0.5f)
        val p75 = HncsPipeline.percentileLOfL(proxyL, 0.75f)
        proxyL.release()
        val stages = HncsPipeline.buildAdaptiveStages(p50, p75, hifi = true, isRaster = true)
        val t0 = android.os.SystemClock.elapsedRealtime()
        val out = HncsPipeline.apply(bgr, stages, isRaster = true, gainmap = gmReady)
        val ms = android.os.SystemClock.elapsedRealtime() - t0
        bgr.release()
        val after = gainmapMean(gmReady)
        val final = HncsPipeline.bgrMatToBitmap(out)
        out.release()
        final.setGainmap(gmReady)

        val name = "galleryai_hncs_real_${System.currentTimeMillis()}.jpg"
        val saved = com.galleryai.composition.util.ImageUtils.saveBitmap(
            context, final, name, Bitmap.CompressFormat.JPEG,
        )
        assertNotNull("MediaStore 写入失败", saved)
        com.galleryai.composition.util.ImageUtils.inheritExif(context, hit!!, saved!!, w, h)
        val survived = context.contentResolver.openInputStream(saved)?.use { ins ->
            android.graphics.BitmapFactory.decodeStream(ins, null, android.graphics.BitmapFactory.Options())
                ?.hasGainmap() ?: false
        } ?: false
        val sizeKb = runCatching {
            context.contentResolver.openInputStream(saved)?.use { it.readBytes().size / 1024 } ?: -1
        }.getOrDefault(-1)
        log("14 realUltraHdr ${w}x${h} p50=$p50 p75=$p75 pipeline=${ms}ms " +
            "gmMean $before -> $after survived=$survived out=${sizeKb}KB")
        context.contentResolver.delete(saved, null, null)
        assertTrue("真实 HDR 源片导出后 Gainmap 丢失", survived)
        // 衰减只应发生在被提亮的区域:源片高光多时均值可能几乎不变,故只要求不上升
        assertTrue("Gainmap 均值不该变大: $before -> $after", after <= before + 0.5)
    }

    /**
     * De-ISP 观感 A/B:同一张普通 JPEG,分别用 RAW 参数与 RASTER 参数跑一遍,
     * 两张成片写到 hncs_verify/ 供人工比对,并打印 P50/P75 位移量。
     *
     * 用途:方案二的四项阻尼是**经验值**,没有真机观感就无法判定松紧 —— 这条把
     * 判断依据(两张 JPG + 亮度统计)摆出来,而不是靠猜。
     */
    @Test
    fun t15_deIspVisualAb() {
        openCv()
        // 样本要挑**真正会触发阻尼**的:De-ISP 三项只在 lift(p50<35)或 CLAHE(p75<150)
        // 生效时才有差别。相册最近的 JPEG 多是白天片或截图(p75≥160 → t=1 → lift=1、
        // clip=0),A/B 必然"完全一样",得出假结论。
        // 所以先用 600px 缩略扫 25 张选出最暗的一张,再全分辨率出 A/B。
        var darkest: Uri? = null
        var darkestScore = Float.MAX_VALUE
        val dims = IntArray(2)
        for (u in recentJpegUris(25, cameraOnly = true)) {
            val rgba = runCatching {
                HncsSource.decodeScaled(context, u, HncsSource.Kind.RASTER, 600, dims)
            }.getOrNull() ?: continue
            val m = HncsPipeline.rgbaBytesToBgrMat(rgba, dims[0], dims[1])
            val l = HncsPipeline.canonicalProxyL(m)
            val a = HncsPipeline.percentileLOfL(l, 0.5f)
            val c = HncsPipeline.percentileLOfL(l, 0.75f)
            l.release(); m.release()
            // 判据用 p75:它同时决定 lift 之后的过渡位置与 CLAHE 是否启用
            if (c < darkestScore) { darkestScore = c; darkest = u }
        }
        val pick = darkest ?: run { log("15 deIspAb: 无可用 JPEG,跳过"); return }
        val full = runCatching {
            HncsSource.decodeFull(context, pick, HncsSource.Kind.RASTER)
        }.getOrNull() ?: run { log("15 deIspAb: 全分辨率解码失败,跳过"); return }
        val src = HncsPipeline.rgbaBitmapToBgrMat(full)
        full.recycle()
        val proxy = HncsPipeline.canonicalProxyL(src)
        val p50 = HncsPipeline.percentileLOfL(proxy, 0.5f)
        val p75 = HncsPipeline.percentileLOfL(proxy, 0.75f)
        proxy.release()

        val dir = context.getExternalFilesDir("hncs_verify")!!
        var line = "15 deIspAb src p50=$p50 p75=$p75"
        for (raster in listOf(false, true)) {
            val stages = HncsPipeline.buildAdaptiveStages(p50, p75, hifi = true, isRaster = raster)
            val out = HncsPipeline.apply(src.clone(), stages, isRaster = raster)
            val tag = if (raster) "raster" else "raw"
            val outP50 = HncsPipeline.percentileL(out, 0.5f)
            val outP75 = HncsPipeline.percentileL(out, 0.75f)
            val bmp = HncsPipeline.bgrMatToBitmap(out)
            java.io.File(dir, "verify_deisp_$tag.jpg").outputStream().use {
                bmp.compress(Bitmap.CompressFormat.JPEG, 95, it)
            }
            line += " | $tag:p50=$outP50,p75=$outP75"
            bmp.recycle(); out.release()
        }
        src.release()
        log(line)
    }

    // ---- 16~18. 零拷贝平面入口 / 8-bit 梯度微平滑(2026-11-07 vc174) ----

    /**
     * 按**原始字节**构造 ARGB_8888 位图(R,G,B,A 顺序,与 native 侧读法一致)。
     * 不走 Canvas/Paint,避免色彩管理偷偷改像素 —— 锚点测试需要精确的字节值。
     */
    private fun bitmapOfRawBytes(w: Int, h: Int, rgbAt: (Int, Int) -> IntArray): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val buf = java.nio.ByteBuffer.allocateDirect(w * h * 4)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = rgbAt(x, y)
                buf.put(c[0].toByte()); buf.put(c[1].toByte()); buf.put(c[2].toByte())
                buf.put((if (c.size > 3) c[3] else 255).toByte())
            }
        }
        buf.rewind()
        bmp.copyPixelsFromBuffer(buf)
        return bmp
    }

    /** 调 native 直转四平面(L / origL / a / b)。 */
    private fun nativePlanes(bmp: Bitmap): Array<Mat> {
        val w = bmp.width
        val h = bmp.height
        val m = Array(4) { Mat(h, w, CvType.CV_8UC1) }
        val ok = HncsRaw.nativeBitmapToLabPlanes(
            bitmap = bmp, isDisplayP3 = bmp.colorSpace?.isWideGamut == true,
            l8DataAddr = m[0].dataAddr(), l8Step = m[0].step1(0).toInt(),
            lOrig8DataAddr = m[1].dataAddr(), lOrig8Step = m[1].step1(0).toInt(),
            a8DataAddr = m[2].dataAddr(), a8Step = m[2].step1(0).toInt(),
            b8DataAddr = m[3].dataAddr(), b8Step = m[3].step1(0).toInt(),
        )
        assertTrue("nativeBitmapToLabPlanes 返回 false(位图非 RGBA_8888?)", ok)
        return m
    }

    /**
     * 零拷贝直转的三条判据:
     *  1. **纯色锚点**(解析解):sRGB/P3 各 8 个颜色,容差 ±1 —— 这是「矩阵/白点/传递
     *     函数有没有抄错」的唯一硬证据,噪声图对比会被互相抵消的误差掩盖;
     *  2. **与 OpenCV 同源**:随机色噪声图上 max|Δ| ≤ 2(浮点 vs 定点舍入);
     *  3. **P3 判别生效**:同一组字节换 P3 标签后 a/b 必须显著变化(否则
     *     `isDisplayP3` 参数等于没接)。
     */
    @Test
    fun t16_planesAnchorsAndCvtColorParity() {
        openCv()
        // 8 色块:白/黑/红/绿/蓝/中灰/暖棕/青
        val cols = arrayOf(
            intArrayOf(255, 255, 255), intArrayOf(0, 0, 0), intArrayOf(255, 0, 0),
            intArrayOf(0, 255, 0), intArrayOf(0, 0, 255), intArrayOf(128, 128, 128),
            intArrayOf(200, 150, 100), intArrayOf(0, 255, 255),
        )
        val names = arrayOf("white", "black", "red", "green", "blue", "gray128", "warm", "cyan")
        // 解析解(sRGB → XYZ(D65, 白点归一) → CIELAB,与 cvtColor 同源)
        val srgbRef = arrayOf(
            doubleArrayOf(255.0, 128.0, 128.0), doubleArrayOf(0.0, 128.0, 128.0),
            doubleArrayOf(135.76, 208.09, 195.20), doubleArrayOf(223.72, 41.82, 211.18),
            doubleArrayOf(82.35, 207.19, 20.14), doubleArrayOf(136.64, 128.0, 128.0),
            doubleArrayOf(167.69, 140.76, 161.56), doubleArrayOf(232.34, 79.91, 113.87),
        )
        val p3Ref = arrayOf(
            doubleArrayOf(255.0, 128.0, 127.98), doubleArrayOf(0.0, 128.0, 128.0),
            doubleArrayOf(140.16, 222.09, 222.77), doubleArrayOf(220.80, 12.72, 235.67),
            doubleArrayOf(86.28, 209.71, 16.70), doubleArrayOf(136.64, 128.0, 127.99),
            doubleArrayOf(168.32, 145.22, 166.84), doubleArrayOf(230.44, 63.18, 111.38),
        )
        val bmp = bitmapOfRawBytes(cols.size, 1) { x, _ ->
            cols[x]
        }
        val pl = nativePlanes(bmp)
        val lB = ByteArray(cols.size); pl[0].get(0, 0, lB)
        val aB = ByteArray(cols.size); pl[2].get(0, 0, aB)
        val bB = ByteArray(cols.size); pl[3].get(0, 0, bB)
        var worst = 0.0
        for (i in cols.indices) {
            val got = intArrayOf(lB[i].toInt() and 0xFF, aB[i].toInt() and 0xFF, bB[i].toInt() and 0xFF)
            for (k in 0..2) {
                val d = Math.abs(got[k] - srgbRef[i][k])
                if (d > worst) worst = d
                assertTrue(
                    "sRGB 锚点 ${names[i]}[$k] 偏差 $d(SDK 实得 ${got.joinToString(",")}," +
                        " 解析解 ${srgbRef[i].joinToString(",")})",
                    d <= 1.0,
                )
            }
        }
        log("16a sRGB anchors ok, max|Δ|=${"%.2f".format(worst)}")

        // P3:同一组字节(纯 R/G/B 在主色域里色度相同,只在 XYZ 上不同)
        bmp.setColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.DISPLAY_P3))
        val pl3 = nativePlanes(bmp)
        val l3 = ByteArray(cols.size); pl3[0].get(0, 0, l3)
        val a3 = ByteArray(cols.size); pl3[2].get(0, 0, a3)
        val b3 = ByteArray(cols.size); pl3[3].get(0, 0, b3)
        var worst3 = 0.0
        for (i in cols.indices) {
            val got = intArrayOf(l3[i].toInt() and 0xFF, a3[i].toInt() and 0xFF, b3[i].toInt() and 0xFF)
            for (k in 0..2) {
                val d = Math.abs(got[k] - p3Ref[i][k])
                if (d > worst3) worst3 = d
                assertTrue(
                    "P3 锚点 ${names[i]}[$k] 偏差 $d(SDK 实得 ${got.joinToString(",")}," +
                        " 解析解 ${p3Ref[i].joinToString(",")})",
                    d <= 1.0,
                )
            }
        }
        // P3 判别真的生效:纯红 a 从 ~208 抬到 ~222
        val aRedSrgb = aB[2].toInt() and 0xFF
        val aRedP3 = a3[2].toInt() and 0xFF
        assertTrue("isDisplayP3 未生效(纯红 a=$aRedSrgb → $aRedP3)", aRedP3 - aRedSrgb >= 8)
        log("16b P3 anchors ok, max|Δ|=${"%.2f".format(worst3)} aRed $aRedSrgb→$aRedP3")
        pl.forEach { it.release() }; pl3.forEach { it.release() }; bmp.recycle()

        // 2. 噪声图与 cvtColor 一致性
        val rnd = java.util.Random(20261107L)
        val noise = bitmapOfRawBytes(192, 128) { _, _ ->
            intArrayOf(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256))
        }
        val np = nativePlanes(noise)
        val bgr = HncsPipeline.rgbaBitmapToBgrMat(noise)
        val lab = Mat()
        Imgproc.cvtColor(bgr, lab, Imgproc.COLOR_BGR2Lab)
        val cv = ArrayList<Mat>()
        org.opencv.core.Core.split(lab, cv)
        val chName = arrayOf("L", "a", "b")
        // nativePlanes 的顺序是 [L, origL, a, b](origL 是管线用的原图 L 快照,不是独立平面)
        val planeIdx = intArrayOf(0, 2, 3)
        val maxd = IntArray(3)
        for (i in 0..2) {
            val n = (noise.width * noise.height)
            val x = ByteArray(n); np[planeIdx[i]].get(0, 0, x)
            val y = ByteArray(n); cv[i].get(0, 0, y)
            var argIdx = 0
            for (k in 0 until n) {
                val d = Math.abs((x[k].toInt() and 0xFF) - (y[k].toInt() and 0xFF))
                if (d > maxd[i]) { maxd[i] = d; argIdx = k }
            }
            val px = noise.getPixel(argIdx % noise.width, argIdx / noise.width)
            log(
                "16c plane${chName[i]} vs cvtColor max|Δ|=${maxd[i]} @(${argIdx % noise.width}," +
                    "${argIdx / noise.width}) native=${x[argIdx].toInt() and 0xFF} " +
                    "cvt=${y[argIdx].toInt() and 0xFF} rgb=" +
                    "${android.graphics.Color.red(px)},${android.graphics.Color.green(px)}," +
                    "${android.graphics.Color.blue(px)}",
            )
            assertTrue("平面 ${chName[i]} 与 cvtColor 偏差过大: ${maxd[i]}", maxd[i] <= 2)
        }
        // origL 是 ChromaComp 提亮比的基准,必须与 L 逐字节相同(否则 ratio 一开始就偏)
        val nAll = noise.width * noise.height
        val p0 = ByteArray(nAll); np[0].get(0, 0, p0)
        val p1 = ByteArray(nAll); np[1].get(0, 0, p1)
        assertTrue("origL 与 L 不一致(native 未同步写两张 L 平面)", p0.contentEquals(p1))
        np.forEach { it.release() }; cv.forEach { it.release() }
        lab.release(); bgr.release(); noise.recycle()
    }

    /**
     * `applyLabPlanes` 必须是 `apply` 的**纯重构**:喂同一组平面,输出逐字节一致。
     * (不拿 native 平面比 —— 那等于把 t16 的 ±1 舍入误差也算进"重构有无回归",
     * 会把两条独立的判据搅成一条。)
     */
    @Test
    fun t17_applyLabPlanesEqualsApply() {
        openCv()
        val rnd = java.util.Random(4242L)
        val bmp = bitmapOfRawBytes(160, 120) { x, y ->
            // 结构化 + 噪声:既有平坦区也有强边缘,避免纯噪声把某个分支永久掩盖
            if (x < 80) intArrayOf(40 + rnd.nextInt(8), 52, 70)
            else intArrayOf(200 - y / 2, 180 - y / 2, 160)
        }
        val bgr = HncsPipeline.rgbaBitmapToBgrMat(bmp)
        val p50 = HncsPipeline.percentileL(bgr, 0.5f)
        val p75 = HncsPipeline.percentileL(bgr, 0.75f)
        val stages = HncsPipeline.buildAdaptiveStages(p50, p75, hifi = true, isRaster = true)

        val o1 = HncsPipeline.apply(bgr.clone(), stages, isRaster = true)
        val lab = Mat()
        Imgproc.cvtColor(bgr, lab, Imgproc.COLOR_BGR2Lab)
        val ch = ArrayList<Mat>()
        org.opencv.core.Core.split(lab, ch)
        lab.release()
        val o2 = HncsPipeline.applyLabPlanes(
            ch[0].clone(), ch[1].clone(), ch[2].clone(), ch[0].clone(),
            stages, isRaster = true,
        )
        ch.forEach { it.release() }
        assertEquals("尺寸不一致", o1.rows(), o2.rows())
        val n = o1.rows() * o1.cols() * 3
        val a = ByteArray(n); o1.get(0, 0, a)
        val b = ByteArray(n); o2.get(0, 0, b)
        var diff = 0
        for (k in 0 until n) if (a[k] != b[k]) diff++
        assertTrue("applyLabPlanes 与 apply 不一致($diff/$n 字节,p50=$p50 p75=$p75)", diff == 0)
        log("17 applyLabPlanes == apply 逐字节一致 (stages=${stages.size}, p50=$p50 p75=$p75)")
        o1.release(); o2.release(); bgr.release(); bmp.recycle()

        // SatPre 走平面入口必须显式拒绝(该段语义在 BGR 域,静默忽略会算出错误颜色)
        val sp = runCatching {
            HncsPipeline.applyLabPlanes(
                Mat(8, 8, CvType.CV_8UC1, Scalar(120.0)), Mat(8, 8, CvType.CV_8UC1, Scalar(128.0)),
                Mat(8, 8, CvType.CV_8UC1, Scalar(128.0)), Mat(8, 8, CvType.CV_8UC1, Scalar(120.0)),
                listOf(HncsPipeline.Stage.SatPre(0.8)), isRaster = true,
            )
        }
        assertTrue("applyLabPlanes 未拒绝 SatPre", sp.isFailure)
        log("17b SatPre 已被平面入口拒绝: ${sp.exceptionOrNull()?.message?.take(60)}")
    }

    /**
     * `smoothFlat` 的效果与安全边界(只**量**,不改判据):
     *
     * 合成图左半是做渐变的"天空"(每 4 列才升 1 级 → 典型 8bit 断层),
     * 右半是一条 50 级硬边。分别以 smoothFlat on/off 跑同一 Stage.FloatTone:
     *  - 硬边处必须原样保留(不能被抹成渐变) —— 这是唯一的硬断言;
     *  - 平坦区的电平跳变密度 / 不同电平数是**观测项**,用于判断这点平滑值不值得留。
     */
    @Test
    fun t18_smoothFlatEffectAndEdgeSafety() {
        openCv()
        val w = 320
        val h = 32
        // 左 200 列:60 → 110 的 1/4 级渐变(断层);右 120 列:恒 160(硬边 = 50 级)
        val bmp = bitmapOfRawBytes(w, h) { x, _ ->
            val v = if (x < 200) 60 + x / 4 else 160
            intArrayOf(v, v, v)
        }
        val bgr = HncsPipeline.rgbaBitmapToBgrMat(bmp)
        fun runWith(smooth: Boolean): Mat {
            val st = listOf(HncsPipeline.Stage.FloatTone(1.0, 0.0, smoothFlat = smooth))
            return HncsPipeline.apply(bgr.clone(), st, isRaster = true)
        }
        val off = runWith(false)
        val on = runWith(true)
        val sync = runWith(true)
        val n = w * h * 3
        val bo = ByteArray(n); off.get(0, 0, bo)
        val bn = ByteArray(n); on.get(0, 0, bn)
        val bs = ByteArray(n); sync.get(0, 0, bs)
        assertTrue("smoothFlat 不确定(两次输出不同)", bn.contentEquals(bs))

        // 转回 L 便于统计:直接取 B 通道即可(输入是灰图,B=G=R)
        fun bAt(buf: ByteArray, x: Int, y: Int) = buf[(y * w + x) * 3].toInt() and 0xFF
        // 平坦区(x 10..190):电平跳变密度 + 不同电平数
        fun stats(buf: ByteArray): Triple<Int, Int, Int> {
            var trans = 0
            var flat = 0
            val set = HashSet<Int>()
            for (y in 0 until h) for (x in 11 until 190) {
                val d = Math.abs(bAt(buf, x, y) - bAt(buf, x - 1, y))
                if (d > 0) trans++ else flat++
                set.add(bAt(buf, x, y))
            }
            return Triple(trans, flat, set.size)
        }
        val (tOff, fOff, lOff) = stats(bo)
        val (tOn, fOn, lOn) = stats(bn)
        log(
            "18a 平坦区 跳变数 off=$tOff/on=$tOn 恒值对 off=$fOff/on=$fOn " +
                "电平数 off=$lOff/on=$lOn",
        )
        // 硬边(x=200):相邻列最大跳变必须完整保留
        var edgeOff = 0
        var edgeOn = 0
        for (y in 0 until h) {
            edgeOff = maxOf(edgeOff, Math.abs(bAt(bo, 200, y) - bAt(bo, 199, y)))
            edgeOn = maxOf(edgeOn, Math.abs(bAt(bn, 200, y) - bAt(bn, 199, y)))
        }
        log("18b 硬边跳变 off=$edgeOff on=$edgeOn (输入 50)")
        assertTrue("平滑抹平了硬边: off=$edgeOff on=$edgeOn", edgeOff >= 25 && edgeOn >= 25)
        // 边缘附近不许出现光晕(距边 3 列处应与 off 一致)
        var halo = 0
        for (y in 0 until h) for (x in listOf(196, 197, 203, 204)) {
            halo = maxOf(halo, Math.abs(bAt(bo, x, y) - bAt(bn, x, y)))
        }
        log("18c 边缘外 3~4 列最大差=$halo")
        assertTrue("边缘外出现光晕(差值 $halo)", halo <= 2)
        off.release(); on.release(); sync.release(); bgr.release(); bmp.recycle()
    }

    // ---- 19~20. 零拷贝入口的峰值内存 A/B(必须分两次 instrument 各跑一口) ----

    /** 进程峰值 RSS(VmHWM):单次 instrument 跑一条路径,才有可比性。 */
    private fun vmHwmKb(): Int {
        return try {
            java.io.File("/proc/self/status").readLines()
                .firstOrNull { it.startsWith("VmHWM:") }
                ?.let { it.replace(Regex("[^0-9]"), "").toInt() } ?: -1
        } catch (t: Throwable) {
            -1
        }
    }

    /** 与 t15 同源选片:25 张相机原片里 p75 最小的一张(最暗、最会触发 De-ISP)。 */
    private fun darkestCameraJpeg(): Uri? {
        var pick: Uri? = null
        var best = Float.MAX_VALUE
        val dims = IntArray(2)
        for (u in recentJpegUris(25, cameraOnly = true)) {
            val rgba = runCatching {
                HncsSource.decodeScaled(context, u, HncsSource.Kind.RASTER, 600, dims)
            }.getOrNull() ?: continue
            val m = HncsPipeline.rgbaBytesToBgrMat(rgba, dims[0], dims[1])
            val l = HncsPipeline.canonicalProxyL(m)
            val c = HncsPipeline.percentileLOfL(l, 0.75f)
            l.release(); m.release()
            if (c < best) { best = c; pick = u }
        }
        return pick
    }

    /** 老路径:decodeFull → RGBA Mat → BGR Mat → BGR2Lab → split → 管线。 */
    @Test
    fun t19_peakRssOldPath() {
        openCv()
        val uri = darkestCameraJpeg() ?: run { log("19 无相机 JPEG,跳过"); return }
        val t0 = android.os.SystemClock.elapsedRealtime()
        val bmp = HncsSource.decodeFull(context, uri, HncsSource.Kind.RASTER)
            ?: run { log("19 解码失败,跳过"); return }
        val tDec = android.os.SystemClock.elapsedRealtime() - t0
        val t1 = android.os.SystemClock.elapsedRealtime()
        val bgr = HncsPipeline.rgbaBitmapToBgrMat(bmp)
        bmp.recycle()
        val tCvt = android.os.SystemClock.elapsedRealtime() - t1
        val p50 = HncsPipeline.percentileL(bgr, 0.5f)
        val p75 = HncsPipeline.percentileL(bgr, 0.75f)
        val stages = HncsPipeline.buildAdaptiveStages(p50, p75, hifi = true, isRaster = true)
        val t2 = android.os.SystemClock.elapsedRealtime()
        val out = HncsPipeline.apply(bgr, stages, isRaster = true)
        val tPipe = android.os.SystemClock.elapsedRealtime() - t2
        val o50 = HncsPipeline.percentileL(out, 0.5f)
        val o75 = HncsPipeline.percentileL(out, 0.75f)
        out.release()
        log(
            "19 OLD dims=${bgr.cols()}x${bgr.rows()} decode=${tDec}ms cvt=${tCvt}ms " +
                "pipe=${tPipe}ms p50=$p50 p75=$p75 -> $o50/$o75 VmHWM=${vmHwmKb()}kB",
        )
    }

    /** 新路径:decodeFullToPlanes(native 直锁像素)→ applyLabPlanes。 */
    @Test
    fun t20_peakRssNewPath() {
        openCv()
        val uri = darkestCameraJpeg() ?: run { log("20 无相机 JPEG,跳过"); return }
        val t0 = android.os.SystemClock.elapsedRealtime()
        val pl = HncsSource.decodeFullToPlanes(context, uri)
            ?: run { log("20 零拷贝解码失败,跳过"); return }
        val tDec = android.os.SystemClock.elapsedRealtime() - t0
        val t1 = android.os.SystemClock.elapsedRealtime()
        val proxy = HncsPipeline.canonicalProxyLOfL(pl.l8)
        val p50 = HncsPipeline.percentileLOfL(proxy, 0.5f)
        val p75 = HncsPipeline.percentileLOfL(proxy, 0.75f)
        proxy.release()
        val stages = HncsPipeline.buildAdaptiveStages(p50, p75, hifi = true, isRaster = true)
        val tStat = android.os.SystemClock.elapsedRealtime() - t1
        val t2 = android.os.SystemClock.elapsedRealtime()
        val out = HncsPipeline.applyLabPlanes(
            pl.l8, pl.a8, pl.b8, pl.origL8, stages, isRaster = true, gainmap = pl.gainmap,
        )
        val tPipe = android.os.SystemClock.elapsedRealtime() - t2
        val o50 = HncsPipeline.percentileL(out, 0.5f)
        val o75 = HncsPipeline.percentileL(out, 0.75f)
        out.release()
        log(
            "20 NEW dims=${pl.width}x${pl.height} decode+planes=${tDec}ms stat=${tStat}ms " +
                "pipe=${tPipe}ms p50=$p50 p75=$p75 -> $o50/$o75 p3=${pl.isDisplayP3} " +
                "gm=${pl.gainmap != null} VmHWM=${vmHwmKb()}kB",
        )
    }

    /**
     * 新入口的**端到端**验收(等价 ViewModel 入口 A 的链路):
     * `decodeFullToPlanes → 平面统计 → applyLabPlanes(含 Gainmap 衰减) → Bitmap →
     *  挂 Gainmap → JPEG 落盘 → 解码回读`。
     *
     * 断言:①Gainmap 存活;②被提亮的 SDR 增益确实衰减;③输出尺寸与源一致。
     * 这条与 t13(老入口)并列 —— 两条入口都必须自己证明能出 Ultra HDR。
     */
    @Test
    fun t21_newPathExportRoundtrip() {
        openCv()
        val uri = darkestCameraJpeg() ?: run { log("21 无相机 JPEG,跳过"); return }
        val pl = HncsSource.decodeFullToPlanes(context, uri)
            ?: run { log("21 零拷贝解码失败,跳过"); return }
        val srcW = pl.width
        val srcH = pl.height
        val proxy = HncsPipeline.canonicalProxyLOfL(pl.l8)
        val p50 = HncsPipeline.percentileLOfL(proxy, 0.5f)
        val p75 = HncsPipeline.percentileLOfL(proxy, 0.75f)
        proxy.release()
        val gm = pl.gainmap
        val gmBefore = gainmapMean(gm)
        val stages = HncsPipeline.buildAdaptiveStages(p50, p75, hifi = true, isRaster = true)
        val out = HncsPipeline.applyLabPlanes(
            pl.l8, pl.a8, pl.b8, pl.origL8, stages, isRaster = true, gainmap = gm,
        )
        val gmAfter = gainmapMean(gm)
        val bmp = HncsPipeline.bgrMatToBitmap(out)
        out.release()
        assertEquals("输出尺寸与源不一致", srcW, bmp.width)
        assertEquals("输出尺寸与源不一致", srcH, bmp.height)

        val f = java.io.File(context.getExternalFilesDir("hncs_verify"), "verify_newpath_hdr.jpg")
        if (gm != null) bmp.setGainmap(gm)
        bmp.compress(Bitmap.CompressFormat.JPEG, 98, f.outputStream())
        bmp.recycle()
        val decoded = android.graphics.BitmapFactory.decodeFile(f.absolutePath)
            ?: throw AssertionError("落盘回读失败")
        val reGm = decoded.gainmap
        val survived = reGm != null
        log(
            "21 newPathExport ${srcW}x${srcH} size=${f.length() / 1024}KB p3=${pl.isDisplayP3} " +
                "gmBefore=$gmBefore gmAfter=$gmAfter survived=$survived",
        )
        assertTrue("落盘后 Gainmap 丢失(gmBefore=$gmBefore)", survived)
        if (gmBefore > 0.0) {
            assertTrue(
                "Gainmap 未被衰减(before=$gmBefore after=$gmAfter)",
                gmAfter >= 0.0 && gmAfter < gmBefore,
            )
        }
        decoded.recycle()
    }

    /**
     * 两项**量化**收尾(不算断言,只出数):
     *
     * 1. `smoothFlat` 在真实 12.6MP 照片上的代价与收益 —— 决定这个开关值不值得默认开;
     * 2. Display P3 源片输出到 sRGB 时的**色域裁切比例** —— 这是「P3 正确读入但输出仍
     *    sRGB」这条限制的真实规模,而不是一句"可能裁切"。
     */
    @Test
    fun t22_smoothFlatCostAndP3ClipRatio() {
        openCv()
        val uri = darkestCameraJpeg() ?: run { log("22 无相机 JPEG,跳过"); return }
        // ---- 1. smoothFlat 代价/收益(全分辨率,同一张图两次管线) ----
        val pl = HncsSource.decodeFullToPlanes(context, uri)
            ?: run { log("22 零拷贝解码失败,跳过"); return }
        val proxy = HncsPipeline.canonicalProxyLOfL(pl.l8)
        val p50 = HncsPipeline.percentileLOfL(proxy, 0.5f)
        val p75 = HncsPipeline.percentileLOfL(proxy, 0.75f)
        proxy.release()
        fun run(smooth: Boolean): Pair<Mat, Long> {
            val st = HncsPipeline.buildAdaptiveStages(p50, p75, hifi = true, isRaster = true)
                .map { s ->
                    if (s is HncsPipeline.Stage.FloatTone) {
                        HncsPipeline.Stage.FloatTone(
                            liftGamma = s.liftGamma, claheClip = s.claheClip,
                            gammaTable = s.gammaTable, curveTable = s.curveTable,
                            tile = s.tile, bins = s.bins, dither = s.dither,
                            smoothFlat = smooth,
                        )
                    } else s
                }
            val t = android.os.SystemClock.elapsedRealtime()
            val out = HncsPipeline.applyLabPlanes(
                pl.l8.clone(), pl.a8.clone(), pl.b8.clone(), pl.origL8.clone(), st, isRaster = true,
            )
            return out to (android.os.SystemClock.elapsedRealtime() - t)
        }
        val (off, tOff) = run(false)
        val (on, tOn) = run(true)
        val n = off.rows() * off.cols() * 3
        val a = ByteArray(n); off.get(0, 0, a)
        val b = ByteArray(n); on.get(0, 0, b)
        var changed = 0
        var sumAbs = 0L
        var maxAbs = 0
        for (k in 0 until n) {
            val d = Math.abs((a[k].toInt() and 0xFF) - (b[k].toInt() and 0xFF))
            if (d != 0) changed++
            sumAbs += d
            if (d > maxAbs) maxAbs = d
        }
        log(
            "22a smoothFlat off=${tOff}ms on=${tOn}ms "+"Δ=${tOn - tOff}ms " +
                "改动像素=${"%.1f".format(changed * 100.0 / n)}% 平均差=${"%.3f".format(sumAbs.toDouble() / n)} " +
                "max=$maxAbs (n=$n)",
        )
        off.release(); on.release()
        pl.release()

        // ---- 2. P3 源片里到底有多少像素超出 sRGB ----
        val dims = IntArray(2)
        val rgba = HncsSource.decodeScaled(context, uri, HncsSource.Kind.RASTER, 600, dims) ?: run {
            log("22 P3 缩略解码失败,跳过第二项"); return
        }
        // 只对真是 P3 的图有意义:重解一次拿 colorSpace
        val small = HncsSource.decodeFullToPlanes(context, uri)
        val isP3 = small?.isDisplayP3 ?: false
        small?.release()
        if (!isP3) {
            log("22b 该样本非 P3,跳过裁切统计")
            return
        }
        // P3(同一 sRGB 传递函数)→ 线性 → XYZ → sRGB 线性;任一通道 <0 或 >1 即出界
        val A = arrayOf(
            floatArrayOf(1.2247553f, -0.2249063f, -0.0000007f),
            floatArrayOf(-0.0420572f, 1.0420695f, 0.0000004f),
            floatArrayOf(-0.0196442f, -0.0786608f, 1.0986263f),
        )
        fun lin(v: Int): Float {
            val x = v / 255f
            return if (x <= 0.04045f) x / 12.92f else Math.pow(((x + 0.055) / 1.055).toDouble(), 2.4).toFloat()
        }
        var outCnt = 0
        var tot = 0
        var sumExc = 0.0
        for (k in 0 until dims[0] * dims[1]) {
            val r = lin(rgba[k * 4].toInt() and 0xFF)
            val g = lin(rgba[k * 4 + 1].toInt() and 0xFF)
            val bl = lin(rgba[k * 4 + 2].toInt() and 0xFF)
            var worst = 0.0f
            for (i in 0..2) {
                val s = A[i][0] * r + A[i][1] * g + A[i][2] * bl
                if (s < 0f) worst = maxOf(worst, -s)
                if (s > 1f) worst = maxOf(worst, s - 1f)
            }
            tot++
            if (worst > 0.002f) { outCnt++; sumExc += worst }
        }
        log(
            "22b P3 出界像素 ${"%.2f".format(outCnt * 100.0 / tot)}% " +
                "($outCnt/$tot, 阈值 0.002 线性) 平均越界量=" +
                "${"%.4f".format(if (outCnt > 0) sumExc / outCnt else 0.0)}",
        )
    }

}
