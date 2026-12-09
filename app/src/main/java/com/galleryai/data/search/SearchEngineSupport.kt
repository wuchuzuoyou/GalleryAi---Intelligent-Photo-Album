package com.galleryai.data.search

import com.galleryai.ui.search.TimeQuery

/**
 * 本地搜索引擎底层分词、同义词扩展、复合查询解析与稳定文件指纹工具。
 * 纯 Kotlin 无 Android 依赖，可直接由 JVM 单元测试全量验证。
 */
object SearchTokenizer {

    private fun isCjk(c: Char): Boolean =
        c in '\u4E00'..'\u9FFF' || c in '\u3400'..'\u4DBF' || c in '\uF900'..'\uFAFF'

    /**
     * 生成供 SQLite FTS4 倒排索引使用的分词文本：
     * - 英文/数字按词边界切分（转小写）；
     * - 连续中文同时输出单字与二元字组（bigram），解决 SQLite 默认 `unicode61` 分词器
     *   把整段中文当成单个超长 token 导致无法命中子串的缺陷。
     */
    fun tokenizeForIndex(raw: String): String {
        if (raw.isBlank()) return ""
        val out = ArrayList<String>(raw.length)
        val asciiBuf = StringBuilder()
        val cjkBuf = StringBuilder()

        fun flushAscii() {
            if (asciiBuf.isNotEmpty()) {
                out += asciiBuf.toString().lowercase()
                asciiBuf.setLength(0)
            }
        }

        fun flushCjk() {
            if (cjkBuf.isEmpty()) return
            val s = cjkBuf.toString()
            for (i in s.indices) {
                out += s[i].toString()
                if (i + 1 < s.length) {
                    out += s.substring(i, i + 2)
                }
            }
            cjkBuf.setLength(0)
        }

        for (ch in raw) {
            when {
                isCjk(ch) -> {
                    flushAscii()
                    cjkBuf.append(ch)
                }
                ch.isLetterOrDigit() -> {
                    flushCjk()
                    asciiBuf.append(ch)
                }
                else -> {
                    flushAscii()
                    flushCjk()
                }
            }
        }
        flushAscii()
        flushCjk()
        return out.joinToString(" ")
    }

    /**
     * 将单个查询词转成 FTS4 `MATCH` 语法串（每个子词加前缀 `*` 并用空格连接代表 AND）。
     * 返回 null 表示查询词不含可索引的字母/数字/汉字。
     */
    fun buildFtsMatchQuery(term: String): String? {
        val tokens = tokenizeForIndex(term)
            .split(' ')
            .filter { it.isNotBlank() }
            .distinct()
        if (tokens.isEmpty()) return null
        // 中文既有单字也有 bigram 时，优先保留 2+ 字长 token 避免单字噪音过大；全单字时保留单字
        val multi = tokens.filter { it.length >= 2 }
        val chosen = if (multi.isNotEmpty()) multi else tokens
        return chosen.joinToString(" ") { t -> "\"$t\"*" }
    }
}

/** 媒体格式 / 属性分面筛选。 */
enum class SearchFacet {
    RAW,
    ULTRA_RAW,
    VIDEO,
    IMAGE,
    FAVORITES,
}

data class ParsedSearchQuery(
    val normalizedRaw: String,
    val timeRange: TimeQuery.TimeRange?,
    val facets: Set<SearchFacet>,
    val freeTerms: List<String>,
)

object SearchQueryParser {

    private val WHITESPACE = Regex("\\s+")

    private val RAW_TOKENS = setOf("raw", "dng", ".dng", "底片", "原片")
    private val ULTRA_RAW_TOKENS = setOf("ultraraw", "ultra_raw", "超级raw")
    private val VIDEO_TOKENS = setOf("视频", "video", "录像", "短片", "影片")
    private val PHOTO_TOKENS = setOf("照片", "图片", "photo", "image")
    private val FAV_TOKENS = setOf("收藏", "喜欢", "个人收藏", "favorite", "favorites")

    fun parse(rawQuery: String, nowMs: Long = System.currentTimeMillis()): ParsedSearchQuery {
        val normalized = rawQuery.trim()
            .replace('－', '-')
            .replace('．', '.')
            .replace('／', '/')
            .replace('：', ':')
        if (normalized.isEmpty()) {
            return ParsedSearchQuery("", null, emptySet(), emptyList())
        }
        val time = TimeQuery.parse(normalized, nowMs)
        val afterTime = (time?.rest ?: normalized).trim()
        val rawTokens = if (afterTime.isEmpty()) emptyList() else afterTime.split(WHITESPACE).filter { it.isNotBlank() }

        val facets = LinkedHashSet<SearchFacet>()
        val freeTerms = ArrayList<String>(rawTokens.size)
        for (tok in rawTokens) {
            val lower = tok.lowercase()
            when {
                lower in ULTRA_RAW_TOKENS -> facets += SearchFacet.ULTRA_RAW
                lower in RAW_TOKENS -> facets += SearchFacet.RAW
                lower in VIDEO_TOKENS -> facets += SearchFacet.VIDEO
                lower in PHOTO_TOKENS -> facets += SearchFacet.IMAGE
                lower in FAV_TOKENS -> facets += SearchFacet.FAVORITES
                else -> freeTerms += tok
            }
        }
        return ParsedSearchQuery(
            normalizedRaw = normalized,
            timeRange = time,
            facets = facets,
            freeTerms = freeTerms,
        )
    }
}

/**
 * 中英文语义同义词扩展表（让日常口语描述也能命中 ML Kit 中英标签与文件名/相册）。
 */
object SearchSynonyms {

    private val GROUPS: List<List<String>> = listOf(
        listOf("猫", "猫咪", "小猫", "喵星人", "cat", "kitten", "feline"),
        listOf("狗", "狗狗", "小狗", "汪星人", "犬", "dog", "puppy", "canine"),
        listOf("美食", "食物", "吃的", "餐食", "美味", "料理", "food", "dish", "meal", "cuisine"),
        listOf("风景", "风光", "自然", "山水", "landscape", "nature", "scenery"),
        listOf("日落", "夕阳", "晚霞", "黄昏", "落日", "sunset", "dusk"),
        listOf("日出", "朝阳", "清晨", "sunrise", "dawn"),
        listOf("海", "海边", "大海", "沙滩", "海岸", "海洋", "ocean", "sea", "beach", "coast"),
        listOf("山", "高山", "山峰", "登山", "mountain", "hill", "peak"),
        listOf("夜", "夜景", "夜晚", "夜间", "星空", "night", "nightscape"),
        listOf("人像", "人物", "自拍", "肖像", "人脸", "portrait", "selfie", "person", "face", "human"),
        listOf("花", "鲜花", "花朵", "花卉", "植物", "flower", "blossom", "petal", "plant"),
        listOf("树", "森林", "树林", "树木", "tree", "forest", "wood"),
        listOf("云", "蓝天", "天空", "云朵", "sky", "cloud"),
        listOf("建筑", "高楼", "城市", "街景", "街道", "building", "architecture", "city", "street", "urban"),
        listOf("车", "汽车", "轿车", "跑车", "车辆", "car", "vehicle", "automobile"),
        listOf("截图", "截屏", "screenshot", "screenshots"),
        listOf("文档", "文字", "票据", "发票", "截图", "document", "text", "receipt", "paper"),
        listOf("水", "湖", "河", "倒影", "water", "lake", "river", "reflection"),
        listOf("咖啡", "饮品", "奶茶", "茶", "coffee", "cafe", "drink", "beverage"),
        listOf("雪", "雪景", "冬天", "snow", "winter"),
    )

    private val index: Map<String, Set<String>> = buildMap {
        for (group in GROUPS) {
            val lowerGroup = group.map { it.lowercase() }.toSet()
            for (word in lowerGroup) {
                val existing = get(word)
                put(word, if (existing != null) existing + lowerGroup else lowerGroup)
            }
        }
    }

    /** 返回查询词本身及所有同义词（小写，含自身）。 */
    fun expand(term: String): List<String> {
        val t = term.trim().lowercase()
        if (t.isEmpty()) return emptyList()
        val exact = index[t]
        if (exact != null) return exact.toList()
        // 部分匹配同义组里的中文关键词（例如搜"夕阳下"命中"夕阳"组）
        val partial = index.entries
            .firstOrNull { (k, _) -> k.length >= 2 && t.contains(k) }
            ?.value
        return if (partial != null) (partial + t).distinct() else listOf(t)
    }
}

/** 生成用于跨 MediaStore ID 变化后重关联索引的文件指纹。 */
fun mediaFingerprint(displayName: String, size: Long, sortTs: Long): String =
    "$displayName|$size|$sortTs"
