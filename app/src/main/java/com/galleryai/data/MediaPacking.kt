package com.galleryai.data

import com.galleryai.data.MediaStoreScanner.MediaItem

/**
 * 拼贴挡(自适应 justified)行打包——照片页与分块逻辑共用的纯函数层。
 *
 * v3.6.1 密度重调:1.8(≈每行 2 张大图)时代两张 4:3 即成行,相机照片
 * 绝大多数是 4:3/3:2,整屏几乎全是"两张就换行"的超大行——改为 3.4
 * (谷歌相册观感:4:3/3:2 普遍 3 张/行,16:9 宽幅 2 张/行,竖图 3 张/行)。
 */
internal const val MOSAIC_ROW_TARGET = 2.15f
internal const val MOSAIC_MAX_PER_ROW = 3     // 每行最多几张(竖图行最多 3 张,横竖混排 2 张为主)
internal const val MIN_ITEM_ASPECT = 0.62f    // 单图比例下限(钳制只作用于排版,配合 Crop 不留边)
internal const val MAX_ITEM_ASPECT = 2.5f     // 单图比例上限(超宽横图单行主视觉展示)
internal const val MERGE_LEFTOVER_BELOW = 1.2f // 旧贪心行尾合并阈值(保留兼容测试)

/**
 * 天尾行高上限(以"等效行宽高比下限"表达):尾行高 = 行宽 ÷ max(宽高比和, 4.0)。
 * 单张竖图/长截图的天尾按自然比例渲染时,高度 = 行宽 ÷ 0.6(钳制下限)——
 * 一张图占一两屏高(真机实测 2400px);写成 coerceAtMost 会只压宽行、
 * 管不住窄行(v3.6.1 首版踩坑)。语义:**尾行永不超过 行宽/4 高**,
 * 与普通行(和 ≥3.4 → 高 ≤ 行宽/3.4)视觉连续,右侧自然留空。
 */
internal const val MOSAIC_TAIL_MIN_ASPECT = 2.15f

/**
 * 照片页布局挡位 → 每行网格列数。`-1` = 拼贴(自适应 justified),其余 = 方格挡列数。
 *
 * **这是唯一真源**:分块的"一块 = 恰好一行"(`groupToChunks`)与渲染的
 * `packUniform` 都必须读它。
 *
 * v4.7.0 把列数从 4/5 放大到 3/4 时,只改了 UI 侧的 `PHOTO_LAYOUT_LADDER`,
 * VM 里 `dayBuf.chunked(if (ladder == 1) 4 else 5)` 这行硬编码没跟着动 →
 * 块被切成 4 张(3 列挡)或 5 张(4 列挡),却按 3/4 列渲染,于是**每一块**的
 * 尾部都多出一行"1 张 + 大片空白"(2026-11-06 用户截图反馈的"异常分行")。
 * 教训:凡是"分块几何"和"渲染几何"各写一份的地方,改了一处必然错位。
 */
val PHOTO_LAYOUT_COLUMNS = listOf(-1, 3, 4)

/** 照片用于拼贴排版的有效宽高比(未知按 1:1,极端比例钳制)。 */
internal fun itemAspect(item: MediaItem): Float {
    if (item.width <= 0 || item.height <= 0) return 1f
    return (item.width.toFloat() / item.height).coerceIn(MIN_ITEM_ASPECT, MAX_ITEM_ASPECT)
}

/**
 * 谷歌相册式自适应打包(纯函数,JVM 可测):按宽高比累计凑满一行,
 * 行尾零头并入上一行(上限与大小都允许时)。
 */
internal fun <T> packRowsByAspect(
    items: List<T>,
    aspectOf: (T) -> Float,
    target: Float,
    maxPerRow: Int,
    mergeBelow: Float,
): List<List<T>> {
    if (items.isEmpty()) return emptyList()
    val rows = mutableListOf<List<T>>()
    var cur = mutableListOf<T>()
    var sum = 0f
    for (item in items) {
        cur += item
        sum += aspectOf(item)
        // 凑满目标行宽,或达到每行张数上限,即成一行
        if (sum >= target || cur.size >= maxPerRow) {
            rows += cur
            cur = mutableListOf()
            sum = 0f
        }
    }
    if (cur.isNotEmpty()) {
        val leftover = cur.sumOf { aspectOf(it).toDouble() }.toFloat()
        if (rows.isNotEmpty() && leftover < mergeBelow &&
            rows.last().size + cur.size <= maxPerRow
        ) {
            rows[rows.lastIndex] = rows.last() + cur
        } else {
            rows += cur
        }
    }
    return rows
}

/** 拼贴打包(照片口径,PhotosScreen 渲染与快滚条几何共用同一实现)。 */
internal fun packRows(items: List<MediaItem>, target: Float = MOSAIC_ROW_TARGET): List<List<MediaItem>> =
    packRowsByAspect(items, ::itemAspect, target, MOSAIC_MAX_PER_ROW, MERGE_LEFTOVER_BELOW)

/**
 * 参照 Google 相册舒适视图的自适应拼贴打包:
 * 1. 按天使用一维 DP 最优断行(O(N)): 避免贪心产生 [3, 1] 孤儿行或挤窄 3 连横图,
 *    横图/混排倾向 2 张大预览, 竖图可 3 张成行, 超宽图(>=1.9)可独占主视觉行;
 * 2. 相邻非对称双图行(宽/窄 >= 1.35)自动错开宽图左右位置, 打破连续垂直对齐接缝。
 */
internal fun <T> packMosaicRowsByAspect(
    items: List<T>,
    aspectOf: (T) -> Float,
    target: Float = MOSAIC_ROW_TARGET,
    maxPerRow: Int = MOSAIC_MAX_PER_ROW,
): List<List<T>> {
    val n = items.size
    if (n == 0) return emptyList()
    val safeMax = maxPerRow.coerceAtLeast(1)
    val aspects = FloatArray(n) { i -> aspectOf(items[i]).coerceAtLeast(0.1f) }
    val dp = FloatArray(n + 1) { Float.POSITIVE_INFINITY }
    val choice = IntArray(n) { 1 }
    dp[n] = 0f

    for (i in (n - 1) downTo 0) {
        var sum = 0f
        val maxEnd = (i + safeMax).coerceAtMost(n)
        for (j in (i + 1)..maxEnd) {
            sum += aspects[j - 1]
            val count = j - i
            val isTail = (j == n)
            var cost = (sum - target) * (sum - target)
            if (sum > 2.95f) {
                val excess = sum - 2.95f
                cost += excess * excess * 4.0f
            }
            if (count == 1) {
                if (!isTail && sum < 1.9f) {
                    val gap = 1.9f - sum
                    cost += 0.8f + gap * gap * 6.0f
                } else if (isTail && sum < 1.6f) {
                    val gap = 1.6f - sum
                    cost += gap * gap * 1.5f
                }
            }
            val total = cost + dp[j]
            if (total < dp[i]) {
                dp[i] = total
                choice[i] = count
            }
        }
    }

    val rawRows = ArrayList<List<T>>()
    var pos = 0
    while (pos < n) {
        val count = choice[pos].coerceIn(1, n - pos)
        rawRows += items.subList(pos, pos + count).toList()
        pos += count
    }

    var lastHeavyLeft: Boolean? = null
    return rawRows.map { row ->
        if (row.size != 2) return@map row
        val a0 = aspectOf(row[0]).coerceAtLeast(0.1f)
        val a1 = aspectOf(row[1]).coerceAtLeast(0.1f)
        val ratio = maxOf(a0, a1) / minOf(a0, a1)
        if (ratio < 1.35f) return@map row
        val heavyLeft = a0 > a1
        val wantHeavyLeft = lastHeavyLeft?.let { !it } ?: heavyLeft
        lastHeavyLeft = wantHeavyLeft
        if (heavyLeft != wantHeavyLeft) listOf(row[1], row[0]) else row
    }
}

/** 照片拼贴最优行打包(供 LibraryViewModel 分块与 PhotosScreen 兜底共用)。 */
internal fun packMosaicRows(items: List<MediaItem>, target: Float = MOSAIC_ROW_TARGET): List<List<MediaItem>> =
    packMosaicRowsByAspect(items, ::itemAspect, target, MOSAIC_MAX_PER_ROW)

/** 按预计算的每行张数切片, 保证分块渲染与 FastScroller 高度估算 100% 一致。 */
internal fun <T> sliceRowsBySizes(items: List<T>, rowSizes: List<Int>): List<List<T>> {
    if (items.isEmpty() || rowSizes.isEmpty()) return emptyList()
    val out = ArrayList<List<T>>(rowSizes.size)
    var idx = 0
    for (sz in rowSizes) {
        if (sz <= 0 || idx >= items.size) continue
        val end = (idx + sz).coerceAtMost(items.size)
        out += items.subList(idx, end)
        idx = end
    }
    if (idx < items.size) {
        out += items.subList(idx, items.size)
    }
    return out
}

/**
 * 行对齐分块(v3.6.1 的关键不变量):把整天打包好的行依次装进块,
 * 块内照片数不超过 [chunkSize]、且**绝不把一行拆到两个块**。
 *
 * 为什么必须行对齐:行是 ChunkSection 内的一个 Row,结构上不可能跨
 * LazyGrid 条目(块);若块边界切在行中间,块尾必然出现被拉伸的短行
 * ——"很多只有两张(或一张)就换行"的分块成因。行对齐后,
 * packRows(chunk.items) 与整天打包结果完全一致(贪心边界重合)。
 */
internal fun <T> groupRowsIntoChunks(rows: List<List<T>>, chunkSize: Int): List<List<T>> {
    val out = mutableListOf<List<T>>()
    var buf = mutableListOf<T>()
    for (row in rows) {
        if (buf.isNotEmpty() && buf.size + row.size > chunkSize) {
            out += buf
            buf = mutableListOf()
        }
        buf += row
    }
    if (buf.isNotEmpty()) out += buf
    return out
}
