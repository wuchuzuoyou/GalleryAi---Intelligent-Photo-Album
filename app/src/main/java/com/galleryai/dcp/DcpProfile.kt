package com.galleryai.dcp

import android.content.Context
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.galleryai.data.DngMetadata
import com.galleryai.hncs.HncsRaw
import java.io.File
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.abs

/**
 * Adobe Camera Profile（.dcp）的**只读模型 + TIFF/IFD 解析器**。
 *
 * 只取「外观层」需要的标签：
 *  - ColorMatrix1/2、ForwardMatrix1/2、CalibrationIlluminant1/2（相机矩阵，见于文档，
 *    当前 JPEG 管线**不施加**，原因见 [DcpRenderer] 头注释）；
 *  - ProfileHueSatMapDims/Data1/Data2（2.5D HSV 修正，双光源）；
 *  - ProfileLookTableDims/Data（3D HSV 修正）；
 *  - ProfileToneCurve（大多"Adobe Standard"没有，保留以兼容其它 profile）；
 *  - BaselineExposureOffset、ProfileHueSatMapEncoding/ProfileLookTableEncoding。
 *
 * 存储顺序（实测 DNG SDK 写出口径，与部分资料里「hue 最快」的说法相反）：
 *   hue 最慢 → sat → value 最快。即 `index = ((h * satDiv + s) * valDiv + v) * 3`。
 *   用总变差法在 APK 内置的 10 份 DCP 上验证过：此顺序的相邻差分最小，
 *   错序时表现是整图泛绿/中性色被染色（实测复现）。
 *
 * 数据源：assets/dcp 目录下的四份 .dcp（见 [DcpCatalog]）。
 */
class DcpProfile(
    /** 稳定 id，用于 UI 选中态与日志。 */
    val id: String,
    /** 展示名（ProfileType / ProfileName，如 "Adobe Standard"）。 */
    val name: String,
    /** DCP 里 UniqueCameraModel 原文，用于提示「这张照片是不是该镜头拍的」。 */
    val cameraModel: String,
    val lens: DcpLens,
    val hueSatDims: IntArray,
    val hueSat1: FloatArray?,
    val hueSat2: FloatArray?,
    val hueSatEncoding: Int,
    val lookDims: IntArray,
    val lookTable: FloatArray?,
    val lookEncoding: Int,
    /** (x,y) 扁平对，长度 2*N；无曲线为 null。 */
    val toneCurve: FloatArray?,
    val baselineExposureOffset: Float,
    val illuminant1: Int,
    val illuminant2: Int,
    /**
     * 相机矩阵（3×3 行主序）。**外观层渲染器不使用**，只有 RAW 显影链路
     * （`com.galleryai.film.DcpCalibration`）才用：它们描述"传感器线性 RGB → XYZ(D50)"，
     * 对已显影的 JPEG 再乘一遍等于二次显影。
     */
    val colorMatrix1: FloatArray? = null,
    val colorMatrix2: FloatArray? = null,
    val forwardMatrix1: FloatArray? = null,
    val forwardMatrix2: FloatArray? = null,
    val uniqueCameraModel: String = cameraModel,
    /** Whether [DngMetadata.applyTo] has already adapted [colorMatrix1]/[colorMatrix2] to a specific DNG shot. */
    val shotCalibrated: Boolean = false,
) {
    val hasHueSat: Boolean get() = hueSat1 != null && hueSat2 != null && hueSatDims[0] > 0
    val hasLookTable: Boolean get() = lookTable != null && lookDims[0] > 0

    /** 表数据规模（日志/内存观测用）。 */
    val tableBytes: Int
        get() = ((hueSat1?.size ?: 0) + (hueSat2?.size ?: 0) + (lookTable?.size ?: 0)) * 4

    /** Returns a copy with adapted `ColorMatrix1/2` (e.g. calibrated for DNG AnalogBalance). */
    fun withColorMatrices(
        cm1: FloatArray?,
        cm2: FloatArray?,
        shotCalibrated: Boolean = true,
    ): DcpProfile = DcpProfile(
        id = id,
        name = name,
        cameraModel = cameraModel,
        lens = lens,
        hueSatDims = hueSatDims,
        hueSat1 = hueSat1,
        hueSat2 = hueSat2,
        hueSatEncoding = hueSatEncoding,
        lookDims = lookDims,
        lookTable = lookTable,
        lookEncoding = lookEncoding,
        toneCurve = toneCurve,
        baselineExposureOffset = baselineExposureOffset,
        illuminant1 = illuminant1,
        illuminant2 = illuminant2,
        colorMatrix1 = cm1,
        colorMatrix2 = cm2,
        forwardMatrix1 = forwardMatrix1,
        forwardMatrix2 = forwardMatrix2,
        uniqueCameraModel = uniqueCameraModel,
        shotCalibrated = shotCalibrated,
    )

    companion object {
        const val DNG_EMBEDDED_ID = "dng_embedded"
        const val DNG_EMBEDDED_SOURCE = "dng_embedded"
    }
}

enum class DcpLens(val label: String, val order: Int) {
    ULTRAWIDE("超广角", 0),
    WIDE("主摄", 1),
    TELE("长焦", 2),

    /** 14 Ultra 的 5x 潜望（120mm 级）。17 Ultra 三摄没有这一档，故只在 14U 目录出现。 */
    SUPER_TELE("超长焦", 3),
    UNKNOWN("未知", 4),
}

object DcpParser {

    // DNG 标签号（dng_tag_codes.h）
    private const val TAG_UNIQUE_CAMERA_MODEL = 50708
    private const val TAG_COLOR_MATRIX1 = 50721
    private const val TAG_COLOR_MATRIX2 = 50722
    private const val TAG_ILLUMINANT1 = 50778
    private const val TAG_ILLUMINANT2 = 50779
    private const val TAG_PROFILE_NAME = 50931
    private const val TAG_PROFILE_TYPE = 50936
    private const val TAG_HUE_SAT_DIMS = 50937
    private const val TAG_HUE_SAT_DATA1 = 50938
    private const val TAG_HUE_SAT_DATA2 = 50939
    private const val TAG_TONE_CURVE = 50940
    private const val TAG_FORWARD_MATRIX1 = 50964
    private const val TAG_FORWARD_MATRIX2 = 50965
    private const val TAG_LOOK_DIMS = 50981
    private const val TAG_LOOK_DATA = 50982
    private const val TAG_HUE_SAT_ENCODING = 51107
    private const val TAG_LOOK_ENCODING = 51108
    private const val TAG_BASELINE_EXPOSURE_OFFSET = 51109

    private const val TYPE_ASCII = 2
    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private const val TYPE_RATIONAL = 5
    private const val TYPE_SRATIONAL = 10
    private const val TYPE_FLOAT = 11

    /** 读 assets 里的 DCP。id 由调用方给（稳定、与文件路径解耦）。 */
    fun parseAsset(context: Context, assetPath: String, id: String): DcpProfile {
        val bytes = context.assets.open(assetPath).use { it.readBytes() }
        return parse(bytes, id)
    }

    fun parse(bytes: ByteArray, id: String): DcpProfile {
        require(bytes.size >= 8) { "DCP 过短：${bytes.size}B" }
        val order = when {
            bytes[0] == 'I'.code.toByte() && bytes[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
            bytes[0] == 'M'.code.toByte() && bytes[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
            else -> throw IllegalArgumentException("不是 TIFF/DCP 容器（缺少 II/MM 头）")
        }
        val buf = ByteBuffer.wrap(bytes).order(order)
        // 标准 TIFF 魔数是 42；这批 DCP 用的是 Adobe 私有的 "RC"（0x4352）容器，
        // 布局与 TIFF 完全一致（4 字节头 + IFD），只换了一个魔数——真机落地
        // 时先在这里踩过一次，故两种都收。
        val magic = buf.getShort(2).toInt() and 0xFFFF
        require(magic == 42 || magic == 0x4352) { "TIFF/DCP 魔数异常：$magic" }
        val ifdOffset = buf.getInt(4)
        val entryCount = buf.getShort(ifdOffset).toInt() and 0xFFFF

        var uniqueModel = ""
        var profileName = ""
        var profileType = ""
        var hueSatDims = IntArray(0)
        var hueSat1: FloatArray? = null
        var hueSat2: FloatArray? = null
        var lookDims = IntArray(0)
        var lookTable: FloatArray? = null
        var toneCurve: FloatArray? = null
        var hueSatEncoding = 0
        var lookEncoding = 0
        var baselineExposure = 0f
        var illum1 = 0
        var illum2 = 0
        var cm1: FloatArray? = null
        var cm2: FloatArray? = null
        var fm1: FloatArray? = null
        var fm2: FloatArray? = null

        for (i in 0 until entryCount) {
            val e = ifdOffset + 2 + i * 12
            if (e + 12 > bytes.size) break
            val tag = buf.getShort(e).toInt() and 0xFFFF
            val type = buf.getShort(e + 2).toInt() and 0xFFFF
            val count = buf.getInt(e + 4)
            if (count < 0) continue
            val unit = when (type) {
                TYPE_ASCII, 7 -> 1
                TYPE_SHORT -> 2
                TYPE_LONG, TYPE_FLOAT -> 4
                TYPE_RATIONAL, TYPE_SRATIONAL -> 8
                else -> 1
            }
            val size = unit.toLong() * count
            // count*unit <= 4 时值内联在 4 字节字段里，否则该字段是偏移
            val valueOffset = if (size <= 4) e + 8 else buf.getInt(e + 8)
            if (valueOffset < 0 || valueOffset + size > bytes.size) continue

            when (tag) {
                TAG_UNIQUE_CAMERA_MODEL -> uniqueModel = readAscii(buf, valueOffset, count)
                TAG_PROFILE_NAME -> profileName = readAscii(buf, valueOffset, count)
                TAG_PROFILE_TYPE -> profileType = readAscii(buf, valueOffset, count)
                TAG_HUE_SAT_DIMS -> hueSatDims = readInts(buf, valueOffset, count, type)
                TAG_LOOK_DIMS -> lookDims = readInts(buf, valueOffset, count, type)
                TAG_HUE_SAT_DATA1 -> hueSat1 = readFloats(buf, valueOffset, count, type)
                TAG_HUE_SAT_DATA2 -> hueSat2 = readFloats(buf, valueOffset, count, type)
                TAG_LOOK_DATA -> lookTable = readFloats(buf, valueOffset, count, type)
                TAG_TONE_CURVE -> toneCurve = readFloats(buf, valueOffset, count, type)
                TAG_HUE_SAT_ENCODING -> hueSatEncoding = readInts(buf, valueOffset, 1, type).firstOrNull() ?: 0
                TAG_LOOK_ENCODING -> lookEncoding = readInts(buf, valueOffset, 1, type).firstOrNull() ?: 0
                TAG_BASELINE_EXPOSURE_OFFSET -> baselineExposure =
                    readRationals(buf, valueOffset, 1, type).firstOrNull() ?: 0f
                TAG_ILLUMINANT1 -> illum1 = readInts(buf, valueOffset, 1, type).firstOrNull() ?: 0
                TAG_ILLUMINANT2 -> illum2 = readInts(buf, valueOffset, 1, type).firstOrNull() ?: 0
                // 相机矩阵：9 个 SRATIONAL，行主序。外观层不用，RAW 链路要用（见字段注释）
                TAG_COLOR_MATRIX1 -> cm1 = readRationals(buf, valueOffset, count, type).takeIf { count >= 9 }
                TAG_COLOR_MATRIX2 -> cm2 = readRationals(buf, valueOffset, count, type).takeIf { count >= 9 }
                TAG_FORWARD_MATRIX1 -> fm1 = readRationals(buf, valueOffset, count, type).takeIf { count >= 9 }
                TAG_FORWARD_MATRIX2 -> fm2 = readRationals(buf, valueOffset, count, type).takeIf { count >= 9 }
            }
        }

        // 双光源缺一不可：只有 1 组表时退化为单表（Data1 当 Data2 用）
        if (hueSat1 != null && hueSat2 == null) hueSat2 = hueSat1
        if (hueSat1 == null) hueSat2 = null

        val model = if (uniqueModel.isNotBlank()) uniqueModel else profileType
        return DcpProfile(
            id = id,
            name = profileName.ifBlank { profileType.ifBlank { "Adobe Standard" } },
            cameraModel = model,
            lens = lensOf(model),
            hueSatDims = hueSatDims,
            hueSat1 = hueSat1,
            hueSat2 = hueSat2,
            hueSatEncoding = hueSatEncoding,
            lookDims = lookDims,
            lookTable = lookTable,
            lookEncoding = lookEncoding,
            toneCurve = toneCurve,
            baselineExposureOffset = baselineExposure,
            illuminant1 = illum1,
            illuminant2 = illum2,
            colorMatrix1 = cm1,
            colorMatrix2 = cm2,
            forwardMatrix1 = fm1,
            forwardMatrix2 = fm2,
            uniqueCameraModel = uniqueModel,
        )
    }

    internal fun lensOf(model: String): DcpLens {
        val m = model.lowercase().replace('-', ' ').replace('_', ' ')
        return when {
            // 顺序要紧：14U 的 "Rear Super Telephoto Camera" 同时含 "super tele" 与 "tele"，
            // 先判超长焦，否则 5x 会被并进 75mm 长焦。
            "super tele" in m || "supertele" in m || "超长焦" in m -> DcpLens.SUPER_TELE
            "ultrawide" in m || "ultra wide" in m || "超广角" in m -> DcpLens.ULTRAWIDE
            Regex("\\btele(?:photo)?\\b").containsMatchIn(m) || "长焦" in m -> DcpLens.TELE
            Regex("\\bwide\\b").containsMatchIn(m) || "主摄" in m -> DcpLens.WIDE
            else -> DcpLens.UNKNOWN
        }
    }

    private fun readAscii(buf: ByteBuffer, offset: Int, count: Int): String {
        val sb = StringBuilder()
        for (i in 0 until count) {
            val c = buf.get(offset + i).toInt() and 0xFF
            if (c == 0) break
            sb.append(c.toChar())
        }
        return sb.toString().trim()
    }

    private fun readInts(buf: ByteBuffer, offset: Int, count: Int, type: Int): IntArray {
        val out = IntArray(count)
        for (i in 0 until count) {
            out[i] = when (type) {
                TYPE_SHORT -> buf.getShort(offset + i * 2).toInt() and 0xFFFF
                TYPE_LONG -> buf.getInt(offset + i * 4)
                TYPE_FLOAT -> buf.getFloat(offset + i * 4).roundToInt()
                else -> buf.get(offset + i).toInt() and 0xFF
            }
        }
        return out
    }

    private fun readFloats(buf: ByteBuffer, offset: Int, count: Int, type: Int): FloatArray {
        val out = FloatArray(count)
        for (i in 0 until count) {
            out[i] = when (type) {
                TYPE_FLOAT -> buf.getFloat(offset + i * 4)
                TYPE_SHORT -> (buf.getShort(offset + i * 2).toInt() and 0xFFFF) / 65535f
                else -> buf.getInt(offset + i * 4).toFloat()
            }
        }
        return out
    }

    private fun readRationals(buf: ByteBuffer, offset: Int, count: Int, type: Int): FloatArray {
        val out = FloatArray(count)
        for (i in 0 until count) {
            val n = buf.getInt(offset + i * 8)
            val d = buf.getInt(offset + i * 8 + 4)
            out[i] = if (d != 0) n.toFloat() / d.toFloat() else 0f
        }
        return out
    }
}

/**
 * DCP 目录：内置 4 支 **Xiaomi 14 Ultra** 镜头 profile + 按 EXIF 自动选镜头。
 *
 * **口径（v4.12.0 起）**：目录只为 14 Ultra 自己的照片服务——4 支镜头
 * （超广 12mm / 主摄 23mm / 长焦 75mm / 超长焦 120mm）各一份 Adobe Standard。
 * 目标场景是"14 Ultra 拍的 14 Ultra 的照片"，profile 与机身同源，外观层与该机身的
 * 色相/饱和偏差同源；换别的机身仍可套用（外观层不依赖传感器矩阵），但不再是原配。
 *
 * 只有"外观层"参与渲染（HueSatMap / LookTable / ToneCurve），相机矩阵不参与——
 * 见 [DcpRenderer] 头注释。机型信息只影响面板上的一句说明，不参与可用性判断，
 * 也不做硬门禁。
 */
object DcpCatalog {

    data class Entry(
        val id: String,
        val assetPath: String,
        val lens: DcpLens,
        val title: String,
        val subtitle: String,
    )

    val ENTRIES: List<Entry> = listOf(
        Entry(
            id = "xm14u_ultrawide",
            assetPath = "dcp/xiaomi14u_ultrawide.dcp",
            lens = DcpLens.ULTRAWIDE,
            title = "超广角",
            // 写"标定"而非"适用机型"：与机身同源的 4 支是 14U 的标定
            subtitle = "14 Ultra 标定 · 12mm 级",
        ),
        Entry(
            id = "xm14u_wide",
            assetPath = "dcp/xiaomi14u_wide.dcp",
            lens = DcpLens.WIDE,
            title = "主摄",
            subtitle = "14 Ultra 标定 · 23mm 级",
        ),
        Entry(
            id = "xm14u_tele",
            assetPath = "dcp/xiaomi14u_tele.dcp",
            lens = DcpLens.TELE,
            title = "长焦",
            subtitle = "14 Ultra 标定 · 75mm 级",
        ),
        Entry(
            id = "xm14u_supertele",
            assetPath = "dcp/xiaomi14u_supertele.dcp",
            lens = DcpLens.SUPER_TELE,
            title = "超长焦",
            subtitle = "14 Ultra 标定 · 120mm 级",
        ),
    )

    /** 读不到焦距时的兜底镜头。 */
    private val DEFAULT_LENS = DcpLens.WIDE

    fun entryFor(lens: DcpLens): Entry =
        ENTRIES.firstOrNull { it.lens == lens }
            ?: ENTRIES.first { it.lens == DEFAULT_LENS }

    /** 读取拍摄焦距，并区分识别出的镜头与实际采用的兜底档。 */
    fun guessLens(context: Context, uri: Uri, rawFile: File? = null): LensGuess {
        var focal35: Float? = null
        var focal: Float? = null
        var model = ""
        var make = ""
        var uniqueModel = ""
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val exif = ExifInterface(input)
                val f35 = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM)
                focal35 = parseRational(f35.orEmpty())
                val f = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)
                focal = f?.let { parseRational(it) }
                model = exif.getAttribute(ExifInterface.TAG_MODEL).orEmpty()
                make = exif.getAttribute(ExifInterface.TAG_MAKE).orEmpty()
                uniqueModel = exif.getAttribute("UniqueCameraModel").orEmpty()
            }
        } catch (_: FileNotFoundException) {
            // 无 EXIF 不致命：默认主摄
        } catch (_: Exception) {
        }
        val dngMeta = runCatching {
            when {
                rawFile != null -> DngMetadata.read(rawFile.absolutePath)
                uniqueModel.isBlank() || make.isBlank() || model.isBlank() ->
                    context.contentResolver.openFileDescriptor(uri, "r")?.use { DngMetadata.read(it.fileDescriptor) }
                else -> null
            }
        }.getOrNull()
        if (dngMeta != null) {
            if (uniqueModel.isBlank()) uniqueModel = dngMeta.uniqueCameraModel
            if (make.isBlank()) make = dngMeta.make
            if (model.isBlank()) model = dngMeta.model
        }
        // 部分 DNG（包括 14 Ultra 样张）把焦距放在主 IFD，未放在 Exif 子 IFD。
        // 胶片显影已有本地副本；外观面板读不到 EXIF 时从原始文件描述符补读。
        val rawFocal = runCatching {
            if (rawFile != null) {
                HncsRaw.readRawFocalLengths(rawFile.absolutePath)
            } else if (validFocal(focal35) == null || validFocal(focal) == null) {
                context.contentResolver.openFileDescriptor(uri, "r")?.use {
                    HncsRaw.readRawFocalLengths("/proc/self/fd/${it.fd}")
                }
            } else null
        }.getOrNull()
        val reported35 = validFocal(rawFocal?.getOrNull(0)) ?: validFocal(focal35)
        val physical = validFocal(rawFocal?.getOrNull(1)) ?: validFocal(focal)
        val (bodyLabel, isSource) = bodyInfo(make, model.ifBlank { uniqueModel })
        val (lens, equivalent) = resolveLens(isSource, reported35, physical)
        val camera = when {
            model.isBlank() -> ""
            make.isBlank() || model.startsWith(make, ignoreCase = true) -> model
            else -> "$make $model"
        }
        return LensGuess(lens, equivalent, camera, bodyLabel, isSource, uniqueModel)
    }

    private data class LensFocal(val physical: Float, val equivalent: Float, val lens: DcpLens)

    private val fourteenUltraFocals = listOf(
        LensFocal(2.03f, 12f, DcpLens.ULTRAWIDE),
        LensFocal(8.72f, 23f, DcpLens.WIDE),
        LensFocal(12.28f, 75f, DcpLens.TELE),
        LensFocal(19.40f, 120f, DcpLens.SUPER_TELE),
    )

    private fun validFocal(value: Float?): Float? = value?.takeIf { it.isFinite() && it > 0f }

    internal fun resolveLens(
        isFourteenUltra: Boolean, focal35: Float?, focalMm: Float?,
    ): Pair<DcpLens, Float?> {
        val equivalent = validFocal(focal35)
        val physical = validFocal(focalMm)
        // 物理焦距识别实际相机模组。电子变焦可能改变等效焦距，但不会改变镜头。
        if (isFourteenUltra && physical != null) {
            val match = fourteenUltraFocals.firstOrNull { abs(physical - it.physical) <= it.physical * 0.06f }
            if (match != null) return match.lens to (equivalent ?: match.equivalent)
        }
        if (equivalent != null) return lensForEquivalent(equivalent) to equivalent
        if (isFourteenUltra || physical == null) return DcpLens.UNKNOWN to null
        val estimate = equivalentFocal(null, physical)
        return lensForEquivalent(estimate) to null
    }

    /**
     * 物理焦距 → 35mm 等效焦距的保守换算倍率。
     *
     * 原实现对 17 Ultra 用 6.5（那是**超广角小底**的量级），套到 14 Ultra 的 8.7mm
     * 主摄会算成 56mm → 误判长焦。手机主摄普遍在 2.4~2.8 之间，取 2.6：宁可把
     * 3.2x 中焦判成主摄（用户手动点一下），也不要让主摄照片默认走长焦 profile。
     */
    internal const val DEFAULT_CROP = 2.6f

    internal fun equivalentFocal(focal35: Float?, focalMm: Float?): Float? =
        focal35?.takeIf { it > 0f } ?: focalMm?.takeIf { it > 0f }?.times(DEFAULT_CROP)

    internal fun lensForEquivalent(equiv: Float?): DcpLens = when {
        equiv == null -> DcpLens.WIDE
        equiv < 18f -> DcpLens.ULTRAWIDE
        equiv > 100f -> DcpLens.SUPER_TELE
        equiv > 50f -> DcpLens.TELE
        else -> DcpLens.WIDE
    }

    /**
     * 机身识别（仅文案用）。只看市场名子串——小米 EXIF 的 Model 常是内部代号
     * （如 13 Ultra 写作 `2304FPN6DC`），代号一律不猜，识别不到就返回 null，
     * 面板改说"未识别机型"，功能完全不受影响。
     *
     * 唯一例外是 [profileSourceBody] 的来源机身 14 Ultra：它的 4 支 profile 是本模式的
     * 原配，所以额外认一档型号代码族 `2405CPX3D*`（国内 C / 全球 G / 印度 I 同前缀）。
     * 认错/认不出都只影响一句文案，不会把照片导向错误 profile——镜头始终由焦距决定。
     */
    private val KNOWN_BODIES: List<Triple<String, String, Boolean>> = listOf(
        Triple("14 ultra", "Xiaomi 14 Ultra", true),
        Triple("24031pn0d", "Xiaomi 14 Ultra", true),
        Triple("2405cpx3d", "Xiaomi 14 Ultra", true),
        Triple("17 ultra", "Xiaomi 17 Ultra", false),
        Triple("25128pna1c", "Xiaomi 17 Ultra", false),
        Triple("13 ultra", "Xiaomi 13 Ultra", false),
    )

    internal fun bodyInfo(make: String, model: String): Pair<String?, Boolean> {
        val all = "$make $model".lowercase()
        val hit = KNOWN_BODIES.firstOrNull { all.contains(it.first) } ?: return null to false
        return hit.second to hit.third
    }

    private fun parseRational(raw: String): Float? {
        val parts = raw.split('/')
        return when (parts.size) {
            2 -> {
                val n = parts[0].toFloatOrNull() ?: return null
                val d = parts[1].toFloatOrNull() ?: return null
                if (d == 0f) null else n / d
            }
            1 -> parts[0].toFloatOrNull()
            else -> null
        }
    }

    data class LensGuess(
        val lens: DcpLens,
        /** EXIF 等效焦距，或根据已识别的 14 Ultra 镜头给出的标称焦距。 */
        val focal35: Float?,
        val camera: String,
        /** 识别到的机身市场名；识别不到为 null。**只影响文案，不影响可用性。** */
        val bodyLabel: String?,
        /** 该机身正是这 4 支 profile 的标定来源（Xiaomi 14 Ultra）。 */
        val profileSourceBody: Boolean,
        val uniqueCameraModel: String = "",
    )
}
