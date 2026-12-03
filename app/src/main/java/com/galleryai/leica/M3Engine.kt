package com.galleryai.leica

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.pow

/**
 * 徕卡一瞬 M3 离线处理引擎（gallery 链路）。
 *
 * 原理（phoenix_reverse/m3_processor，逆向小米相册编辑器 M3RenderProcess 合同）：
 * 输入 full-range BT.601 灰度字节流（libyuv ARGBToJ400 语义），dlopen 小米官方
 * liblegendrefine.so → LegendRefineInit/Process/Deinit（内含 Monopan 颗粒 SDK），
 * 输出同尺寸灰度字节流——影调重塑 + M3 胶片颗粒一次完成。GPU/OpenCL 加速，
 * 真机实测 12MP ≈ 0.2s、50MP 级也在秒级。
 *
 * 执行形态：gallery_m3_device（ARM64 PIE，静态 libstdc++）以 jniLibs 形态打包
 * （改名 libgallery_m3_device.so，AGP useLegacyPackaging=true 提取到
 * nativeLibraryDir）——targetSdk 29+ 禁止 exec 数据目录文件，nativeLibraryDir
 * 是系统挂载的只读目录、允许 exec。依赖 so（liblegendrefine/libmialgo_monopan/
 * libdmabufheap/libc++_shared）同目录，经 LD_LIBRARY_PATH 解析。
 * m3_init_config.bin（208B，原 JNI nativeInitM3("") 捕获）在 assets/m3-runtime。
 */
object M3Engine {

    private const val ASSETS_DIR = "m3-runtime"
    private const val CONFIG_NAME = "m3_init_config.bin"
    private const val VERSION = "1"

    /** 长边上限：50MP decode 峰值内存失控（largeHeap 也悬），4096 = 12.6MP。 */
    const val LONG_EDGE = 4096

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "M3Process").apply { priority = Thread.NORM_PRIORITY - 1 }
    }

    /** assets → filesDir 只装 config（so 走 jniLibs，无需释放）。幂等 + 版本戳。 */
    fun ensureConfig(context: Context): File {
        val dir = File(context.filesDir, ASSETS_DIR)
        val stamp = File(dir, ".version")
        if (stamp.exists() && stamp.readText() == VERSION) return dir
        dir.deleteRecursively()
        dir.mkdirs()
        context.assets.open("$ASSETS_DIR/$CONFIG_NAME").use { input ->
            File(dir, CONFIG_NAME).outputStream().use { input.copyTo(it) }
        }
        stamp.writeText(VERSION)
        return dir
    }

    fun <T> runOnProcess(block: () -> T) = executor.submit(block)

    /**
     * RGB Bitmap → M3 黑白 Bitmap（同尺寸）。
     * 灰度公式 = libyuv ARGBToJ400（full-range BT.601）：y=(R*77+G*150+B*29+128)>>8。
     * [ev] 手动曝光（EV，确认页拖动设定）：在**线性光域**乘 2^ev 后回到 sRGB
     * （256 项 LUT，物理正确的曝光语义；gamma 域直接乘会把暗部抬得过猛）。
     * throws IllegalStateException：执行器失败（含 native stderr）。
     */
    fun process(src: Bitmap, context: Context, ev: Float = 0f): Bitmap {
        val dir = ensureConfig(context)
        val nativeDir = context.applicationInfo.nativeLibraryDir
        val runner = File(nativeDir, "libgallery_m3_device.so")
        val lib = File(nativeDir, "liblegendrefine.so")
        require(runner.exists() && lib.exists()) {
            "M3 runtime missing in $nativeDir (useLegacyPackaging?)"
        }
        val w = src.width
        val h = src.height
        // 1) decode → 灰度 y（ev≠0 时经 linear 域曝光 LUT）
        val lut = exposureLut(ev)
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        val yBuf = ByteArray(w * h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val y = (Color.red(p) * 77 + Color.green(p) * 150 + Color.blue(p) * 29 + 128) shr 8
            yBuf[i] = (if (lut != null) lut[y] else y).toByte()
        }
        // 2) 工作文件
        val work = File(dir, "work").apply { mkdirs() }
        val inY = File(work, "input.y")
        val outY = File(work, "output.y")
        inY.writeBytes(yBuf)
        outY.delete()
        // 3) exec gallery_m3_device
        val pb = ProcessBuilder(
            runner.absolutePath,
            lib.absolutePath,
            File(dir, CONFIG_NAME).absolutePath,
            inY.absolutePath, outY.absolutePath,
            w.toString(), h.toString(),
        )
        pb.environment()["LD_LIBRARY_PATH"] = "$nativeDir:/system/lib64:/vendor/lib64"
        pb.redirectErrorStream(true)
        val proc = pb.start()
        val output = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        if (code != 0 || !outY.exists() || outY.length() != (w * h).toLong()) {
            throw IllegalStateException("gallery_m3_device exit=$code: ${output.take(400)}")
        }
        // 4) 灰度 → Bitmap
        val out = outY.readBytes()
        val row = IntArray(w)
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (yy in 0 until h) {
            val base = yy * w
            for (x in 0 until w) {
                val g = out[base + x].toInt() and 0xFF
                row[x] = Color.rgb(g, g, g)
            }
            result.setPixels(row, 0, w, 0, yy, w, 1)
        }
        work.deleteRecursively()
        return result
    }

    /**
     * 线性光域曝光 LUT：sRGB 解码 → 乘 2^ev → sRGB 编码（256 项）。
     * ev=0 返回 null（直通路径，省一次查表）。
     */
    private fun exposureLut(ev: Float): IntArray? {
        if (ev == 0f) return null
        val gain = 2.0.pow(ev.toDouble())
        return IntArray(256) { i ->
            val s = i / 255.0
            val l = if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
            val lg = (l * gain).coerceIn(0.0, 1.0)
            val out = if (lg <= 0.0031308) lg * 12.92 else 1.055 * lg.pow(1.0 / 2.4) - 0.055
            (out * 255.0 + 0.5).toInt().coerceIn(0, 255)
        }
    }
}
