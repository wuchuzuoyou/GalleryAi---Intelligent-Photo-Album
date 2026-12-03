package com.galleryai.leica

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galleryai.data.MediaType
import com.galleryai.ui.components.ViewfinderMark
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 命中来源——决定 UI 能说多少话（老格式没有底图，也就没有"干净底图"可宣告）。 */
enum class LeicaTagSource {
    NONE,

    /** XMP(MiContainer) 里出现 `MiItem:name="Legend.*"` 条目。当前唯一可靠锚点。 */
    XMP_ITEM,

    /** 只有 EXIF 0x88B0=2（模块改写版），XMP 目录缺失/被剥离。无底图。 */
    EXIF_ESSENTIAL,

    /**
     * 旧版工具导出的成片（`Pictures/LeicaMoment/LEICA_YYYYMMDD_HHMMSS.jpg`）。
     * 这类文件**没有任何小米标记**（2026-11-08 实测：只有 Google Ultra HDR 容器 XMP），
     * 只能靠命名/落盘目录认定；同样没有干净底图。
     */
    LEGACY_EXPORT,
}

/**
 * 旧版导出的认定规则（零 IO，纯字符串）。
 *
 * 依据真机样本 `Pictures/LeicaMoment/LEICA_20260913_000548.jpg`：
 * - 落盘目录固定 `Pictures/LeicaMoment/`（MediaStore `bucket_display_name="LeicaMoment"`）
 * - 文件名固定 `LEICA_` + `yyyyMMdd` + `_` + `HHmmss`
 *
 * 这类成片没有 MiContainer / 没有 0x88B0，靠内容永远认不出来——这正是
 * "老版本照片在 App 里既没有徽标也没有 M3 入口"的原因。
 */
object LeicaLegacyNaming {

    private val NAME = Regex("""^LEICA_\d{8}_\d{6}\.(jpe?g)$""", RegexOption.IGNORE_CASE)

    private val JPEG = Regex(""".*\.(jpe?g)$""", RegexOption.IGNORE_CASE)

    fun isLegacyExport(displayName: String, bucketName: String?): Boolean {
        if (!JPEG.matches(displayName)) return false
        if (bucketName != null && bucketName.equals("LeicaMoment", ignoreCase = true)) return true
        return NAME.matches(displayName)
    }
}

/**
 * 徕卡一瞬的识别结果。**老版本兼容的关键是这里带上了"底图在哪"**：
 * 只有知道底图存在，M3 才能吃干净底图而不是拿已成片再显影一次。
 *
 * @param itemName 命中的条目名（`Legend.MONOPAN` / 未来的改名变体）
 * @param hasCleanBase 尾部是否真的挂着干净底图
 * @param baseBytes 底图字节数（XMP `MiItem:length`）
 * @param baseOffsetFromEof 底图起点距文件尾的距离（XMP `MiItem:Offset`，`OffsetType="EOF"`）
 */
data class LeicaMomentInfo(
    val detected: Boolean = false,
    val source: LeicaTagSource = LeicaTagSource.NONE,
    val itemName: String? = null,
    val hasCleanBase: Boolean = false,
    val baseBytes: Long = 0L,
    val baseOffsetFromEof: Long = 0L,
    val baseWidth: Int = 0,
    val baseHeight: Int = 0,
) {
    companion object {
        val NONE = LeicaMomentInfo()
    }
}

/**
 * 徕卡一瞬（小米相机 mode 256 / Legendary，M3 = Monopan 50 黑白胶片）判定。
 *
 * 机制（2026-10-01 逆向实证，见 phoenix_reverse/徕卡一瞬识别机制分析.md）：
 * 判定 ≠ 读图，而是"拍摄端打标 + 文件端留标"。落盘时相机把标记写进照片：
 * - EXIF 私有 tag 0x88B0（模块改写版写 2，相机原生写 0——**0 不是判据**，
 *   2026-11-08 实测普通照片同样带 0x88B0=0，只有 =2 才有意义）
 * - XMP MiContainer 容器里的 `Legend.*` 条目（干净底图指针）
 *
 * **2026-11-08 老版本兼容改造**：
 * 1. 条目名由精确匹配 `Legend.MONOPAN` 放宽为前缀 `Legend.` —— 小米改过命名
 *    （文档已预警"可能改 Legend.MONOPAN 的命名/容器版本"），精确匹配会静默漏认；
 * 2. 追加 EXIF 0x88B0=2 兜底 —— 覆盖"模块改写但 XMP 目录被剥离"的照片；
 * 3. 解析条目属性（length / Offset / UseMainImage / width / height）——
 *    从此能区分"带干净底图"与 `UseMainImage="1"` 的**无底图变体**，
 *    M3 才不会对老照片二次显影（见 [LeicaBaseExtractor]）。
 *
 * 判定实现：字节级扫描 JPEG 头部（APP1/XMP 全部落在文件前部，实测 ≤26KB），
 * 全部在已读入的内存块里做，不额外 IO；不做 TIFF/IFD 遍历（0x88B0 用 12 字节
 * 条目特征串直接匹配，避开顺序解析器被 0xA005 前向指针中断的坑）。
 */
object LeicaMomentInspector {

    /** `MiItem:name="Legend.` —— 前缀匹配，后面接具体条目名。 */
    private val LEGEND_ITEM_MARK = "MiItem:name=\"Legend.".toByteArray(Charsets.ISO_8859_1)

    /** EXIF 0x88B0 = 2（type BYTE, count 1）的大端 / 小端条目字节形态。 */
    private val ESSENTIAL_BE = byteArrayOf(
        0x88.toByte(), 0xB0.toByte(), 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x02,
    )
    private val ESSENTIAL_LE = byteArrayOf(
        0xB0.toByte(), 0x88.toByte(), 0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00,
    )

    /**
     * 纯函数：从文件头字节块判定。便于单测覆盖各种变体（无 IO、无 Context）。
     */
    fun inspect(head: ByteArray, len: Int): LeicaMomentInfo {
        val itemAt = indexOf(head, len, LEGEND_ITEM_MARK)
        if (itemAt >= 0) {
            val nameStart = itemAt + LEGEND_ITEM_MARK.size
            var nameEnd = nameStart
            while (nameEnd < len && head[nameEnd] != '"'.code.toByte()) nameEnd++
            val suffix = String(head, nameStart, nameEnd - nameStart, Charsets.ISO_8859_1)
            // 条目标签在命中点附近：往前最多 400 字节找 `<...:Item`，往后 1.2KB 找 `/>`
            val segStart = maxOf(0, itemAt - 400)
            val segEnd = minOf(len, itemAt + 1200)
            val seg = String(head, segStart, segEnd - segStart, Charsets.ISO_8859_1).lowercase()
            val length = numAttr(seg, "length") ?: 0L
            val offset = numAttr(seg, "offset") ?: 0L
            val useMain = numAttr(seg, "usemainimage") ?: 0L
            // UseMainImage="1" = 明确声明"用主图"，length 通常为 0：无底图变体
            val hasBase = length > 0L && useMain != 1L
            return LeicaMomentInfo(
                detected = true,
                source = LeicaTagSource.XMP_ITEM,
                itemName = "Legend.$suffix",
                hasCleanBase = hasBase,
                baseBytes = if (hasBase) length else 0L,
                // Offset 缺省时退化为"长度即距尾距离"（小米写的就是这个约定）
                baseOffsetFromEof = if (hasBase) (if (offset > 0L) offset else length) else 0L,
                baseWidth = (numAttr(seg, "width") ?: 0L).toInt(),
                baseHeight = (numAttr(seg, "height") ?: 0L).toInt(),
            )
        }
        if (indexOf(head, len, ESSENTIAL_BE) >= 0 || indexOf(head, len, ESSENTIAL_LE) >= 0) {
            return LeicaMomentInfo(
                detected = true,
                source = LeicaTagSource.EXIF_ESSENTIAL,
                itemName = null,
                hasCleanBase = false,
            )
        }
        return LeicaMomentInfo.NONE
    }

    /**
     * 读 `:key="123"` 形式的数值属性。用 `:key=` 作前缀是为了不误吃
     * `MiItem:SHA_length=`（前一个字符是下划线，不是冒号）。
     */
    private fun numAttr(lowerSeg: String, key: String): Long? {
        val pat = ":$key=\""
        val i = lowerSeg.indexOf(pat)
        if (i < 0) return null
        var j = i + pat.length
        val start = j
        while (j < lowerSeg.length && lowerSeg[j].isDigit()) j++
        if (j == start) return null
        return lowerSeg.substring(start, j).toLongOrNull()
    }

    /** JDK String.indexOf 的字节版（避免把 64KB 转 String 的分配）。 */
    private fun indexOf(buf: ByteArray, len: Int, pat: ByteArray): Int {
        if (pat.isEmpty() || len < pat.size) return -1
        outer@ for (i in 0..len - pat.size) {
            if (buf[i] != pat[0]) continue
            for (j in 1 until pat.size) {
                if (buf[i + j] != pat[j]) continue@outer
            }
            return i
        }
        return -1
    }
}

object LeicaMomentDetector {

    /** uri → 判定结果（含负缓存：普通照片滚回视口不重复读流）。 */
    private val cache = ConcurrentHashMap<String, LeicaMomentInfo>()

    /**
     * XMP(MiContainer) 在 APP1 段内、文件头部。
     *
     * 64 KB：原 256 KB 只是"实测 ≤26KB + 余量"的经验取值，而这是**网格每格一次**
     * 的探针（5000 张照片 ≈1.2 GB 额外 IO，且与 Coil 缩略图解码抢同一批 IO 线程）；
     * 64 KB 仍留 2.4× 余量，把网格首滚的探针 IO 砍到 1/4。
     */
    private const val PROBE_BYTES = 64 * 1024

    fun detectInfo(
        context: Context,
        uri: Uri,
        displayName: String,
        mediaType: MediaType,
        bucketName: String? = null,
    ): LeicaMomentInfo {
        if (mediaType != MediaType.IMAGE) return LeicaMomentInfo.NONE
        val key = uri.toString()
        cache[key]?.let { return it }
        // 旧版导出：零 IO 先判（这类文件没有内容标记，扫 64KB 也扫不出来）
        if (LeicaLegacyNaming.isLegacyExport(displayName, bucketName)) {
            val legacy = LeicaMomentInfo(
                detected = true,
                source = LeicaTagSource.LEGACY_EXPORT,
                itemName = null,
                hasCleanBase = false,
            )
            cache[key] = legacy
            android.util.Log.i("LeicaMoment", "detect $displayName -> LEGACY EXPORT ($bucketName)")
            return legacy
        }
        val info = try {
            context.contentResolver.openInputStream(uri)?.use { ins ->
                val head = ByteArray(PROBE_BYTES)
                var off = 0
                while (off < head.size) {
                    val n = ins.read(head, off, head.size - off)
                    if (n < 0) break
                    off += n
                }
                LeicaMomentInspector.inspect(head, off)
            } ?: LeicaMomentInfo.NONE
        } catch (t: Throwable) {
            // IO 异常（文件写入中/被移动等）不缓存——下次滚回视口重试
            android.util.Log.w("LeicaMoment", "detect failed: $uri ${t.message}")
            return LeicaMomentInfo.NONE
        }
        cache[key] = info
        if (info.detected) {
            android.util.Log.i(
                "LeicaMoment",
                "detect $displayName -> ${info.itemName ?: info.source} base=${info.baseBytes}",
            )
        }
        return info
    }

    fun detect(
        context: Context,
        uri: Uri,
        displayName: String,
        mediaType: MediaType,
        bucketName: String? = null,
    ): Boolean =
        detectInfo(context, uri, displayName, mediaType, bucketName).detected

    /** 处理/保存后源图可能被替换，主动失效该 uri 的判定。 */
    fun invalidate(uri: Uri) {
        cache.remove(uri.toString())
    }
}

/**
 * 异步判定徕卡一瞬（组合不阻塞：IMAGE 才发起 64KB 头部探针，命中/未命中都入
 * 全局缓存——miss 负缓存避免普通照片滚动往返反复读流）。IO 异常不入缓存重试。
 */
@Composable
fun rememberLeicaMoment(
    uri: Uri,
    displayName: String,
    mediaType: MediaType,
    bucketName: String? = null,
): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    if (mediaType != MediaType.IMAGE ||
        displayName.endsWith(".dng", ignoreCase = true)
    ) {
        return false // M3 处理链输入是 JPEG;DNG 走 HNCS 入口
    }
    val hit by produceState(initialValue = false, uri) {
        value = withContext(Dispatchers.IO) {
            LeicaMomentDetector.detect(context, uri, displayName, mediaType, bucketName)
        }
    }
    return hit
}

/**
 * 徕卡一瞬徽标——四角取景框内 "LEICA"（与 RAW/UltraRAW 徽标同语言，
 * ViewfinderMark 本就是参照 LEICA 括号标设计的）。
 * 照片上（网格左下角）：白标 + 投影。
 */
@Composable
fun LeicaBadge(modifier: Modifier = Modifier, large: Boolean = false) {
    // 2026-11-08 vc181：列表态不再自己拼几何，统一走 BadgeChipCore ——
    // RAW / U·RAW / LEICA 三级必须同高同宽感，只改一边就会出现"一高一矮"。
    // 大图态(large)保持 20dp 档，结构跟随样式、配色仍为白字(照片上)。
    if (large) {
        ViewfinderMark(
            tint = androidx.compose.ui.graphics.Color.White,
            lines = listOf("LEICA"),
            lineSize = 11.sp,
            frameHeight = 20.dp,
            shadow = true,
            modifier = modifier,
        )
        return
    }
    com.galleryai.ui.components.BadgeChipCore(
        tier = com.galleryai.ui.settings.BadgeTier.LEICA,
        modifier = modifier,
    )
}

/** 徕卡一瞬入口胶囊内的小方框标（浅色底上用深色，仿小米相册 ⬡ 图标位）。 */
@Composable
fun LeicaBadgeDark(modifier: Modifier = Modifier) {
    ViewfinderMark(
        tint = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.8f),
        lines = listOf("LEICA"),
        lineSize = 9.sp,
        frameHeight = 15.dp,
        shadow = false,
        modifier = modifier,
    )
}
