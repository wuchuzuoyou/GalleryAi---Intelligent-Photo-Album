package com.galleryai.data

import com.galleryai.dcp.DcpLens
import com.galleryai.dcp.DcpProfile
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure-Kotlin TIFF/IFD0 metadata reader for DNG color calibration tags.
 *
 * Reads `AnalogBalance`, `CameraCalibration1/2`, `ColorMatrix1/2`, `ForwardMatrix1/2`,
 * `CalibrationIlluminant1/2`, `BaselineExposureOffset`, `Make`, `Model`, and `UniqueCameraModel`
 * directly from IFD0 without touching image pixel payloads (safe on both Android and JVM tests).
 */
internal class DngMetadata(
    val make: String = "",
    val model: String = "",
    val uniqueCameraModel: String = "",
    val analogBalance: FloatArray? = null,
    val calibration1: FloatArray? = null,
    val calibration2: FloatArray? = null,
    val illuminant1: Int = 0,
    val illuminant2: Int = 0,
    val colorMatrix1: FloatArray? = null,
    val colorMatrix2: FloatArray? = null,
    val forwardMatrix1: FloatArray? = null,
    val forwardMatrix2: FloatArray? = null,
    val baselineExposureOffset: Float = 0f,
) {
    val hasColorMatrix: Boolean get() = colorMatrix1?.size == 9

    val hasAnalogBalance: Boolean
        get() = analogBalance != null && analogBalance.size >= 3 &&
            (0..2).any { abs(analogBalance[it] - 1f) > 1e-4f }

    /**
     * Adapts [profile]'s `ColorMatrix1/2` into this DNG's `AnalogBalance * CameraCalibration`
     * sensor coordinate space when the DNG applies non-unit `AnalogBalance` (e.g. Xiaomi 17 Ultra,
     * where `AnalogBalance` is baked into raw samples and `AsShotNeutral = [1, 1, 1]`), or when
     * [profile] itself was constructed from this DNG's embedded tags.
     *
     * Leaves `ForwardMatrix1/2` unchanged because per DNG spec, `ForwardMatrix` maps already
     * white-balanced camera RGB (`[1, 1, 1]`) to CIE XYZ D50.
     */
    fun applyTo(profile: DcpProfile): DcpProfile {
        if (profile.shotCalibrated) return profile
        val cm1 = profile.colorMatrix1 ?: return profile
        val applyCalibration = hasAnalogBalance || profile.id == DcpProfile.DNG_EMBEDDED_ID
        if (!applyCalibration) return profile

        val ab = analogBalance?.takeIf { it.size >= 3 } ?: floatArrayOf(1f, 1f, 1f)
        val cal1 = calibration1?.takeIf { it.size == 9 }
        val cal2 = calibration2?.takeIf { it.size == 9 } ?: cal1

        fun sensorScaleFor(illum: Int): FloatArray {
            val cc = calibrationFor(illum, cal1, cal2, illuminant1, illuminant2)
            return scaleByAnalogBalance(ab, cc)
        }

        val adaptedCm1 = mul3(sensorScaleFor(profile.illuminant1), cm1)
        val adaptedCm2 = profile.colorMatrix2?.let { mul3(sensorScaleFor(profile.illuminant2), it) }
        return profile.withColorMatrices(adaptedCm1, adaptedCm2)
    }

    /**
     * Builds a [DcpProfile] directly from this DNG's embedded matrices (without HueSatMap).
     * Canonicalizes illuminant order so `illuminant1` is the cooler-kelvin-lower (warm) source
     * and `illuminant2` is the higher-kelvin (daylight) source when both are present.
     */
    fun toDcpProfile(
        id: String = DcpProfile.DNG_EMBEDDED_ID,
        lens: DcpLens = DcpLens.UNKNOWN,
    ): DcpProfile? {
        val rawCm1 = colorMatrix1?.takeIf { it.size == 9 } ?: return null
        val rawCm2 = colorMatrix2?.takeIf { it.size == 9 }
        val rawFm1 = forwardMatrix1?.takeIf { it.size == 9 }
        val rawFm2 = forwardMatrix2?.takeIf { it.size == 9 }
        val i1 = if (illuminant1 > 0) illuminant1 else 17
        val i2 = if (illuminant2 > 0) illuminant2 else 21
        val t1 = ILLUM_KELVIN[i1] ?: 2856f
        val t2 = ILLUM_KELVIN[i2] ?: 6504f
        val swap = rawCm2 != null && t1 > t2

        val outI1 = if (swap) i2 else i1
        val outI2 = if (swap) i1 else i2
        val outCm1 = if (swap) rawCm2 else rawCm1
        val outCm2 = if (swap) rawCm1 else rawCm2
        val outFm1 = if (swap) (rawFm2 ?: rawFm1) else rawFm1
        val outFm2 = if (swap) (rawFm1 ?: rawFm2) else rawFm2

        val cameraName = uniqueCameraModel.ifBlank { model }
        val base = DcpProfile(
            id = id,
            name = "相机原生矩阵",
            cameraModel = cameraName,
            lens = lens,
            hueSatDims = intArrayOf(0, 0, 0),
            hueSat1 = null,
            hueSat2 = null,
            hueSatEncoding = 0,
            lookDims = intArrayOf(0, 0, 0),
            lookTable = null,
            lookEncoding = 0,
            toneCurve = null,
            baselineExposureOffset = baselineExposureOffset,
            illuminant1 = outI1,
            illuminant2 = outI2,
            colorMatrix1 = outCm1,
            colorMatrix2 = outCm2,
            forwardMatrix1 = outFm1,
            forwardMatrix2 = outFm2,
            uniqueCameraModel = uniqueCameraModel,
        )
        return applyTo(base)
    }

    companion object {
        private const val TAG_MAKE = 271
        private const val TAG_MODEL = 272
        private const val TAG_UNIQUE_CAMERA_MODEL = 50708
        private const val TAG_COLOR_MATRIX1 = 50721
        private const val TAG_COLOR_MATRIX2 = 50722
        private const val TAG_CAMERA_CALIBRATION1 = 50723
        private const val TAG_CAMERA_CALIBRATION2 = 50724
        private const val TAG_ANALOG_BALANCE = 50727
        private const val TAG_ILLUMINANT1 = 50778
        private const val TAG_ILLUMINANT2 = 50779
        private const val TAG_FORWARD_MATRIX1 = 50964
        private const val TAG_FORWARD_MATRIX2 = 50965
        private const val TAG_BASELINE_EXPOSURE_OFFSET = 51109

        private const val TYPE_ASCII = 2
        private const val TYPE_SHORT = 3
        private const val TYPE_LONG = 4
        private const val TYPE_RATIONAL = 5
        private const val TYPE_SRATIONAL = 10
        private const val TYPE_FLOAT = 11

        private val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        private val ILLUM_KELVIN = mapOf(
            17 to 2856f, 18 to 4874f, 19 to 6774f, 20 to 5503f,
            21 to 6504f, 22 to 7504f, 23 to 5003f, 24 to 3200f,
        )

        fun read(path: String): DngMetadata? = runCatching {
            RandomAccessFile(path, "r").use { raf -> readChannel(raf.channel) }
        }.getOrNull()

        fun read(fd: FileDescriptor): DngMetadata? = runCatching {
            FileInputStream(fd).use { fis -> readChannel(fis.channel) }
        }.getOrNull()

        private fun readChannel(ch: FileChannel): DngMetadata? {
            val fileLen = ch.size()
            if (fileLen < 16) return null
            val head = readBytes(ch, 0, 8) ?: return null
            val order = when {
                head[0] == 'I'.code.toByte() && head[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
                head[0] == 'M'.code.toByte() && head[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
                else -> return null
            }
            val hb = ByteBuffer.wrap(head).order(order)
            if (hb.getShort(2).toInt() and 0xFFFF != 42) return null
            val ifd0 = hb.getInt(4).toLong() and 0xFFFFFFFFL
            if (ifd0 < 8 || ifd0 > fileLen - 2) return null

            val countBytes = readBytes(ch, ifd0, 2) ?: return null
            val count = ByteBuffer.wrap(countBytes).order(order).short.toInt() and 0xFFFF
            if (count <= 0 || count > 512) return null
            val entries = readBytes(ch, ifd0 + 2, count * 12) ?: return null
            val eb = ByteBuffer.wrap(entries).order(order)

            var make = ""
            var model = ""
            var uniqueModel = ""
            var ab: FloatArray? = null
            var cc1: FloatArray? = null
            var cc2: FloatArray? = null
            var illum1 = 0
            var illum2 = 0
            var cm1: FloatArray? = null
            var cm2: FloatArray? = null
            var fm1: FloatArray? = null
            var fm2: FloatArray? = null
            var baselineOffset = 0f

            for (i in 0 until count) {
                val base = i * 12
                val tag = eb.getShort(base).toInt() and 0xFFFF
                if (tag !in INTERESTED_TAGS) continue
                val type = eb.getShort(base + 2).toInt() and 0xFFFF
                val cnt = eb.getInt(base + 4)
                if (cnt <= 0 || cnt > 256) continue
                val unit = when (type) {
                    TYPE_ASCII -> 1
                    TYPE_SHORT -> 2
                    TYPE_LONG, TYPE_FLOAT -> 4
                    TYPE_RATIONAL, TYPE_SRATIONAL -> 8
                    else -> continue
                }
                val size = unit.toLong() * cnt
                val valOff = if (size <= 4) {
                    ifd0 + 2 + base + 8
                } else {
                    eb.getInt(base + 8).toLong() and 0xFFFFFFFFL
                }
                if (valOff < 0 || valOff + size > fileLen) continue
                val data = readBytes(ch, valOff, size.toInt()) ?: continue
                val db = ByteBuffer.wrap(data).order(order)

                when (tag) {
                    TAG_MAKE -> make = readAscii(data)
                    TAG_MODEL -> model = readAscii(data)
                    TAG_UNIQUE_CAMERA_MODEL -> uniqueModel = readAscii(data)
                    TAG_ILLUMINANT1 -> illum1 = readShortOrInt(db, type)
                    TAG_ILLUMINANT2 -> illum2 = readShortOrInt(db, type)
                    TAG_ANALOG_BALANCE -> ab = readFloats(db, type, cnt).takeIf { it.size >= 3 }
                    TAG_CAMERA_CALIBRATION1 -> cc1 = readMatrix(db, type, cnt)
                    TAG_CAMERA_CALIBRATION2 -> cc2 = readMatrix(db, type, cnt)
                    TAG_COLOR_MATRIX1 -> cm1 = readMatrix(db, type, cnt)
                    TAG_COLOR_MATRIX2 -> cm2 = readMatrix(db, type, cnt)
                    TAG_FORWARD_MATRIX1 -> fm1 = readMatrix(db, type, cnt)
                    TAG_FORWARD_MATRIX2 -> fm2 = readMatrix(db, type, cnt)
                    TAG_BASELINE_EXPOSURE_OFFSET -> {
                        val v = readFloats(db, type, cnt).firstOrNull()
                        if (v != null && v.isFinite() && v > -16f && v < 16f) baselineOffset = v
                    }
                }
            }

            return DngMetadata(
                make = make,
                model = model,
                uniqueCameraModel = uniqueModel,
                analogBalance = ab,
                calibration1 = cc1,
                calibration2 = cc2,
                illuminant1 = illum1,
                illuminant2 = illum2,
                colorMatrix1 = cm1,
                colorMatrix2 = cm2,
                forwardMatrix1 = fm1,
                forwardMatrix2 = fm2,
                baselineExposureOffset = baselineOffset,
            )
        }

        private val INTERESTED_TAGS = setOf(
            TAG_MAKE, TAG_MODEL, TAG_UNIQUE_CAMERA_MODEL,
            TAG_COLOR_MATRIX1, TAG_COLOR_MATRIX2,
            TAG_CAMERA_CALIBRATION1, TAG_CAMERA_CALIBRATION2,
            TAG_ANALOG_BALANCE, TAG_ILLUMINANT1, TAG_ILLUMINANT2,
            TAG_FORWARD_MATRIX1, TAG_FORWARD_MATRIX2,
            TAG_BASELINE_EXPOSURE_OFFSET,
        )

        private fun readBytes(ch: FileChannel, offset: Long, len: Int): ByteArray? {
            if (len <= 0) return null
            val buf = ByteBuffer.allocate(len)
            var pos = offset
            while (buf.hasRemaining()) {
                val n = ch.read(buf, pos)
                if (n <= 0) return null
                pos += n
            }
            return buf.array()
        }

        private fun readAscii(bytes: ByteArray): String {
            val end = bytes.indexOf(0.toByte()).let { if (it < 0) bytes.size else it }
            return String(bytes, 0, end, Charsets.US_ASCII).trim()
        }

        private fun readShortOrInt(db: ByteBuffer, type: Int): Int = when (type) {
            TYPE_SHORT -> db.getShort(0).toInt() and 0xFFFF
            TYPE_LONG -> db.getInt(0)
            TYPE_FLOAT -> db.getFloat(0).roundToInt()
            else -> 0
        }

        private fun readFloats(db: ByteBuffer, type: Int, count: Int): FloatArray = FloatArray(count) { i ->
            when (type) {
                TYPE_RATIONAL -> {
                    val n = db.getInt(i * 8).toLong() and 0xFFFFFFFFL
                    val d = db.getInt(i * 8 + 4).toLong() and 0xFFFFFFFFL
                    if (d != 0L) (n.toDouble() / d.toDouble()).toFloat() else 0f
                }
                TYPE_SRATIONAL -> {
                    val n = db.getInt(i * 8)
                    val d = db.getInt(i * 8 + 4)
                    if (d != 0) n.toFloat() / d.toFloat() else 0f
                }
                TYPE_FLOAT -> db.getFloat(i * 4)
                else -> 0f
            }
        }

        private fun readMatrix(db: ByteBuffer, type: Int, count: Int): FloatArray? {
            if (count < 9) return null
            val values = readFloats(db, type, 9)
            return values.takeIf { it.all(Float::isFinite) }
        }

        private fun calibrationFor(
            profileIllum: Int,
            cc1: FloatArray?,
            cc2: FloatArray?,
            dngIllum1: Int,
            dngIllum2: Int,
        ): FloatArray {
            if (cc1 == null && cc2 == null) return IDENTITY
            val c1 = cc1 ?: IDENTITY
            val c2 = cc2 ?: c1
            if (profileIllum == dngIllum1 || dngIllum1 == dngIllum2) return c1
            if (profileIllum == dngIllum2) return c2
            val tp = ILLUM_KELVIN[profileIllum] ?: return c1
            val t1 = ILLUM_KELVIN[dngIllum1] ?: return c1
            val t2 = ILLUM_KELVIN[dngIllum2] ?: return c1
            if (abs(t2 - t1) < 1e-6f) return c1
            val w = ((1f / tp - 1f / t1) / (1f / t2 - 1f / t1)).coerceIn(0f, 1f)
            return FloatArray(9) { i -> c1[i] + (c2[i] - c1[i]) * w }
        }

        private fun scaleByAnalogBalance(ab: FloatArray, cc: FloatArray): FloatArray = FloatArray(9) { idx ->
            ab[idx / 3] * cc[idx]
        }

        private fun mul3(a: FloatArray, b: FloatArray): FloatArray = FloatArray(9) { idx ->
            val r = idx / 3
            val c = idx % 3
            a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
        }
    }
}
