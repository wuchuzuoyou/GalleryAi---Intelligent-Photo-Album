package com.galleryai.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import javax.inject.Singleton

/**
 * 收藏表。主键用 MediaStore uri 字符串而不是 _id:
 * Images/Video 两表 id 可能撞号,uri 全局唯一。
 */
@Entity(tableName = "favorites")
data class FavoriteEntity(
    @PrimaryKey val mediaUri: String,
    val addedAt: Long,
)

/**
 * 语义标签表(ML Kit 离线打标)。一张照片多个标签,复合主键去重。
 */
@Entity(tableName = "labels", primaryKeys = ["mediaUri", "label"])
data class LabelEntity(
    val mediaUri: String,
    val label: String,      // ML Kit 英文标签
    val labelZh: String,    // 中文对照(查 label_zh.json,查不到则同英文)
    val confidence: Float,
    val taggedAt: Long,
)

data class LabelCount(
    val label: String,
    val labelZh: String,
    val count: Int,
)

data class LabelHitRow(
    val mediaUri: String,
    val label: String,
    val labelZh: String,
    val confidence: Float,
)

/**
 * 媒体统一索引状态 + 摄影 EXIF 元数据表（v5 新增）：
 * 1. 记录 `labelDone` / `ocrDone` / `exifDone` 完结标记：哪怕模型返回 0 个标签或 0 段文字，
 *    也会落盘标记已完成，彻底避免升级/重启后对无标签或纯风景照片反复重跑；
 * 2. 存储 `fingerprint` (`displayName|size|sortTs`)：系统更新或 MediaStore 重建导致 `_id`
 *    变化时，可按内容指纹无损重关联历史标签与 OCR 文本；
 * 3. 存储轻量 EXIF 摄影字段（相机型号、等效焦段、光圈、ISO、RAW/UltraRAW），无需二次解图即可秒搜。
 */
@Entity(
    tableName = "media_index_state",
    indices = [Index(value = ["fingerprint"])],
)
data class MediaIndexStateEntity(
    @PrimaryKey val mediaUri: String,
    val fingerprint: String = "",
    val labelDone: Int = 0,
    val ocrDone: Int = 0,
    val exifDone: Int = 0,
    val cameraModel: String = "",
    val focalLengthMm: String = "",
    val aperture: String = "",
    val iso: String = "",
    val isRaw: Int = 0,
    val isUltraRaw: Int = 0,
    val updatedAt: Long = 0L,
)

/**
 * OCR 全文索引(一张照片一行,text = 识别出的全部文字以空格连接)。
 */
@Entity(tableName = "ocr_text")
data class OcrTextEntity(
    @PrimaryKey val mediaUri: String,
    val text: String,
    val indexedAt: Long,
)

/**
 * FTS4 全文倒排索引表（存储经 SearchTokenizer 切分的中文单字/二元组 + 英文数字词元）。
 */
@Fts4
@Entity(tableName = "ocr_fts")
data class OcrFtsEntity(
    val mediaUri: String,
    val tokens: String,
)

@Dao
interface FavoriteDao {

    @Query("SELECT mediaUri FROM favorites")
    fun favoriteIds(): Flow<List<String>>

    @Query("SELECT mediaUri FROM favorites")
    fun favoriteIdsOnce(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun add(favorite: FavoriteEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun addAll(favorites: List<FavoriteEntity>)

    @Query("DELETE FROM favorites WHERE mediaUri = :mediaUri")
    fun remove(mediaUri: String)

    @Query("DELETE FROM favorites WHERE mediaUri IN (:uris)")
    fun removeAll(uris: Collection<String>)
}

@Dao
interface LabelDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(labels: List<LabelEntity>)

    @Query("SELECT DISTINCT mediaUri FROM labels")
    suspend fun taggedUris(): List<String>

    @Query(
        "SELECT DISTINCT mediaUri FROM labels " +
            "WHERE labelZh LIKE '%' || :query || '%' OR label LIKE '%' || :query || '%'"
    )
    suspend fun searchUris(query: String): List<String>

    @Query(
        "SELECT mediaUri, label, labelZh, confidence FROM labels " +
            "WHERE labelZh LIKE '%' || :query || '%' OR label LIKE '%' || :query || '%' " +
            "ORDER BY confidence DESC LIMIT 1200"
    )
    suspend fun searchScored(query: String): List<LabelHitRow>

    @Query("SELECT * FROM labels WHERE mediaUri = :uri")
    suspend fun forUri(uri: String): List<LabelEntity>

    @Query("UPDATE labels SET mediaUri = :newUri WHERE mediaUri = :oldUri")
    suspend fun relinkUri(oldUri: String, newUri: String)

    @Query(
        "SELECT label, labelZh, COUNT(*) as count FROM labels " +
            "GROUP BY label ORDER BY count DESC LIMIT :limit"
    )
    fun topLabels(limit: Int = 40): Flow<List<LabelCount>>

    @Query("SELECT COUNT(*) FROM labels")
    suspend fun count(): Int

    @Query("SELECT COUNT(DISTINCT mediaUri) FROM labels")
    suspend fun distinctLabeledCount(): Int

    @Query("DELETE FROM labels WHERE mediaUri IN (:uris)")
    fun removeForUris(uris: Collection<String>)
}

@Dao
interface MediaIndexDao {

    @Query("SELECT * FROM media_index_state")
    suspend fun allStates(): List<MediaIndexStateEntity>

    @Query("SELECT mediaUri FROM media_index_state WHERE labelDone = 1")
    suspend fun labelDoneUris(): List<String>

    @Query("SELECT mediaUri FROM media_index_state WHERE ocrDone = 1")
    suspend fun ocrDoneUris(): List<String>

    @Query("SELECT mediaUri FROM media_index_state WHERE exifDone = 1")
    suspend fun exifDoneUris(): List<String>

    @Query("SELECT COUNT(*) FROM media_index_state WHERE labelDone = 1")
    suspend fun labelDoneCount(): Int

    @Query("SELECT COUNT(*) FROM media_index_state WHERE ocrDone = 1")
    suspend fun ocrDoneCount(): Int

    @Query("SELECT COUNT(*) FROM media_index_state WHERE exifDone = 1")
    suspend fun exifDoneCount(): Int

    @Query("SELECT * FROM media_index_state WHERE fingerprint != ''")
    suspend fun fingerprintedStates(): List<MediaIndexStateEntity>

    @Query("SELECT * FROM media_index_state WHERE mediaUri = :uri LIMIT 1")
    suspend fun getState(uri: String): MediaIndexStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: MediaIndexStateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(states: List<MediaIndexStateEntity>)

    @Transaction
    suspend fun markLabelDone(uri: String, fingerprint: String, now: Long) {
        val prev = getState(uri)
        if (prev == null) {
            upsert(
                MediaIndexStateEntity(
                    mediaUri = uri,
                    fingerprint = fingerprint,
                    labelDone = 1,
                    updatedAt = now,
                ),
            )
        } else {
            upsert(
                prev.copy(
                    fingerprint = fingerprint.ifBlank { prev.fingerprint },
                    labelDone = 1,
                    updatedAt = now,
                ),
            )
        }
    }

    @Transaction
    suspend fun markOcrDone(uri: String, fingerprint: String, now: Long) {
        val prev = getState(uri)
        if (prev == null) {
            upsert(
                MediaIndexStateEntity(
                    mediaUri = uri,
                    fingerprint = fingerprint,
                    ocrDone = 1,
                    updatedAt = now,
                ),
            )
        } else {
            upsert(
                prev.copy(
                    fingerprint = fingerprint.ifBlank { prev.fingerprint },
                    ocrDone = 1,
                    updatedAt = now,
                ),
            )
        }
    }

    @Transaction
    suspend fun updateExif(
        uri: String,
        fingerprint: String,
        cameraModel: String,
        focalLengthMm: String,
        aperture: String,
        iso: String,
        isRaw: Int,
        isUltraRaw: Int,
        now: Long,
    ) {
        val prev = getState(uri)
        upsert(
            (prev ?: MediaIndexStateEntity(mediaUri = uri)).copy(
                fingerprint = fingerprint.ifBlank { prev?.fingerprint.orEmpty() },
                exifDone = 1,
                cameraModel = cameraModel,
                focalLengthMm = focalLengthMm,
                aperture = aperture,
                iso = iso,
                isRaw = isRaw,
                isUltraRaw = isUltraRaw,
                updatedAt = now,
            ),
        )
    }

    @Query(
        "SELECT * FROM media_index_state WHERE exifDone = 1 AND (" +
            "cameraModel LIKE '%' || :q || '%' OR " +
            "focalLengthMm LIKE '%' || :q || '%' OR " +
            "aperture LIKE '%' || :q || '%' OR " +
            "iso LIKE '%' || :q || '%'" +
            ") LIMIT 1500"
    )
    suspend fun searchExif(q: String): List<MediaIndexStateEntity>

    @Query("DELETE FROM media_index_state WHERE mediaUri = :uri")
    suspend fun deleteUri(uri: String)

    @Query("DELETE FROM media_index_state WHERE mediaUri IN (:uris)")
    fun removeForUris(uris: Collection<String>)
}

/**
 * 搜索日志表:每次搜索记录一条,重搜同词只刷新时间戳。
 */
@Entity(tableName = "search_history")
data class SearchHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val query: String,
    val searchedAt: Long,
)

@Dao
interface SearchHistoryDao {

    @Query("SELECT * FROM search_history ORDER BY searchedAt DESC LIMIT :limit")
    fun recent(limit: Int = 12): Flow<List<SearchHistoryEntity>>

    @Insert
    fun insert(entry: SearchHistoryEntity)

    @Query("DELETE FROM search_history WHERE query = :query")
    fun deleteQuery(query: String)

    @Query("DELETE FROM search_history")
    fun clearAll()

    @Query(
        "DELETE FROM search_history WHERE id NOT IN " +
            "(SELECT id FROM search_history ORDER BY searchedAt DESC LIMIT 30)"
    )
    fun trim()
}

@Dao
interface OcrDao {
    @Query("SELECT * FROM ocr_text WHERE text LIKE '%' || :q || '%' LIMIT 600")
    suspend fun search(q: String): List<OcrTextEntity>

    @Query("SELECT * FROM ocr_text WHERE mediaUri IN (:uris)")
    suspend fun byUris(uris: List<String>): List<OcrTextEntity>

    @Query("SELECT * FROM ocr_text WHERE text != ''")
    suspend fun allNonEmpty(): List<OcrTextEntity>

    @Query("SELECT COUNT(*) FROM ocr_text WHERE text != ''")
    suspend fun nonEmptyCount(): Int

    @Query("SELECT COUNT(*) FROM ocr_text")
    suspend fun indexedCount(): Int

    @Query("SELECT mediaUri FROM ocr_text")
    suspend fun allIndexedUris(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(e: OcrTextEntity)

    @Query("UPDATE ocr_text SET mediaUri = :newUri WHERE mediaUri = :oldUri")
    suspend fun relinkUri(oldUri: String, newUri: String)

    @Query("DELETE FROM ocr_text WHERE mediaUri = :uri")
    suspend fun delete(uri: String)

    @Query("DELETE FROM ocr_text WHERE mediaUri IN (:uris)")
    fun removeForUris(uris: Collection<String>)
}

@Dao
interface OcrFtsDao {
    @Query("SELECT DISTINCT mediaUri FROM ocr_fts WHERE ocr_fts MATCH :matchQuery LIMIT 800")
    suspend fun searchMatch(matchQuery: String): List<String>

    @Query("SELECT COUNT(*) FROM ocr_fts")
    suspend fun count(): Int

    @Insert
    suspend fun insert(entry: OcrFtsEntity)

    @Insert
    suspend fun insertAll(entries: List<OcrFtsEntity>)

    @Query("DELETE FROM ocr_fts WHERE mediaUri = :uri")
    suspend fun deleteByUri(uri: String)

    @Query("DELETE FROM ocr_fts WHERE mediaUri IN (:uris)")
    fun deleteByUris(uris: Collection<String>)

    @Transaction
    suspend fun upsertTokens(uri: String, tokens: String) {
        deleteByUri(uri)
        if (tokens.isNotBlank()) {
            insert(OcrFtsEntity(mediaUri = uri, tokens = tokens))
        }
    }
}

@Database(
    entities = [
        FavoriteEntity::class,
        LabelEntity::class,
        SearchHistoryEntity::class,
        OcrTextEntity::class,
        MediaIndexStateEntity::class,
        OcrFtsEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
abstract class GalleryDatabase : RoomDatabase() {
    abstract fun favoriteDao(): FavoriteDao
    abstract fun labelDao(): LabelDao
    abstract fun searchHistoryDao(): SearchHistoryDao
    abstract fun ocrDao(): OcrDao
    abstract fun mediaIndexDao(): MediaIndexDao
    abstract fun ocrFtsDao(): OcrFtsDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `labels` (" +
                        "`mediaUri` TEXT NOT NULL, `label` TEXT NOT NULL, `labelZh` TEXT NOT NULL, " +
                        "`confidence` REAL NOT NULL, `taggedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`mediaUri`, `label`))"
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `search_history` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`query` TEXT NOT NULL, `searchedAt` INTEGER NOT NULL)"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ocr_text` (" +
                        "`mediaUri` TEXT NOT NULL, `text` TEXT NOT NULL, " +
                        "`indexedAt` INTEGER NOT NULL, PRIMARY KEY(`mediaUri`))"
                )
            }
        }

        /**
         * v5 无损升级：新建统一索引状态/EXIF 表与 FTS4 倒排表，
         * 并从旧版 `labels` 与 `ocr_text` 自动回填完成状态，确保升级后已建索引零丢失。
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `media_index_state` (" +
                        "`mediaUri` TEXT NOT NULL, `fingerprint` TEXT NOT NULL, " +
                        "`labelDone` INTEGER NOT NULL, `ocrDone` INTEGER NOT NULL, `exifDone` INTEGER NOT NULL, " +
                        "`cameraModel` TEXT NOT NULL, `focalLengthMm` TEXT NOT NULL, " +
                        "`aperture` TEXT NOT NULL, `iso` TEXT NOT NULL, " +
                        "`isRaw` INTEGER NOT NULL, `isUltraRaw` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`mediaUri`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_index_state_fingerprint` " +
                        "ON `media_index_state` (`fingerprint`)"
                )
                db.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `ocr_fts` " +
                        "USING FTS4(`mediaUri` TEXT NOT NULL, `tokens` TEXT NOT NULL)"
                )
                db.execSQL(
                    "INSERT OR IGNORE INTO `media_index_state` (" +
                        "`mediaUri`, `fingerprint`, `labelDone`, `ocrDone`, `exifDone`, " +
                        "`cameraModel`, `focalLengthMm`, `aperture`, `iso`, `isRaw`, `isUltraRaw`, `updatedAt`) " +
                        "SELECT mediaUri, '', 1, 0, 0, '', '', '', '', 0, 0, MAX(taggedAt) " +
                        "FROM `labels` GROUP BY mediaUri"
                )
                db.execSQL(
                    "INSERT OR IGNORE INTO `media_index_state` (" +
                        "`mediaUri`, `fingerprint`, `labelDone`, `ocrDone`, `exifDone`, " +
                        "`cameraModel`, `focalLengthMm`, `aperture`, `iso`, `isRaw`, `isUltraRaw`, `updatedAt`) " +
                        "SELECT mediaUri, '', 0, 1, 0, '', '', '', '', 0, 0, indexedAt FROM `ocr_text`"
                )
                db.execSQL(
                    "UPDATE `media_index_state` SET `ocrDone` = 1 " +
                        "WHERE `mediaUri` IN (SELECT `mediaUri` FROM `ocr_text`)"
                )
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object DataModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): GalleryDatabase =
        Room.databaseBuilder(context, GalleryDatabase::class.java, "galleryai.db")
            .addMigrations(
                GalleryDatabase.MIGRATION_1_2,
                GalleryDatabase.MIGRATION_2_3,
                GalleryDatabase.MIGRATION_3_4,
                GalleryDatabase.MIGRATION_4_5,
            )
            .fallbackToDestructiveMigrationOnDowngrade()
            .build()

    @Provides
    fun provideFavoriteDao(db: GalleryDatabase): FavoriteDao = db.favoriteDao()

    @Provides
    fun provideLabelDao(db: GalleryDatabase): LabelDao = db.labelDao()

    @Provides
    fun provideSearchHistoryDao(db: GalleryDatabase): SearchHistoryDao = db.searchHistoryDao()

    @Provides
    fun provideOcrDao(db: GalleryDatabase): OcrDao = db.ocrDao()

    @Provides
    fun provideMediaIndexDao(db: GalleryDatabase): MediaIndexDao = db.mediaIndexDao()

    @Provides
    fun provideOcrFtsDao(db: GalleryDatabase): OcrFtsDao = db.ocrFtsDao()
}
