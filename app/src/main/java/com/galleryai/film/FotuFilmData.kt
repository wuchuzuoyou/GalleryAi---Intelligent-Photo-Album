package com.galleryai.film

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.exp
import kotlin.math.ln

internal data class FotuFilmSpec(
    val id: String,
    val label: String,
    val nativeCode: Int,
    val positive: Boolean,
    val monochrome: Boolean,
    val pushes: FloatArray,
    val hasDir: Boolean,
    val projected: Boolean,
    val reflection: Boolean,
    val group: String,
) {
    override fun equals(other: Any?): Boolean = other is FotuFilmSpec && other.id == id
    override fun hashCode(): Int = id.hashCode()
}

/**
 * Full set of FotuFilm physics & darkroom options matching `film_model.FilmOptions` + spatial settings.
 */
data class FotuOptions(
    val film: String = "portra400",
    val medium: String = "print",           // "print" | "digital-reference" | "negative"
    val printStock: String = "",            // "" = match film
    val style: Int = 0,                     // 0 reference | 1 graded
    val grade: Float = 2.0f,                // 0..5
    val push: Float = 0.0f,
    val expiredYears: Float = 0.0f,         // 0..40
    val filterId: String = "",
    val shutterSeconds: Float = 0.0f,       // 0 = off
    val dirStrength: Float = 1.0f,          // 0..3
    val bleach: Float = 0.0f,               // 0..1
    val viewingKelvin: Float = 0.0f,        // 0 (default), 2856, 5003, 6504
    val printerPreflash: Float = 0.0f,      // 0..0.2
    val cameraPreflash: Float = 0.0f,       // 0..0.25
    val printerFilter: Boolean = false,
    val magenta: Float = 0.4f,              // 0.1..0.7 (0.4 + headM)
    val yellow: Float = 0.5f,               // 0.2..0.8 (0.5 + headY)
    val printerLightR: Float = 25.0f,       // 1..50
    val printerLightG: Float = 25.0f,       // 1..50
    val printerLightB: Float = 25.0f,       // 1..50
    val negativeScanner: Boolean = false,
    val shadowDetail: Float = 0.0f,         // 0..1
    val highlightDetail: Float = 0.0f,      // 0..1
    val grain: Boolean = true,
    val halation: Boolean = true,
    val frameSize: String = "135",          // "half","135","645","6x6","6x7","4x5"
    val lightBoost: String = "moderate",    // "off","gentle","moderate","bold"
    val grainSeed: Int = 0,
) {
    fun latticeKey(digest: String): String {
        val raw = buildString {
            append("v1|").append(digest).append('|').append(film).append('|').append(medium).append('|')
            append(printStock).append('|').append(style).append('|')
            append(String.format(java.util.Locale.US, "%.4f|%.4f|%.4f|", grade, push, expiredYears))
            append(filterId).append('|')
            append(String.format(java.util.Locale.US, "%.6g|%.4f|%.4f|%.1f|%.4f|%.4f|",
                shutterSeconds, dirStrength, bleach, viewingKelvin, printerPreflash, cameraPreflash))
            append(if (printerFilter) 1 else 0).append('|')
            append(String.format(java.util.Locale.US, "%.4f|%.4f|(%.1f, %.1f, %.1f)|",
                magenta, yellow, printerLightR, printerLightG, printerLightB))
            append(if (negativeScanner) 1 else 0).append('|')
            append(String.format(java.util.Locale.US, "%.4f|%.4f", shadowDetail, highlightDetail))
        }
        val sha = MessageDigest.getInstance("SHA-1").digest(raw.toByteArray(Charsets.UTF_8))
        return sha.take(12).joinToString("") { "%02x".format(it) }
    }

    fun isDefaultForFilm(): Boolean =
        copy(film = "portra400") == DEFAULT

    companion object {
        val DEFAULT = FotuOptions()
    }
}

internal object FotuCatalog {
    val SPECS: List<FotuFilmSpec> = listOf(
        FotuFilmSpec("portra400", "Portra 400", 2, false, false, floatArrayOf(1f, 2f), true, false, false, "彩色负片 · 柯达"),
        FotuFilmSpec("ektar100", "Ektar 100", 2, false, false, floatArrayOf(1f, 2f), true, false, false, "彩色负片 · 柯达"),
        FotuFilmSpec("gold200", "Gold 200", 2, false, false, floatArrayOf(1f, 2f), true, false, false, "彩色负片 · 柯达"),
        FotuFilmSpec("ultramax400", "UltraMax 400", 2, false, false, floatArrayOf(1f, 2f), true, false, false, "彩色负片 · 柯达"),
        FotuFilmSpec("kodacolor100", "Kodacolor 100", 2, false, false, floatArrayOf(1f, 2f), true, false, false, "彩色负片 · 柯达"),
        FotuFilmSpec("pro400h", "PRO 400H", 2, false, false, floatArrayOf(), true, false, false, "彩色负片 · 富士"),
        FotuFilmSpec("pro160ns", "PRO 160NS", 2, false, false, floatArrayOf(), true, false, false, "彩色负片 · 富士"),
        FotuFilmSpec("superia200", "Superia 200", 2, false, false, floatArrayOf(1f, 2f), true, false, false, "彩色负片 · 富士"),
        FotuFilmSpec("superia400", "Superia X-TRA 400", 2, false, false, floatArrayOf(1f, 2f), true, false, false, "彩色负片 · 富士"),
        FotuFilmSpec("c200", "C200", 2, false, false, floatArrayOf(1f, 2f), true, false, false, "彩色负片 · 富士"),
        FotuFilmSpec("reala100", "Reala 100", 2, false, false, floatArrayOf(1f, 2f), true, false, false, "彩色负片 · 富士"),
        FotuFilmSpec("reala500d", "Reala 500D", 7, false, false, floatArrayOf(-1f, 1f, 2f), true, true, false, "彩色负片 · 富士"),
        FotuFilmSpec("verita200d", "VERITA 200D", 5, false, false, floatArrayOf(-1f, 1f, 2f), true, true, false, "彩色负片 · 富士"),
        FotuFilmSpec("lomocolor100", "Color Negative 100", 2, false, false, floatArrayOf(1f, 2f), true, false, false, "彩色负片 · 其他"),
        FotuFilmSpec("phoenix200", "Harman Phoenix 200", 1, false, false, floatArrayOf(), false, false, false, "彩色负片 · 其他"),
        FotuFilmSpec("cinestill400d", "CineStill 400D", 2, false, false, floatArrayOf(1f, 2f), true, false, false, "彩色负片 · 其他"),
        FotuFilmSpec("cinestill800t", "CineStill 800T", 2, false, false, floatArrayOf(1f, 2f), true, false, false, "彩色负片 · 其他"),
        FotuFilmSpec("vision500t", "Vision3 500T", 5, false, false, floatArrayOf(-1f, 1f, 2f), true, true, false, "电影卷"),
        FotuFilmSpec("vision250d", "Vision3 250D", 5, false, false, floatArrayOf(-1f, 1f, 2f), true, true, false, "电影卷"),
        FotuFilmSpec("eterna500", "Eterna 500", 7, false, false, floatArrayOf(-1f, 1f, 2f), true, true, false, "电影卷"),
        FotuFilmSpec("eternavivid500", "Eterna Vivid 500", 7, false, false, floatArrayOf(-1f, 1f, 2f), true, true, false, "电影卷"),
        FotuFilmSpec("f64d", "F-64D", 7, false, false, floatArrayOf(-1f, 1f, 2f), true, true, false, "电影卷"),
        FotuFilmSpec("aerocolor2460", "Aerocolor IV 2460", 2, false, false, floatArrayOf(2f, 4f), true, false, false, "电影卷"),
        FotuFilmSpec("provia100f", "Provia 100F", 2, true, false, floatArrayOf(1f, 2f), false, false, false, "反转片 · 富士"),
        FotuFilmSpec("velvia50", "Velvia 50", 2, true, false, floatArrayOf(1f), true, false, false, "反转片 · 富士"),
        FotuFilmSpec("astia100f", "Astia 100F", 2, true, false, floatArrayOf(1f, 2f), false, false, false, "反转片 · 富士"),
        FotuFilmSpec("ektachromee100", "Ektachrome E100", 2, true, false, floatArrayOf(1f), true, false, false, "反转片 · 柯达"),
        FotuFilmSpec("kodachrome25", "Kodachrome 25", 2, true, false, floatArrayOf(), true, false, false, "反转片 · 柯达"),
        FotuFilmSpec("kodachrome64", "Kodachrome 64", 2, true, false, floatArrayOf(), true, false, false, "反转片 · 柯达"),
        FotuFilmSpec("kodachrome200", "Kodachrome 200", 2, true, false, floatArrayOf(), true, false, false, "反转片 · 柯达"),
        FotuFilmSpec("agfachrome50", "Agfachrome RSX II 50", 2, true, false, floatArrayOf(-1f, 1f, 2f), true, false, false, "反转片 · 爱克发"),
        FotuFilmSpec("agfachrome100", "Agfachrome RSX II 100", 2, true, false, floatArrayOf(-1f, 1f, 2f), true, false, false, "反转片 · 爱克发"),
        FotuFilmSpec("agfachrome200", "Agfachrome RSX II 200", 2, true, false, floatArrayOf(-1f, 1f, 2f), true, false, false, "反转片 · 爱克发"),
        FotuFilmSpec("lomochromemetropolis", "LomoChrome Metropolis", 2, false, false, floatArrayOf(1f, 2f), false, false, false, "色彩实验"),
        FotuFilmSpec("lomochromepurple", "LomoChrome Purple", 2, false, false, floatArrayOf(1f, 2f), false, false, false, "色彩实验"),
        FotuFilmSpec("lomochrometurquoise", "LomoChrome Turquoise", 2, false, false, floatArrayOf(1f, 2f), false, false, false, "色彩实验"),
        FotuFilmSpec("acros100", "Acros 100 II", 2, false, true, floatArrayOf(-1f, 1f), false, false, false, "黑白胶片"),
        FotuFilmSpec("trix400", "Tri-X 400", 2, false, true, floatArrayOf(2f, 3f), false, false, false, "黑白胶片"),
        FotuFilmSpec("tmax100", "T-MAX 100", 2, false, true, floatArrayOf(2f), false, false, false, "黑白胶片"),
        FotuFilmSpec("doublex5222", "Double-X 5222", 2, false, true, floatArrayOf(-2f, -1f, 2f, 3f), false, false, false, "黑白胶片"),
        FotuFilmSpec("hp5plus400", "HP5 Plus 400", 2, false, true, floatArrayOf(1f, 2f), false, false, false, "黑白胶片"),
        FotuFilmSpec("fp4plus125", "FP4 Plus 125", 2, false, true, floatArrayOf(-1.3333f, 0.6667f), false, false, false, "黑白胶片"),
        FotuFilmSpec("delta3200", "Delta 3200", 2, false, true, floatArrayOf(-2f, 1f, 2f), false, false, false, "黑白胶片"),
        FotuFilmSpec("instaxmini", "拍立得", 2, true, false, floatArrayOf(), false, false, true, "拍立得"),
    )

    val BY_ID: Map<String, FotuFilmSpec> = SPECS.associateBy { it.id }

    fun find(id: String): FotuFilmSpec = BY_ID[id] ?: SPECS.first()
}

internal class FotuCurve(
    var dMin: Double = 0.0,
    var gamma: Double = 0.0,
    var toe: Double = 0.0,
    var toeW: Double = 1.0,
    var sh: Double = 0.0,
    var shW: Double = 1.0,
    var hasSec: Boolean = false,
    var sGamma: Double = 0.0,
    var sToe: Double = 0.0,
    var sToeW: Double = 1.0,
    var sSh: Double = 0.0,
    var sShW: Double = 1.0,
    var sampled: Boolean = false,
    var x: DoubleArray = DoubleArray(0),
    var y: DoubleArray = DoubleArray(0),
    var m: DoubleArray = DoubleArray(0),
) {
    fun copy(): FotuCurve = FotuCurve(
        dMin, gamma, toe, toeW, sh, shW, hasSec, sGamma, sToe, sToeW, sSh, sShW,
        sampled, x.copyOf(), y.copyOf(), m.copyOf(),
    )

    fun computeSlopes() {
        val n = y.size
        m = DoubleArray(n)
        for (i in 1 until n - 1) {
            val h0 = x[i] - x[i - 1]
            val h1 = x[i + 1] - x[i]
            val d0 = (y[i] - y[i - 1]) / h0
            val d1 = (y[i + 1] - y[i]) / h1
            if (d0 * d1 > 0.0) {
                val w0 = 2.0 * h1 + h0
                val w1 = h1 + 2.0 * h0
                m[i] = (w0 + w1) / (w0 / d0 + w1 / d1)
            }
        }
    }

    fun shift(stops: Double, fog: Double) {
        toe += stops
        sh += stops
        dMin += fog
        if (sampled) {
            for (i in x.indices) {
                x[i] += stops
                y[i] += fog
            }
        }
        if (hasSec) {
            sToe += stops
            sSh += stops
        }
    }

    fun dMax(): Double {
        if (sampled) {
            var mx = Double.NEGATIVE_INFINITY
            for (v in y) if (v > mx) mx = v
            return mx
        }
        var d = dMin + gamma * (sh - toe)
        if (hasSec) d += sGamma * (sSh - sToe)
        return d
    }

    fun density(v: Double): Double {
        if (sampled) {
            if (v <= x[0]) return y[0]
            val last = x.size - 1
            if (v >= x[last]) return y[last]
            // binary search upper bound - 1
            var lo = 0
            var hi = last - 1
            while (lo < hi) {
                val mid = (lo + hi + 1) ushr 1
                if (x[mid] <= v) lo = mid else hi = mid - 1
            }
            val i = lo
            val x0 = x[i]
            val h = x[i + 1] - x0
            val t = ((v - x0) / h).coerceIn(0.0, 1.0)
            val y0 = y[i]
            val dl = y[i + 1] - y0
            val a = h * m[i]
            val b = h * m[i + 1]
            return y0 + t * (a + t * (3.0 * dl - 2.0 * a - b + t * (-2.0 * dl + a + b)))
        }
        val t = toeW * softplus((v - toe) / toeW)
        val s = shW * softplus((v - sh) / shW)
        var out = dMin + gamma * (t - s).coerceIn(0.0, sh - toe)
        if (hasSec) {
            val t2 = sToeW * softplus((v - sToe) / sToeW)
            val s2 = sShW * softplus((v - sSh) / sShW)
            out += sGamma * (t2 - s2).coerceIn(0.0, sSh - sToe)
        }
        return out
    }

    fun logExposureForDensity(target: Double): Double {
        var lo = if (sampled) x[0] else toe - 6.0
        var hi = if (sampled) x[x.size - 1] else sh + 6.0
        repeat(60) {
            val mid = 0.5 * (lo + hi)
            if (density(mid) < target) lo = mid else hi = mid
        }
        return 0.5 * (lo + hi)
    }

    companion object {
        private fun softplus(z: Double): Double = if (z > 30.0) z else kotlin.math.ln(1.0 + exp(z))
    }
}

internal class FotuGrain(
    var strength: Double,
    val sizeMm: Double,
    val layerWeights: DoubleArray,
    val layerSizeRatio: DoubleArray,
    val luma: Double,
    val mottleShare: Double,
    val mottleRatio: Double,
    val law: Int,
    val profile: DoubleArray,    // 3 * 6
    val reversal: DoubleArray,   // 2
    var fog: Double,
    val readGross: Boolean,
) {
    fun copy() = FotuGrain(
        strength, sizeMm, layerWeights.copyOf(), layerSizeRatio.copyOf(), luma,
        mottleShare, mottleRatio, law, profile.copyOf(), reversal.copyOf(), fog, readGross,
    )
}

internal class FotuHalation(
    val sigmaMm: DoubleArray,   // 3
    val weights: DoubleArray,   // 3 * 3
    val matrix: DoubleArray,    // 3 * 3
) {
    fun copy() = FotuHalation(sigmaMm.copyOf(), weights.copyOf(), matrix.copyOf())
}

internal class FotuDonor(
    val sens: DoubleArray,          // 81
    var curve: FotuCurve,
    val inhibition: DoubleArray,    // 3
    val releaseGamma: Double,
) {
    fun copy() = FotuDonor(sens.copyOf(), curve.copy(), inhibition.copyOf(), releaseGamma)
}

internal class FotuReciprocity(
    val threshold: Double,
    val rate: Double,
    val through: Double,
    val weights: DoubleArray?,      // 3 or null
)

internal class FotuCondition(
    val stops: Double,
    val curves: List<FotuCurve>,
    val donorCurve: FotuCurve?,
)

internal class FotuStock(
    val id: String,
    val reversal: Boolean,
    val reflectionPrint: Boolean,
    val monochrome: Boolean,
    val paperCurve: FotuCurve?,
    val refSpec: DoubleArray,
    val sens: DoubleArray,          // 3 * 81
    val dye: DoubleArray,           // 3 * 81
    var minDensity: DoubleArray?,   // 81 or null
    var curves: List<FotuCurve>,
    val donor: FotuDonor?,
    val geometry: Boolean,
    val transmission: DoubleArray,  // 2
    val release: DoubleArray,       // 3
    val selfRetention: Double,
    val inhibition: DoubleArray,    // 3 * 3
    val releaseGamma: DoubleArray,  // 3
    val reciprocity: FotuReciprocity?,
    val nativePrint: String,
    val conditions: List<FotuCondition>,
    val grain: FotuGrain,
    val halation: FotuHalation,
    var cameraPreflash: Double = 0.0,
    var filterT: DoubleArray? = null,
    var filterGain: Double = 1.0,
) {
    fun clone(): FotuStock = FotuStock(
        id, reversal, reflectionPrint, monochrome,
        paperCurve?.copy(),
        refSpec.copyOf(), sens.copyOf(), dye.copyOf(),
        minDensity?.copyOf(),
        curves.map { it.copy() },
        donor?.copy(),
        geometry, transmission.copyOf(), release.copyOf(), selfRetention,
        inhibition.copyOf(), releaseGamma.copyOf(),
        reciprocity, nativePrint, conditions,
        grain.copy(), halation.copy(),
        cameraPreflash, filterT?.copyOf(), filterGain,
    )
}

internal class FotuPrintStock(
    val key: String,
    val process: String,
    val curves: List<FotuCurve>,
    val analyticalDyes: DoubleArray, // 3 * 81
    val dyes: DoubleArray,           // 3 * 81
    val sens: DoubleArray,           // 3 * 81
    val lad: DoubleArray?,
    val sensAboveMin: Boolean,
    val trim: DoubleArray,
) {
    val projected: Boolean get() = process == "releasePrintFilm"
    val positiveWorking: Boolean get() = process == "positivePaper"
}

internal class FotuLensFilter(
    val id: String,
    val name: String,
    val transmittance: DoubleArray, // 81
)

internal class FotuData private constructor(
    val digest: String,
    val xbar: DoubleArray,
    val ybar: DoubleArray,
    val zbar: DoubleArray,
    val d65: DoubleArray,
    val statusA: DoubleArray,       // 3 * 81
    val d50: DoubleArray,
    val xenon: DoubleArray,
    val enlarger3200: DoubleArray,
    val daylight6504: DoubleArray,
    val tungsten2856: DoubleArray,
    val planck3200: DoubleArray,
    val kodakDyes: DoubleArray,     // 3 * 81
    val edgeAnalytical: DoubleArray,
    val edgeDyes: DoubleArray,
    val edgeSens: DoubleArray,      // 3 * 81
    val priorDim: Int,
    val priorBands: Int,
    val priorAnchor: Double,
    val prior: FloatArray,          // 3 * dim * dim * bands
    val stocks: Map<String, FotuStock>,
    val stockOrder: List<String>,
    val prints: Map<String, FotuPrintStock>,
    val printOrder: List<String>,
    val filters: List<FotuLensFilter>,
) {
    companion object {
        const val ASSET_BIN = "film/fotufilm/fotufilm.bin"
        const val ASSET_CATALOG = "film/fotufilm/catalog.json"
        const val N_BANDS = 81

        val PRINT_LABELS: Map<String, String> = linkedMapOf(
            "ektacolor-edge" to "Kodak Ektacolor Edge 相纸",
            "crystal-archive" to "Fujicolor Crystal Archive 相纸",
            "endura-premier" to "Kodak Endura Premier 相纸",
            "vision-2383" to "Kodak Vision 2383 发行正片",
            "vision-2393" to "Kodak Vision 2393 发行正片",
            "eterna-cp" to "Fujifilm Eterna-CP 发行正片",
            "exr-5386" to "Kodak EXR 5386 发行正片",
            "eterna-cp-3521xd" to "Fujifilm Eterna-CP 3521XD",
            "agfa-cp30" to "Agfa CP30 发行正片",
            "ilfochrome-cps-1k" to "Ilfochrome CPS.1K 反转相纸",
            "ilfochrome-clm-1k" to "Ilfochrome CLM.1K 反转相纸",
        )

        fun decode(bytes: ByteArray): FotuData {
            require(bytes.size >= 12 && bytes.copyOf(8).toString(Charsets.US_ASCII) == "FOTUFILM") {
                "Invalid fotufilm.bin magic"
            }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            buf.position(8)
            val ver = buf.int
            require(ver == 3) { "Unsupported fotufilm data version: $ver" }

            val digestBytes = MessageDigest.getInstance("SHA-1").digest(bytes)
            val digest = digestBytes.take(8).joinToString("") { "%02x".format(it) }

            fun flag(): Boolean = buf.int != 0
            fun arr(): DoubleArray {
                val n = buf.int
                return DoubleArray(n) { buf.double }
            }
            fun rows(count: Int): DoubleArray {
                val a = arr()
                require(a.size == count * N_BANDS) { "Expected ${count * N_BANDS} bands, got ${a.size}" }
                return a
            }
            fun text(): String {
                val n = buf.int
                val dst = ByteArray(n)
                buf.get(dst)
                return dst.toString(Charsets.UTF_8)
            }
            fun curve(): FotuCurve {
                val c = FotuCurve(
                    dMin = buf.double,
                    gamma = buf.double,
                    toe = buf.double,
                    toeW = buf.double,
                    sh = buf.double,
                    shW = buf.double,
                    hasSec = flag(),
                )
                if (c.hasSec) {
                    c.sGamma = buf.double
                    c.sToe = buf.double
                    c.sToeW = buf.double
                    c.sSh = buf.double
                    c.sShW = buf.double
                }
                c.sampled = flag()
                if (c.sampled) {
                    c.x = arr()
                    c.y = arr()
                    c.computeSlopes()
                }
                return c
            }

            val xbar = arr(); val ybar = arr(); val zbar = arr(); val d65 = arr()
            val statusA = rows(3)
            val d50 = arr(); val xenon = arr(); val enlarger3200 = arr()
            val daylight6504 = arr(); val tungsten2856 = arr(); val planck3200 = arr()
            val kodakDyes = rows(3)
            val edgeAnalytical = rows(3); val edgeDyes = rows(3); val edgeSens = rows(3)

            val priorDim = buf.int
            val priorBands = buf.int
            val priorAnchor = buf.double
            val priorCnt = 3 * priorDim * priorDim * priorBands
            val prior = FloatArray(priorCnt) { buf.float }

            val stocks = linkedMapOf<String, FotuStock>()
            val stockOrder = mutableListOf<String>()
            val nStocks = buf.int
            repeat(nStocks) {
                val sid = text()
                val reversal = flag()
                val reflPrint = flag()
                val mono = flag()
                val paperCurve = if (mono) curve() else null
                val refSpec = arr()
                val sens = rows(3)
                val dye = rows(3)
                val minDensity = if (flag()) arr() else null
                val curves = List(3) { curve() }
                val donor = if (flag()) {
                    FotuDonor(arr(), curve(), arr(), buf.double)
                } else null
                val geometry = flag()
                val transmission: DoubleArray
                val release: DoubleArray
                val selfRet: Double
                val inhibition: DoubleArray
                if (geometry) {
                    transmission = arr()
                    release = arr()
                    selfRet = buf.double
                    inhibition = DoubleArray(9)
                } else {
                    transmission = doubleArrayOf(1.0, 1.0)
                    release = DoubleArray(3)
                    selfRet = 0.091
                    inhibition = arr()
                }
                val releaseGamma = arr()
                val reciprocity = if (flag()) {
                    val thr = buf.double
                    val rate = buf.double
                    val through = buf.double
                    val rw = if (flag()) arr() else null
                    FotuReciprocity(thr, rate, through, rw)
                } else null
                val nativePrint = text()
                val nCond = buf.int
                val conds = List(nCond) {
                    val stops = buf.double
                    val cc = List(3) { curve() }
                    val dc = if (flag()) curve() else null
                    FotuCondition(stops, cc, dc)
                }
                val g = FotuGrain(
                    strength = buf.double, sizeMm = buf.double,
                    layerWeights = arr(), layerSizeRatio = arr(),
                    luma = buf.double, mottleShare = buf.double, mottleRatio = buf.double, law = buf.int,
                    profile = arr(), reversal = arr(), fog = buf.double, readGross = flag(),
                )
                val h = FotuHalation(
                    sigmaMm = arr(), weights = arr(), matrix = arr(),
                )
                stocks[sid] = FotuStock(
                    sid, reversal, reflPrint, mono, paperCurve, refSpec, sens, dye, minDensity,
                    curves, donor, geometry, transmission, release, selfRet, inhibition, releaseGamma,
                    reciprocity, nativePrint, conds, g, h,
                )
                stockOrder += sid
            }

            val prints = linkedMapOf<String, FotuPrintStock>()
            val printOrder = mutableListOf<String>()
            repeat(buf.int) {
                val pkey = text()
                val pproc = text()
                val pcurves = List(3) { curve() }
                val pa = rows(3); val pd = rows(3); val psens = rows(3)
                val lad = if (flag()) arr() else null
                val sensAbove = flag()
                val trim = arr()
                prints[pkey] = FotuPrintStock(pkey, pproc, pcurves, pa, pd, psens, lad, sensAbove, trim)
                printOrder += pkey
            }

            val filters = List(buf.int) { FotuLensFilter(text(), text(), arr()) }
            require(!buf.hasRemaining()) { "Trailing bytes in fotufilm.bin: ${buf.remaining()}" }

            return FotuData(
                digest, xbar, ybar, zbar, d65, statusA, d50, xenon, enlarger3200,
                daylight6504, tungsten2856, planck3200, kodakDyes,
                edgeAnalytical, edgeDyes, edgeSens, priorDim, priorBands, priorAnchor, prior,
                stocks, stockOrder, prints, printOrder, filters,
            )
        }
    }
}
