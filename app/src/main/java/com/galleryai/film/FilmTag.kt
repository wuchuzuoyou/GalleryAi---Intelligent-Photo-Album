package com.galleryai.film

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 成片「识别点」：**写进照片元数据，不烧像素**。
 *
 * 与徕卡一瞬同一套机制——那张胶囊是相册*认出*来的，不是画上去的：
 *  - 导出时把引擎 / 胶片 / 参数 / 源 RAW 写进 XMP（`GalleryAIFilm` 命名空间）；
 *  - 浏览时读到标记 → 查看器底部显示 `FUJI X100VI` 胶囊，并可点回去继续调参；
 *  - 原图一个像素都不改，用户拿去别处也不会有我们的水印。
 *
 * 双通道写入（`TAG_XMP` 为主，`TAG_USER_COMMENT` 兜底）：部分机型/相册会重写 XMP，
 * 但 EXIF UserComment 很少被动，两者任一存在即可识别。
 */
object FilmTag {

    /** XMP 命名空间：固定在版本里，换版本换命名空间即可让旧标记失效。 */
    private const val NS = "https://galleryai.app/ns/film/1.0/"

    private const val KEY_ENGINE = "Engine"
    private const val KEY_LOOK = "Look"
    private const val KEY_PARAMS = "Params"
    private const val KEY_SOURCE = "Source"

    /** UserComment 兜底前缀。 */
    private const val UC_PREFIX = "GalleryAIFilm"

    data class Info(
        val engineId: String,
        val lookId: String,
        val params: String,
        /** 源 RAW 的 content uri（可能已失效；失效则只显示不跳转）。 */
        val source: String?,
        val sourceName: String? = null,
        val format: String? = null,
    ) {
        val engine: FilmEngines.FilmEngine get() = FilmEngines.byId(engineId)
        val look: FilmEngines.FilmLook?
            get() = engine.looks.firstOrNull { it.asset == lookId } ?: engine.looks.firstOrNull()
        val isJtl get() = engineId == FilmEngines.JTL.id
        val engineTitle get() = if (isJtl) FilmEngines.JTL.displayName else engine.displayName
        val accent get() = if (isJtl) FilmEngines.JTL.accent else engine.accent
        val lookLabel get() = if (isJtl) FilmEngines.JTL.looks.firstOrNull { it.id == lookId }?.label else look?.label

        /** `k=v;k=v` → [FilmEngineParams]（编解码统一在 [FilmEngineParams.decode]）。 */
        fun toParams(): FilmEngineParams = FilmEngineParams.decode(params, lookId, engineId = engineId)

        companion object {
            fun encodeParams(p: FilmEngineParams): String = p.encode()
        }
    }

    /**
     * 写入标记。返回是否至少写成功一路。
     *
     * @param savedUri `ImageUtils.saveBitmap` 落库后返回的 uri
     */
    fun write(
        context: Context,
        savedUri: Uri,
        engine: FilmEngines.FilmEngine,
        look: FilmEngines.FilmLook,
        params: FilmEngineParams,
        sourceUri: Uri?,
    ): Boolean {
        val packet = xmpPacket(Info(engine.id, look.asset, Info.encodeParams(params), sourceUri?.toString()))
        val userComment =
            "$UC_PREFIX:${engine.id}:${look.asset}:${Info.encodeParams(params)}"

        var ok = false
        runCatching {
            context.contentResolver.openFileDescriptor(savedUri, "rw")?.use { pfd ->
                val exif = ExifInterface(pfd.fileDescriptor)
                exif.setAttribute(ExifInterface.TAG_XMP, packet)
                exif.setAttribute(
                    ExifInterface.TAG_USER_COMMENT,
                    // UserComment 的字符集前缀，ExifInterface 写 ASCII 时不加也能读回
                    userComment,
                )
                exif.saveAttributes()
                ok = true
            }
        }.onFailure { android.util.Log.w("FilmTag", "write xmp failed", it) }

        if (!ok) {
            // 退路：只写 UserComment（XMP 段被相册重写时的兜底）
            runCatching {
                context.contentResolver.openFileDescriptor(savedUri, "rw")?.use { pfd ->
                    val exif = ExifInterface(pfd.fileDescriptor)
                    exif.setAttribute(ExifInterface.TAG_USER_COMMENT, userComment)
                    exif.saveAttributes()
                    ok = true
                }
            }
        }
        return ok
    }

    internal fun xmpPacket(info: Info): String = buildString {
        fun field(name: String, value: String?) {
            if (value != null) {
                val escaped = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                append("<gaf:$name>$escaped</gaf:$name>")
            }
        }
        append("""<x:xmpmeta xmlns:x="adobe:ns:meta/">""")
        append("""<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">""")
        append("""<rdf:Description rdf:about="" xmlns:gaf="$NS">""")
        field(KEY_ENGINE, info.engineId)
        field(KEY_LOOK, info.lookId)
        field(KEY_PARAMS, info.params)
        field(KEY_SOURCE, info.source)
        field("SourceName", info.sourceName)
        field("Format", info.format)
        append("</rdf:Description></rdf:RDF></x:xmpmeta>")
    }

    /** 读取标记（同步，IO 线程用）。 */
    fun read(context: Context, uri: Uri): Info? = runCatching {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            val exif = ExifInterface(pfd.fileDescriptor)
            val xmp = exif.getAttribute(ExifInterface.TAG_XMP)
            if (!xmp.isNullOrBlank()) parseXmp(xmp)?.let { return@use it }
            val uc = exif.getAttribute(ExifInterface.TAG_USER_COMMENT)
            parseUserComment(uc)
        }
    }.getOrNull()

    internal fun parseXmp(xmp: String): Info? {
        fun tag(name: String): String? = Regex(
            "<gaf:$name>(.*?)</gaf:$name>", RegexOption.DOT_MATCHES_ALL,
        ).find(xmp)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
            ?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&amp;", "&")

        val engine = tag(KEY_ENGINE) ?: return null
        // 命名空间必须是我们自己的版本，避免误认第三方同名字段
        if (!xmp.contains(NS)) return null
        return Info(
            engineId = engine,
            lookId = tag(KEY_LOOK).orEmpty(),
            params = tag(KEY_PARAMS).orEmpty(),
            source = tag(KEY_SOURCE),
            sourceName = tag("SourceName"),
            format = tag("Format"),
        )
    }

    private fun parseUserComment(uc: String?): Info? {
        if (uc.isNullOrBlank()) return null
        val body = uc.substringAfter(UC_PREFIX + ":", "")
        if (body.isEmpty()) return null
        val parts = body.split(":", limit = 3)
        if (parts.size < 3) return null
        return Info(
            engineId = parts[0],
            lookId = parts[1],
            params = parts[2],
            source = null,
        )
    }
}

/**
 * 组合期读取标记（带进程内缓存，网格滚动不会反复开文件）。
 *
 * 与 `rememberLeicaMoment` 同形：先给缓存值避免闪烁，再异步刷新一次。
 */
@Composable
fun rememberFilmTag(uri: Uri?, displayName: String, mediaType: com.galleryai.data.MediaType): FilmTag.Info? {
    if (uri == null || mediaType != com.galleryai.data.MediaType.IMAGE) return null
    val key = uri.toString()
    val cached = FilmTagCache.get(key)
    val context = LocalContext.current
    // ⚠️ produceState 的 state 是 remember 无 key 的：换 uri 时旧值会留在里面。
    // 所以每轮 producer 第一件事就是 `value = cached`（按新 key 重置），
    // 且**不能**在读取前因为"上一张有值"就 return——那会让标记永远停在上一张
    // （真机 bug：切图后胶囊不消失，直到关查看器）。
    val state by produceState<FilmTag.Info?>(initialValue = cached, key1 = key) {
        value = cached
        if (cached == null) {
            val info = withContext(Dispatchers.IO) { FilmTag.read(context, uri) }
            if (info != null) FilmTagCache.put(key, info)
            value = info
        }
    }
    return state
}

/** 进程内小缓存（标记是静态数据，落盘后不会再变）。 */
internal object FilmTagCache {
    private val map = object : android.util.LruCache<String, FilmTag.Info>(256) {}

    fun get(key: String): FilmTag.Info? = map.get(key)
    fun put(key: String, info: FilmTag.Info) = map.put(key, info)
    fun invalidate(key: String) = map.remove(key)
}
