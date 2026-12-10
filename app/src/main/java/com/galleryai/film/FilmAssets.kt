package com.galleryai.film

import android.content.Context
import android.util.LruCache
import java.io.File

/**
 * 胶片资产（assets/film/x100vi_*.bin）→ 可读文件 + 解码缓存。
 *
 * 为什么要落盘：`X100Look.load` 吃的是 `File`，而 assets 不能直接给 File；
 * 也不能每次渲染都 `assets.open(...).readBytes()`——一套 look 148KB，读二十几次
 * 在页面上会明显拖慢切换。
 *
 * 解码结果按 look 缓存（每套解出来约 400KB float），保留最近 [CACHE] 套：
 * 用户在胶片条上左右滑时，相邻几套命中缓存，切回上一套也不重解。
 */
object FilmAssets {

    private const val CACHE = 3
    private const val DIR = "film"
    private var typ240: LeicaM240Look? = null
    private var m10r: LeicaM10RLook? = null
    private var m10rWb: LeicaM10RWhiteBalance? = null
    private var m9: LeicaM9Look? = null
    private var m9Wb: LeicaM9WhiteBalance? = null
    private var typ240Wb: LeicaM240WhiteBalance? = null
    private var x2d: X2dLook? = null
    private var x2dAdobe: com.galleryai.dcp.DcpProfile? = null
    private var fotuData: FotuData? = null
    private var fotuCatalog: List<FotuFilmSpec>? = null

    @Synchronized
    internal fun loadTyp240(context: Context): LeicaM240Look =
        typ240 ?: context.assets.open(LeicaM240Look.ASSET).use { LeicaM240Look.decode(it.readBytes()) }
            .also { typ240 = it }

    @Synchronized
    internal fun loadTyp240Wb(context: Context): LeicaM240WhiteBalance =
        typ240Wb ?: context.assets.open(LeicaM240WhiteBalance.ASSET).use { LeicaM240WhiteBalance(it.readBytes()) }
            .also { typ240Wb = it }

    @Synchronized
    internal fun loadM10R(context: Context): LeicaM10RLook =
        m10r ?: context.assets.open(LeicaM10RLook.ASSET).use { LeicaM10RLook.decode(it.readBytes()) }
            .also { m10r = it }

    @Synchronized
    internal fun loadM10RWb(context: Context): LeicaM10RWhiteBalance =
        m10rWb ?: context.assets.open(LeicaM10RWhiteBalance.ASSET).use { LeicaM10RWhiteBalance(it.readBytes()) }
            .also { m10rWb = it }

    @Synchronized
    internal fun loadM9(context: Context): LeicaM9Look =
        m9 ?: context.assets.open(LeicaM9Look.ASSET).use { LeicaM9Look.decode(it.readBytes()) }
            .also { m9 = it }

    @Synchronized
    internal fun loadM9Wb(context: Context): LeicaM9WhiteBalance =
        m9Wb ?: context.assets.open(LeicaM9WhiteBalance.ASSET).use { LeicaM9WhiteBalance(it.readBytes()) }
            .also { m9Wb = it }

    @Synchronized
    internal fun loadX2d(context: Context): X2dLook =
        x2d ?: context.assets.open(X2dLook.ASSET).use { X2dLook.decode(it.readBytes()) }
            .also { x2d = it }

    @Synchronized
    internal fun loadX2dAdobe(context: Context): com.galleryai.dcp.DcpProfile =
        x2dAdobe ?: com.galleryai.dcp.DcpParser.parseAsset(context, X2dLook.ADOBE_DCP_ASSET, "hasselblad_x2d_adobe")
            .also { x2dAdobe = it }

    @Synchronized
    internal fun loadFotuFilm(context: Context): FotuData =
        fotuData ?: context.assets.open(FotuData.ASSET_BIN).use { FotuData.decode(it.readBytes()) }
            .also { fotuData = it }

    @Synchronized
    internal fun loadFotuCatalog(context: Context): List<FotuFilmSpec> {
        fotuCatalog?.let { return it }
        val text = context.assets.open(FotuData.ASSET_CATALOG).bufferedReader().readText()
        val films = org.json.JSONObject(text).getJSONArray("films")
        val out = ArrayList<FotuFilmSpec>(films.length())
        for (i in 0 until films.length()) {
            val o = films.getJSONObject(i)
            val arr = o.getJSONArray("pushes")
            val pushes = FloatArray(arr.length()) { j -> arr.getDouble(j).toFloat() }
            out += FotuFilmSpec(
                id = o.getString("id"),
                label = o.getString("label"),
                nativeCode = o.getInt("native"),
                positive = o.getBoolean("positive"),
                monochrome = o.getBoolean("monochrome"),
                pushes = pushes,
                hasDir = o.getBoolean("dir"),
                projected = o.getBoolean("projected"),
                reflection = o.getBoolean("reflection"),
                group = o.getString("group"),
            )
        }
        return out.also { fotuCatalog = it }
    }

    private const val ARRI_DISPLAY = "film/arri/display_sdr.bin"
    private var arriDisplay: ArriLut? = null
    /** 33³ fp32 每个约 431KB，留 3 套给左右滑动。 */
    private val arriLooks = object : LruCache<String, ArriLut>(3) {
        override fun sizeOf(key: String, value: ArriLut): Int = 1
    }

    @Synchronized
    internal fun loadArriDisplay(context: Context): ArriLut =
        arriDisplay ?: context.assets.open(ARRI_DISPLAY).use { ArriLut.decode(it.readBytes()) }
            .also { arriDisplay = it }

    /** ARRI Look Library：code 即 assets 内的 look_<code>.bin。 */
    @Synchronized
    internal fun loadArriLook(context: Context, code: String): ArriLut {
        arriLooks.get(code)?.let { return it }
        val lut = context.assets.open("film/arri/look_$code.bin").use { ArriLut.decode(it.readBytes()) }
        arriLooks.put(code, lut)
        return lut
    }

    private val llogLuts = object : LruCache<String, ArriLut>(2) {
        override fun sizeOf(key: String, value: ArriLut): Int = 1
    }

    /** 徕卡 L-Log→Rec.709 LUT：assets/film/llog/<look>.bin（ArriLut 格式）。 */
    @Synchronized
    internal fun loadLLog(context: Context, look: String): ArriLut {
        llogLuts.get(look)?.let { return it }
        val lut = try {
            context.assets.open("film/llog/$look.bin").use { ArriLut.decode(it.readBytes()) }
        } catch (_: java.io.FileNotFoundException) {
            throw IllegalStateException("缺少 L-Log 资产 film/llog/$look.bin；用 tools/llog/convert_luts.py 生成")
        }
        llogLuts.put(look, lut)
        return lut
    }

    private val cache = object : LruCache<String, X100Look>(CACHE) {
        override fun sizeOf(key: String, value: X100Look): Int = 1
    }

    /** 把 asset 拷到 cacheDir/film/（幂等：存在且长度一致就跳过）。 */
    @Synchronized
    fun lookFile(context: Context, look: FilmEngines.FilmLook): File {
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        val name = "x100vi_${look.asset}.bin"
        val dst = File(dir, name)
        if (dst.isFile && dst.length() > 0) return dst
        context.assets.open("film/$name").use { input ->
            dst.outputStream().use { input.copyTo(it) }
        }
        return dst
    }

    /** 解码（带 LRU 缓存）。 */
    fun load(context: Context, look: FilmEngines.FilmLook): X100Look {
        cache.get(look.asset)?.let { return it }
        val decoded = X100Look.load(lookFile(context, look))
        cache.put(look.asset, decoded)
        return decoded
    }

    fun clear() = cache.evictAll()
}
