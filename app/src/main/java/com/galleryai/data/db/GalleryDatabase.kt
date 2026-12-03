package com.galleryai.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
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

    /** 清理指向已删除媒体的孤儿收藏。 */
    @Query("DELETE FROM favorites WHERE mediaUri IN (:uris)")
    fun removeAll(uris: Collection<String>)
}

@Dao
interface LabelDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(labels: List<LabelEntity>)

    /** 已打标的 uri,用于增量跳过。 */
    @Query("SELECT DISTINCT mediaUri FROM labels")
    suspend fun taggedUris(): List<String>

    /** 中英文模糊匹配,返回命中媒体 uri。 */
    @Query(
        "SELECT DISTINCT mediaUri FROM labels " +
            "WHERE labelZh LIKE '%' || :query || '%' OR label LIKE '%' || :query || '%'"
    )
    suspend fun searchUris(query: String): List<String>

    @Query(
        "SELECT label, labelZh, COUNT(*) as count FROM labels " +
            "GROUP BY label ORDER BY count DESC LIMIT :limit"
    )
    fun topLabels(limit: Int = 40): Flow<List<LabelCount>>

    @Query("SELECT COUNT(*) FROM labels")
    suspend fun count(): Int

    /** 已打标的照片数(按媒体去重),用于搜索页的索引进度展示。 */
    @Query("SELECT COUNT(DISTINCT mediaUri) FROM labels")
    suspend fun distinctLabeledCount(): Int

    /** 清理指向已删除媒体的孤儿标签。 */
    @Query("DELETE FROM labels WHERE mediaUri IN (:uris)")
    fun removeForUris(uris: Collection<String>)
}

/**
 * 搜索日志表:每次搜索记录一条,重搜同词只刷新时间戳。
 * "每次打开都能找到想要的东西"的记忆层——最近搜索一键直达。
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

    /** 只保留最近 30 条,防止无限膨胀。 */
    @Query(
        "DELETE FROM search_history WHERE id NOT IN " +
            "(SELECT id FROM search_history ORDER BY searchedAt DESC LIMIT 30)"
    )
    fun trim()
}

@Database(
    entities = [FavoriteEntity::class, LabelEntity::class, SearchHistoryEntity::class, OcrTextEntity::class],
    version = 4,
    exportSchema = true,
)
abstract class GalleryDatabase : RoomDatabase() {
    abstract fun favoriteDao(): FavoriteDao
    abstract fun labelDao(): LabelDao
    abstract fun searchHistoryDao(): SearchHistoryDao
    abstract fun ocrDao(): OcrDao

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

        /** v3.9.3:OCR 全文索引表(小米相册 Lucene 方案的等价实现——端侧识别 + 本地检索)。 */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ocr_text` (" +
                        "`mediaUri` TEXT NOT NULL, `text` TEXT NOT NULL, " +
                        "`indexedAt` INTEGER NOT NULL, PRIMARY KEY(`mediaUri`))"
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
            .addMigrations(GalleryDatabase.MIGRATION_1_2, GalleryDatabase.MIGRATION_2_3, GalleryDatabase.MIGRATION_3_4)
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
}


/**
 * OCR 全文索引(一张照片一行,text = 识别出的全部文字以空格连接):
 * 小米相册用 Lucene + IKAnalyzer 建全文索引,本实现等价的轻量版——
 * 端侧 ML Kit 中文识别 + Room LIKE 检索(库规模上万级,LIKE 完全够用,
 * 且省掉 4MB+ 的 Lucene/分词器依赖)。
 */
@Entity(tableName = "ocr_text")
data class OcrTextEntity(
    @PrimaryKey val mediaUri: String,
    val text: String,
    val indexedAt: Long,
)

@Dao
interface OcrDao {
    /** 关键词检索(含匹配即可,后续在内存里按分词命中数打分排序)。 */
    @Query("SELECT * FROM ocr_text WHERE text LIKE '%' || :q || '%' LIMIT 600")
    suspend fun search(q: String): List<OcrTextEntity>

    @Query("SELECT COUNT(*) FROM ocr_text")
    suspend fun indexedCount(): Int

    @Query("SELECT mediaUri FROM ocr_text")
    suspend fun allIndexedUris(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(e: OcrTextEntity)

    @Query("DELETE FROM ocr_text WHERE mediaUri = :uri")
    suspend fun delete(uri: String)
}
