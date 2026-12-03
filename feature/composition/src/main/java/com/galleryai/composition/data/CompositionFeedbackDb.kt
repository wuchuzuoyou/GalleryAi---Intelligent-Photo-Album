package com.galleryai.composition.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * 建议采纳闭环(A1):分析事件 + 采纳事件两张表。
 *
 * 分析事件 = 每次完整分析一条(采纳率的分母);采纳事件 = 用户在裁剪页保存
 * 一条(分子),带 matched 建议的元数据。后续用这两张表做逻辑回归,
 * 反推 composite 轴权重与 NIMA/规则融合系数——权重调优从此有裁判。
 *
 * 独立于 app 的 galleryai.db:composition 是可复用 feature 模块,
 * 遥测跟着模块走,宿主无需关心。
 */
@Entity(tableName = "analysis_events")
data class AnalysisEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val imageUri: String,
    val scene: String,             // 题材(SceneType.displayName)
    val candidateCount: Int,       // 生成候选数
    val scoredCount: Int,          // 完成评分数(掉级后 < candidateCount)
    val suggestionCount: Int,      // 最终展示的建议数(含 AI)
    val overallScore: Int,         // 原图校准综合分 0-100
    val nimaAvailable: Boolean,
    val durationMs: Long,
    val topSuggestionLabels: String, // Top3 建议标签,逗号分隔(如 "4:3,3:2,16:9")
    val createdAt: Long,
)

@Entity(tableName = "adoption_events")
data class AdoptionEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val analysisId: Long,          // 关联 analysis_events.id;会话丢失时 -1
    val imageUri: String,
    val source: String,            // "local" / "ai" / "manual"
    val aspectLabel: String,       // 匹配建议的画幅标签;手动裁剪为空串
    val rotationDegrees: Float,
    val cropLeft: Float,
    val cropTop: Float,
    val cropRight: Float,
    val cropBottom: Float,         // 用户实际保存的框(可能与建议略有出入)
    val nimaScore: Float,
    val composite: Float,          // 规则 composite(0..1)
    val overallScore: Int,         // 建议的校准综合分;手动裁剪 0
    val modified: Boolean,         // 保存框与建议框是否相同(0.02 容差)
    // ---- S8 埋点:保存时的影调选择(未选 LUT 为 null;强度 0..1) ----
    val lutId: String? = null,
    val lutStrength: Float? = null,
    val savedAt: Long,
)

@Dao
interface AnalysisEventDao {
    @Insert
    suspend fun insert(event: AnalysisEventEntity): Long

    @Query("SELECT COUNT(*) FROM analysis_events")
    suspend fun count(): Int
}

@Dao
interface AdoptionEventDao {
    @Insert
    suspend fun insert(event: AdoptionEventEntity)

    @Query("SELECT COUNT(*) FROM adoption_events")
    suspend fun count(): Int

    /** 明确采纳了建议(含微调)的保存次数;manual = 用户纯手调,不算建议采纳。 */
    @Query("SELECT COUNT(*) FROM adoption_events WHERE source != 'manual'")
    suspend fun adoptedCount(): Int

    /** 采纳率粗算:采纳数 / 分析数。UI/调试用,正式回归用导出数据离线算。 */
    @Query(
        "SELECT (SELECT COUNT(*) FROM adoption_events) * 1.0 / " +
            "(SELECT COUNT(*) FROM analysis_events)"
    )
    suspend fun adoptionRate(): Float?

    /** 影调维度聚合(P1-1 埋点消费):每条 LUT 的采纳次数/平均强度/最近使用。 */
    @Query(
        "SELECT lutId, COUNT(*) AS count, AVG(lutStrength) AS avgStrength, " +
            "MAX(savedAt) AS lastAt FROM adoption_events " +
            "WHERE lutId IS NOT NULL GROUP BY lutId ORDER BY count DESC"
    )
    suspend fun lutStats(): List<LutAdoptionStat>

    /** 最近 N 条采纳的影调(P1-4 多样性降权→P1-1④ 时间衰减)。 */
    @Query(
        "SELECT DISTINCT lutId FROM adoption_events " +
            "WHERE lutId IS NOT NULL ORDER BY savedAt DESC LIMIT 3"
    )
    suspend fun recentLutIds(): List<String>

    /** 带时间戳的最近采纳(P1-1④):衰减权重按 Δdays 计算,替代固定 0.9。 */
    @Query(
        "SELECT lutId AS lutId, MAX(savedAt) AS lastAt FROM adoption_events " +
            "WHERE lutId IS NOT NULL GROUP BY lutId ORDER BY lastAt DESC LIMIT 3"
    )
    suspend fun recentAdoptions(): List<RecentAdoption>

    /** 采纳配对(P1-1):与 lut_impressions 按 (lutId, imageUri) 配对得 CTR 分子。 */
    @Query(
        "SELECT DISTINCT lutId AS lutId, imageUri AS imageUri FROM adoption_events " +
            "WHERE lutId IS NOT NULL"
    )
    suspend fun adoptedPairs(): List<AdoptedPair>
}

/** 影调采纳聚合行(lutStats 查询结果,字段名与 SQL 别名对应)。 */
data class LutAdoptionStat(
    val lutId: String,
    val count: Int,
    val avgStrength: Float,
    val lastAt: Long,
)

// ==================== LUT 影调库(v3):管理状态 + 用户导入 ====================

/**
 * LUT 管理状态(对内置目录(LutCatalog,当前 80 条)与用户导入的 LUT 一视同仁):
 * - hidden:从推荐池剔除(内置的"删除"语义 = 隐藏,可恢复);
 * - weightMultiplier:推荐权重倍率 0.5x~3.0x,乘进推荐分(用户"强化优先级")。
 * 没有对应行的 LUT = 默认状态(可见/权重 1.0)。
 */
@Entity(tableName = "lut_overrides")
data class LutOverrideEntity(
    @PrimaryKey val lutId: String,
    val hidden: Boolean = false,
    val weightMultiplier: Float = 1.0f,
    val updatedAt: Long = 0,
)

/**
 * 用户导入的 .cube LUT。导入即自动进入处理流水线:
 * 解析(.cube 文本) → 重采样到 33³ → 生成 PNG 拼图 → 端上探针画像(暖偏/饱和/
 * 肤色ΔE/攻击性→强度上限)+ 输入域判别 → status=ready 自动进推荐池;
 * 失败(对数域/解析失败/单色)→ status=failed + statusReason。
 */
@Entity(tableName = "user_luts")
data class UserLutEntity(
    @PrimaryKey val id: String,          // "user_" + 短哈希
    val displayName: String,
    val cubePath: String,                // 私有目录原始 .cube
    val tilePath: String,                // 生成的 33³ PNG 拼图
    val fileSha1: String,
    val size: Int,                       // 格网维度(统一 33)
    val importedAt: Long,
    val status: String,                  // "processing" / "ready" / "failed"
    val statusReason: String,            // 失败原因(对数域/解析失败/…)
    val profileJson: String,             // LutProfile 画像字段的 JSON(ready 时非空)
)

@Dao
interface LutOverrideDao {
    @Query("SELECT * FROM lut_overrides")
    suspend fun getAll(): List<LutOverrideEntity>

    @Query("SELECT * FROM lut_overrides WHERE lutId = :lutId")
    suspend fun get(lutId: String): LutOverrideEntity?

    @Query(
        "INSERT OR REPLACE INTO lut_overrides (lutId, hidden, weightMultiplier, updatedAt) " +
            "VALUES (:lutId, :hidden, :weight, :updatedAt)"
    )
    suspend fun upsert(lutId: String, hidden: Boolean, weight: Float, updatedAt: Long)

    @Query("DELETE FROM lut_overrides WHERE lutId = :lutId")
    suspend fun delete(lutId: String)
}

@Dao
interface UserLutDao {
    @Insert
    suspend fun insert(lut: UserLutEntity)

    @Query("SELECT * FROM user_luts ORDER BY importedAt DESC")
    suspend fun getAll(): List<UserLutEntity>

    @Query("SELECT * FROM user_luts WHERE status = 'ready'")
    suspend fun getReady(): List<UserLutEntity>

    @Query("SELECT COUNT(*) FROM user_luts")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM user_luts WHERE fileSha1 = :sha1")
    suspend fun countBySha1(sha1: String): Int

    @Query("UPDATE user_luts SET status = :status, statusReason = :reason, profileJson = :profileJson WHERE id = :id")
    suspend fun updateStatus(id: String, status: String, reason: String, profileJson: String)

    @Query("DELETE FROM user_luts WHERE id = :id")
    suspend fun delete(id: String)
}

// ==================== LUT 曝光埋点(v4,P1-1 反馈去偏) ====================

/**
 * LUT 曝光记录(P1-1):推荐列表展示过一次 = 一行。**(imageUri, lutId) 唯一**——
 * 同一张图同一 LUT 只记首次,翻页/重算不重复计数,曝光才是"被看到的机会"。
 *
 * CTR = 采纳 / 曝光,奖励"被选中的比例"而非"被曝光的次数"(P1-1 核心):
 * 展示 200 次采纳 10 次(CTR 5%)不该比展示 6 次采纳 4 次(CTR 67%)权重更高。
 * scene 记录曝光时的题材——同一 LUT 在人像与风光上的偏好可能相反,按桶条件化。
 */
@Entity(
    tableName = "lut_impressions",
    indices = [androidx.room.Index(value = ["imageUri", "lutId"], unique = true)],
)
data class LutImpressionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val imageUri: String,
    val lutId: String,
    val rank: Int,              // 当时排第几(1-based)
    val scene: String,          // 曝光时的题材(SceneType.name,条件化分桶用)
    val matchScore: Float,
    val aiBoost: Float,         // 0 = 非 AI 命中
    val shownAt: Long,
)

/** 采纳配对(去重后):(imageUri, lutId)——与曝光表按 imageUri 配对得 CTR 分子。 */
data class AdoptedPair(val lutId: String, val imageUri: String)

/** 最近采纳(lutId, lastAt)——时间衰减多样性用(P1-1④)。 */
data class RecentAdoption(val lutId: String, val lastAt: Long)

@Dao
interface LutImpressionDao {
    /** 同 (imageUri, lutId) 唯一索引 + IGNORE = 天然"只记首次"。 */
    @Insert(onConflict = androidx.room.OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(e: LutImpressionEntity)

    @Query("SELECT COUNT(*) FROM lut_impressions")
    suspend fun count(): Int

    /** 冷启动开关的分母(P1-1⑤):总量 < MIN_IMPRESSIONS 时反馈整体关闭。 */
    @Query("SELECT COUNT(DISTINCT imageUri) FROM lut_impressions")
    suspend fun distinctImageCount(): Int

    /** 全量拉取做 CTR 聚合(行数 = 图数 × 3,几百~几千,Kotlin 侧聚合毫秒级)。 */
    @Query("SELECT * FROM lut_impressions")
    suspend fun getAll(): List<LutImpressionEntity>

    /** 保留策略:只留最近 90 天(方案风险栏,防表无限增长)。 */
    @Query("DELETE FROM lut_impressions WHERE shownAt < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long)
}

@Entity(tableName = "personal_preference")
data class PersonalPreferenceEntity(
    @PrimaryKey val id: Int = 0,
    val weightsJson: String,
    val pairCount: Int,
    val updatedAt: Long,
)

@Dao
interface PersonalPreferenceDao {
    @Query("SELECT * FROM personal_preference WHERE id = 0 LIMIT 1")
    suspend fun get(): PersonalPreferenceEntity?

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PersonalPreferenceEntity)

    @Query("DELETE FROM personal_preference")
    suspend fun clear()
}

@Database(
    entities = [
        AnalysisEventEntity::class,
        AdoptionEventEntity::class,
        LutOverrideEntity::class,
        UserLutEntity::class,
        LutImpressionEntity::class,
        PersonalPreferenceEntity::class,
    ],
    version = 5,
    exportSchema = false,
)
abstract class CompositionFeedbackDatabase : RoomDatabase() {
    abstract fun analysisEventDao(): AnalysisEventDao
    abstract fun adoptionEventDao(): AdoptionEventDao
    abstract fun lutOverrideDao(): LutOverrideDao
    abstract fun userLutDao(): UserLutDao
    abstract fun lutImpressionDao(): LutImpressionDao
    abstract fun personalPreferenceDao(): PersonalPreferenceDao
}

/** v1→v2:adoption_events 增加影调埋点两列(S8,均可空,旧行为 null)。 */
val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE adoption_events ADD COLUMN lutId TEXT")
        db.execSQL("ALTER TABLE adoption_events ADD COLUMN lutStrength REAL")
    }
}

/** v2→v3:LUT 影调库——管理状态表 + 用户导入表(LUT 库可视化/导入流水线)。 */
val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS lut_overrides (" +
                "lutId TEXT NOT NULL PRIMARY KEY, " +
                "hidden INTEGER NOT NULL DEFAULT 0, " +
                "weightMultiplier REAL NOT NULL DEFAULT 1.0, " +
                "updatedAt INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS user_luts (" +
                "id TEXT NOT NULL PRIMARY KEY, " +
                "displayName TEXT NOT NULL, " +
                "cubePath TEXT NOT NULL, " +
                "tilePath TEXT NOT NULL, " +
                "fileSha1 TEXT NOT NULL, " +
                "size INTEGER NOT NULL, " +
                "importedAt INTEGER NOT NULL, " +
                "status TEXT NOT NULL, " +
                "statusReason TEXT NOT NULL DEFAULT '', " +
                "profileJson TEXT NOT NULL DEFAULT '')"
        )
    }
}

/** v3→v4:LUT 曝光埋点表(P1-1 反馈去偏)——曝光按 (imageUri,lutId) 去重。 */
val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS lut_impressions (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "imageUri TEXT NOT NULL, " +
                "lutId TEXT NOT NULL, " +
                "rank INTEGER NOT NULL, " +
                "scene TEXT NOT NULL, " +
                "matchScore REAL NOT NULL, " +
                "aiBoost REAL NOT NULL, " +
                "shownAt INTEGER NOT NULL)"
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS index_lut_impressions_imageUri_lutId " +
                "ON lut_impressions (imageUri, lutId)"
        )
    }
}

/** v4→v5:端侧个人审美偏好权重表(Phase 4 Bradley-Terry 本地在线微调)。 */
val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS personal_preference (" +
                "id INTEGER NOT NULL PRIMARY KEY, " +
                "weightsJson TEXT NOT NULL, " +
                "pairCount INTEGER NOT NULL, " +
                "updatedAt INTEGER NOT NULL)"
        )
    }
}

@Module
@InstallIn(SingletonComponent::class)
object CompositionFeedbackModule {

    @Provides
    @Singleton
    fun provideFeedbackDatabase(@ApplicationContext context: Context): CompositionFeedbackDatabase =
        Room.databaseBuilder(
            context, CompositionFeedbackDatabase::class.java, "composition_feedback.db"
        ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            .fallbackToDestructiveMigrationOnDowngrade().build()

    @Provides
    fun provideAnalysisEventDao(db: CompositionFeedbackDatabase): AnalysisEventDao =
        db.analysisEventDao()

    @Provides
    fun provideAdoptionEventDao(db: CompositionFeedbackDatabase): AdoptionEventDao =
        db.adoptionEventDao()

    @Provides
    fun provideLutOverrideDao(db: CompositionFeedbackDatabase): LutOverrideDao =
        db.lutOverrideDao()

    @Provides
    fun provideUserLutDao(db: CompositionFeedbackDatabase): UserLutDao =
        db.userLutDao()

    @Provides
    fun provideLutImpressionDao(db: CompositionFeedbackDatabase): LutImpressionDao =
        db.lutImpressionDao()

    @Provides
    fun providePersonalPreferenceDao(db: CompositionFeedbackDatabase): PersonalPreferenceDao =
        db.personalPreferenceDao()
}
