package com.galleryai.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore

enum class MediaType { IMAGE, VIDEO }

/**
 * MediaProvider 暂时不可用（卷未挂载 / provider 正在重建 / binder 对端死亡）。
 *
 * 这是**可预期的瞬态状态**：MediaProvider OOM 重启后，`external_primary` 在重建完成前
 * 不存在，任何查询都会抛 `IllegalArgumentException: Volume external_primary not found`。
 * 以前它直接冒泡到协程外，进程被杀（真机 30 秒内 6 次）。现在统一收敛成这个类型，
 * 由 [MediaRepository] 做退避与熔断。
 */
class MediaProviderUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * MediaStore 媒体扫描器,沿用 MIUI 相册扫描器设计(原 ComposeAI 项目验证过):
 *
 * - 双水印增量扫描(date_added + generation_modified):同时捕获新增和原位修改;
 * - 只扫描已落定的记录(is_pending = 0),跳过写了一半的文件;
 * - 回收站(is_trashed)里的条目不进媒体库;
 * - 每文件验收门:最小体积、隐藏文件、缩略图残留全部拒绝;
 * - 水印只在扫描成功后推进。
 *
 * 泛化支持 Images + Video 两张表:两表 id 独立自增可能撞号,
 * 一切以 uri 为唯一键。
 */
class MediaStoreScanner(private val resolver: android.content.ContentResolver) {

    data class MediaItem(
        val id: Long,
        val uri: Uri,
        val displayName: String,
        val dateAdded: Long,     // 秒,MediaStore 惯例(=文件入库/落盘时刻)
        val dateModified: Long,  // 秒
        val size: Long,
        val mimeType: String,
        val mediaType: MediaType,
        val durationMs: Long,    // 仅视频,图片为 0
        val bucketId: Long,
        val bucketName: String,
        val width: Int = 0,      // 像素宽(API 29+ 可得;0 = 未知)
        val height: Int = 0,     // 像素高(0 = 未知)
        val dateTakenMs: Long = 0, // 毫秒,EXIF 拍摄时间;0 = 未知
    ) {
        /**
         * 拍摄时间优先的时间轴(秒)。云相册恢复/网盘同步的照片 date_added
         * 是"落盘时刻"(实测 9239 张同批导入),按它排序会把整批照片堆到
         * 同一天——排序与日期分组一律用本字段。
         */
        val sortTs: Long
            get() = if (dateTakenMs > 0) dateTakenMs / 1000 else dateAdded
    }

    data class ScanWatermark(
        val lastDateAdded: Long = 0L,
        val lastDateModified: Long = 0L,
        val lastGeneration: Long = 0L,
    )

    data class ScanResult(
        val items: List<MediaItem>,
        val watermark: ScanWatermark,
        /** 本页读到的最后一个（最小）`_id`；分页游标用，0 = 没有更多。 */
        val lastId: Long = 0,
    )

    /**
     * 全量扫描：**按 `_id` 倒序分页**（keyset，每页 [PAGE_SIZE] 条），避免一次性把 3.8 万条
     * 记录压进 MediaProvider 的 cursor window。结果按 `_id` 倒序返回，调用方自行按时间排序。
     *
     * 2026-12-05（vc266）：真机 3.8 万条场景下 MediaProvider 峰值 558MB 后 OOM，
     * 分页是降压的第一步；页间用 `_id < lastId` 而不是 OFFSET，深层翻页不会越来越慢。
     */
    fun scanFull(type: MediaType, limit: Int = Int.MAX_VALUE): ScanResult {
        val items = ArrayList<MediaItem>(minOf(limit, 4096))
        var wm = ScanWatermark()
        var beforeId: Long? = null
        while (items.size < limit) {
            val page = queryInternal(
                type = type,
                limit = minOf(PAGE_SIZE, limit - items.size),
                from = null,
                prev = wm,
                useGeneration = true,
                beforeId = beforeId,
            )
            if (page.items.isEmpty()) break
            items += page.items
            wm = ScanWatermark(
                lastDateAdded = maxOf(wm.lastDateAdded, page.watermark.lastDateAdded),
                lastDateModified = maxOf(wm.lastDateModified, page.watermark.lastDateModified),
                lastGeneration = maxOf(wm.lastGeneration, page.watermark.lastGeneration),
            )
            // 用"读到的最后一行的 id"推进游标：被 accept() 过滤掉的行也算前进，
            // 否则整页都被过滤时会原地打转
            if (page.lastId <= 0L) break
            beforeId = page.lastId
        }
        return ScanResult(items, wm)
    }

    /**
     * 增量扫描:只查 [from] 之后新增/变化的条目。
     * 平台不认 generation_modified 列时退化为纯时间戳查询。
     */
    fun scanIncremental(type: MediaType, from: ScanWatermark, limit: Int = Int.MAX_VALUE): ScanResult {
        return try {
            queryInternal(type, limit = limit, from = from, prev = from, useGeneration = true)
        } catch (e: android.database.sqlite.SQLiteException) {
            // 只有“列不存在/表结构变化”才值得退化；卷不可用重试也是白试（以前这里把
            // IllegalArgumentException 一起吞了，第二次查询再抛，等于没兜住）
            queryInternal(type, limit = limit, from = from, prev = from, useGeneration = false)
        }
    }

    /**
     * [uris] 里哪些还可见(未删除、未进回收站、未 pending),
     * 用于清理消失的条目,对应 CleanFileTask(§6.2)。
     */
    fun existingUris(type: MediaType, uris: Collection<Uri>): Set<Uri> {
        if (uris.isEmpty()) return emptySet()
        val found = HashSet<Uri>()
        val collection = collectionOf(type)
        uris.map { ContentUris.parseId(it) }.chunked(100).forEach { chunk ->
            val selection = StringBuilder("_id IN (${chunk.joinToString(",") { "?" }})")
            val args = chunk.map(Long::toString).toMutableList()
            selection.append(" AND is_pending = 0 AND is_trashed = 0")
            try {
                resolver.query(
                    collection,
                    arrayOf("_id"),
                    selection.toString(),
                    args.toTypedArray(),
                    null,
                )?.use { c ->
                    while (c.moveToNext()) found += ContentUris.withAppendedId(collection, c.getLong(0))
                }
            } catch (_: Exception) {
                // 扫描中途权限被收回:保留现有列表而不是清空
                found.addAll(uris)
            }
        }
        return found
    }

    private fun collectionOf(type: MediaType): Uri = when (type) {
        MediaType.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        MediaType.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    }

    private fun queryInternal(
        type: MediaType,
        limit: Int,
        from: ScanWatermark?,
        prev: ScanWatermark,
        useGeneration: Boolean,
        beforeId: Long? = null,
    ): ScanResult {
        val collection = collectionOf(type)
        val projection = mutableListOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.BUCKET_ID,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
        )
        if (type == MediaType.VIDEO) {
            projection += MediaStore.Video.Media.DURATION
        }
        val selection = mutableListOf<String>()
        val args = mutableListOf<String>()

        if (from != null) {
            // 双水印:新增看时间,原位修改看 mtime/generation
            selection += "(date_added >= ? OR date_modified > ?)"
            args += from.lastDateAdded.toString()
            args += from.lastDateModified.toString()
        }
        // 宽高:照片页自适应拼贴布局(justified)需要宽高比
        projection += MediaStore.MediaColumns.IS_PENDING
        projection += MediaStore.MediaColumns.WIDTH
        projection += MediaStore.MediaColumns.HEIGHT
        // 拍摄时间(EXIF):云同步照片的 date_added 是落盘时刻,排序须用拍摄时间
        projection += MediaStore.MediaColumns.DATE_TAKEN
        // 方向:带旋转 EXIF 的照片 MediaStore 宽高是**未旋转**的原始值,
        // 读取时按 90/270 交换成显示方向宽高(高像素相机竖拍照片在查看器
        // 按 aspectRatio(横比例)排版、显示只剩一半大小的根因,2026-09-25)
        projection += MediaStore.MediaColumns.ORIENTATION
        // §4.2:绝不扫还在写的记录
        selection += "is_pending = 0"
        selection += "is_trashed = 0"
        if (from != null && useGeneration) {
            // MediaProvider 的隐藏计数列,MIUI 同款技巧
            projection += "generation_modified"
            selection[0] = "(date_added >= ? OR date_modified > ? OR generation_modified > ?)"
            args += from.lastGeneration.toString()
        }

        if (beforeId != null) {
            selection += "_id < ?"
            args += beforeId.toString()
        }
        val sortOrder = if (beforeId != null) "_id DESC" else "date_added DESC, _id DESC"
        val cursor = try {
            resolver.query(
                collection,
                projection.toTypedArray(),
                if (selection.isEmpty()) null else selection.joinToString(" AND "),
                if (args.isEmpty()) null else args.toTypedArray(),
                sortOrder,
            )
        } catch (e: IllegalArgumentException) {
            throw MediaProviderUnavailableException("MediaStore 卷不可用: ${e.message}", e)
        } catch (e: android.os.DeadObjectException) {
            throw MediaProviderUnavailableException("MediaProvider 进程已退出", e)
        } catch (e: SecurityException) {
            throw MediaProviderUnavailableException("媒体读取权限被收回", e)
        } catch (e: android.database.sqlite.SQLiteException) {
            throw e
        } ?: return ScanResult(emptyList(), prev)

        val items = ArrayList<MediaItem>()
        var minId = Long.MAX_VALUE
        var maxAdded = prev.lastDateAdded
        var maxModified = prev.lastDateModified
        var maxGeneration = prev.lastGeneration

        cursor.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val iAdded = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val iMod = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val iMime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val iBucketId = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_ID)
            val iBucketName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            val iDuration = if (type == MediaType.VIDEO)
                c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION) else -1
            val iGen = if (useGeneration) c.getColumnIndex("generation_modified") else -1

            while (c.moveToNext() && items.size < limit) {
                val id = c.getLong(iId)
                if (id < minId) minId = id
                val name = c.getString(iName)
                val added = c.getLong(iAdded)
                val modified = c.getLong(iMod)
                val size = c.getLong(iSize)
                val mime = c.getString(iMime) ?: ""
                val duration = if (iDuration >= 0) c.getLong(iDuration) else 0L
                val generation = if (iGen >= 0) c.getLong(iGen) else 0L

                if (!accept(name, size, mime, type)) continue

                val iW = c.getColumnIndex(MediaStore.MediaColumns.WIDTH)
                val iH = c.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
                val iTaken = c.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
                val iOri = c.getColumnIndex(MediaStore.MediaColumns.ORIENTATION)
                var dispW = if (iW >= 0) c.getInt(iW).coerceAtLeast(0) else 0
                var dispH = if (iH >= 0) c.getInt(iH).coerceAtLeast(0) else 0
                if (iOri >= 0 && (c.getInt(iOri) == 90 || c.getInt(iOri) == 270)) {
                    val t = dispW; dispW = dispH; dispH = t
                }

                items += MediaItem(
                    id = id,
                    uri = ContentUris.withAppendedId(collection, id),
                    displayName = name,
                    dateAdded = added,
                    dateModified = modified,
                    size = size,
                    mimeType = mime,
                    mediaType = type,
                    durationMs = duration,
                    bucketId = c.getLong(iBucketId),
                    bucketName = c.getString(iBucketName) ?: "未命名相册",
                    width = dispW,
                    height = dispH,
                    dateTakenMs = if (iTaken >= 0) c.getLong(iTaken).coerceAtLeast(0) else 0,
                )
                if (added > maxAdded) maxAdded = added
                if (modified > maxModified) maxModified = modified
                if (generation > maxGeneration) maxGeneration = generation
            }
        }

        return ScanResult(
            items,
            ScanWatermark(maxAdded, maxModified, maxGeneration),
            if (minId == Long.MAX_VALUE) 0L else minId,
        )
    }

    private fun accept(name: String?, size: Long, mime: String, type: MediaType): Boolean {
        if (name == null || name.startsWith(".")) return false   // 隐藏文件
        if (name.endsWith(".thumbnail")) return false            // 缩略图残留
        val expectedPrefix = if (type == MediaType.IMAGE) "image/" else "video/"
        if (!mime.startsWith(expectedPrefix)) return false
        if (size < MIN_FILE_SIZE) return false                   // FILE_TOO_SMALL 门
        return true
    }

    companion object {
        /** 分页大小：800 条/页，3.8 万库约 48 页。 */
        private const val PAGE_SIZE = 800

        // 病态大库的安全网;正常扫描走全量（3.8 万实测，20k 会截断，抬到 20 万）
        const val HARD_CAP = 200_000
        private const val MIN_FILE_SIZE = 1024L

        private const val PREFS = "media_scanner"
        private const val KEY_LAST_ADDED = "last_images_scan_time"
        private const val KEY_LAST_MODIFIED = "last_images_date_modified"
        private const val KEY_LAST_GENERATION = "last_images_generation_modified"
        private const val KEY_V_LAST_ADDED = "last_videos_scan_time"
        private const val KEY_V_LAST_MODIFIED = "last_videos_date_modified"
        private const val KEY_V_LAST_GENERATION = "last_videos_generation_modified"

        fun loadWatermark(context: Context, type: MediaType): ScanWatermark {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val (a, m, g) = if (type == MediaType.IMAGE)
                Triple(KEY_LAST_ADDED, KEY_LAST_MODIFIED, KEY_LAST_GENERATION)
            else Triple(KEY_V_LAST_ADDED, KEY_V_LAST_MODIFIED, KEY_V_LAST_GENERATION)
            return ScanWatermark(
                lastDateAdded = p.getLong(a, 0L),
                lastDateModified = p.getLong(m, 0L),
                lastGeneration = p.getLong(g, 0L),
            )
        }

        fun saveWatermark(context: Context, type: MediaType, wm: ScanWatermark) {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val (a, m, g) = if (type == MediaType.IMAGE)
                Triple(KEY_LAST_ADDED, KEY_LAST_MODIFIED, KEY_LAST_GENERATION)
            else Triple(KEY_V_LAST_ADDED, KEY_V_LAST_MODIFIED, KEY_V_LAST_GENERATION)
            p.edit()
                .putLong(a, wm.lastDateAdded)
                .putLong(m, wm.lastDateModified)
                .putLong(g, wm.lastGeneration)
                .apply()
        }
    }
}
