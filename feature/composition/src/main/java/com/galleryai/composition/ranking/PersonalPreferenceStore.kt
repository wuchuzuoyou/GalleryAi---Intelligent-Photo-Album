package com.galleryai.composition.ranking

import com.galleryai.composition.api.CompositionIntent
import com.galleryai.composition.api.NormalizedRect
import com.galleryai.composition.data.PersonalPreferenceDao
import com.galleryai.composition.data.PersonalPreferenceEntity
import com.galleryai.composition.engine.lut.LutRecommendation
import com.galleryai.composition.model.CompositionScore
import org.json.JSONArray
import java.util.concurrent.locks.ReentrantLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.withLock
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.tanh

/**
 * 纯 Kotlin Bradley-Terry 成对偏好在线学习内核（Phase 4 §5.4）：
 * - 为任意裁切框构造 16 维结构化构图指纹向量 f(c)；
 * - 维护线性偏好权重 w ∈ R^16，按成对排序损失 -log σ(w^T(f^+ - f^-)) + (μ/2)||w||^2 更新；
 * - 严格冷启动门控：积累满 30 条有效偏序对前输出恒为 0；生效后幅值严格限幅至 [-0.15, +0.15]。
 */
object BradleyTerryModel {

    const val FEATURE_DIM = 16
    const val COLD_START_MIN_PAIRS = 30
    const val MAX_USER_OFFSET = 0.15f

    fun featureVector(
        rect: NormalizedRect,
        pixelAspect: Float,
        rotationDegrees: Float,
        score: CompositionScore,
        intent: CompositionIntent? = null,
    ): FloatArray {
        val area = rect.area.coerceIn(0f, 1f)
        val cx = (rect.left + rect.right) / 2f
        val cy = (rect.top + rect.bottom) / 2f
        val ecc = hypot((cx - 0.5f).toDouble(), (cy - 0.5f).toDouble()).toFloat().coerceIn(0f, 0.7f)
        return floatArrayOf(
            (1f - area).coerceIn(0f, 1f),                        // 0: 裁切紧凑度
            area,                                                // 1: 保留面积比
            if (pixelAspect >= 1.44f) 1f else 0f,               // 2: 宽画幅倾向
            if (pixelAspect <= 1.05f) 1f else 0f,               // 3: 方/竖画幅倾向
            ecc / 0.7f,                                          // 4: 主框偏心率
            score.subjectIsolation.coerceIn(0f, 1f),            // 5: 主体隔离度
            score.boundarySimplicity.coerceIn(0f, 1f),          // 6: 边界简洁度
            score.negativeSpace.coerceIn(0f, 1f),               // 7: 视线留白度
            score.ruleOfThirds.coerceIn(0f, 1f),                // 8: 三分点契合度
            score.goldenRatio.coerceIn(0f, 1f),                 // 9: 黄金比例契合度
            score.depthLayering.coerceIn(0f, 1f),               // 10: 纵深分层
            score.tonalStructure.coerceIn(0f, 1f),              // 11: 影调层次
            if (abs(rotationDegrees) >= 0.5f) 1f else 0f,       // 12: 旋转校正偏好
            if (intent == CompositionIntent.REFINE) 1f else 0f, // 13: 克制微调
            if (intent == CompositionIntent.CINEMATIC) 1f else 0f, // 14: 叙事重构
            if (intent == CompositionIntent.FOCUS_TIGHT) 1f else 0f, // 15: 极简特写
        )
    }

    /**
     * 对一组偏序 (c^+ ≻ c^-) 执行一次 Bradley-Terry 随机梯度更新（带 L2 正则）。
     */
    fun sgdUpdate(
        weights: FloatArray,
        winFeatures: FloatArray,
        loseFeatures: FloatArray,
        importance: Float = 1f,
        lr: Float = 0.08f,
        l2: Float = 0.01f,
    ) {
        if (weights.size != FEATURE_DIM || winFeatures.size != FEATURE_DIM || loseFeatures.size != FEATURE_DIM) return
        var z = 0f
        for (i in 0 until FEATURE_DIM) {
            z += weights[i] * (winFeatures[i] - loseFeatures[i])
        }
        val prob = 1f / (1f + exp(-z.coerceIn(-12f, 12f)))
        val gradCoeff = (1f - prob) * importance.coerceIn(0.2f, 3f)
        for (i in 0 until FEATURE_DIM) {
            val diff = winFeatures[i] - loseFeatures[i]
            val updated = weights[i] * (1f - lr * l2) + lr * gradCoeff * diff
            weights[i] = updated.coerceIn(-1.5f, 1.5f)
        }
    }

    /**
     * 计算个人审美增量 S_user(c)，未过冷启动门槛返回 0；输出严格限幅 [-0.15, +0.15]。
     */
    fun scoreOffset(
        weights: FloatArray,
        pairCount: Int,
        features: FloatArray,
    ): Float {
        if (pairCount < COLD_START_MIN_PAIRS) return 0f
        if (weights.size != FEATURE_DIM || features.size != FEATURE_DIM) return 0f
        var dot = 0f
        for (i in 0 until FEATURE_DIM) {
            dot += weights[i] * features[i]
        }
        return (MAX_USER_OFFSET * tanh((dot * 0.5f).toDouble()).toFloat())
            .coerceIn(-MAX_USER_OFFSET, MAX_USER_OFFSET)
    }

    /**
     * Phase 4.2 意图 × LUT 影调协同：当选中指定构图意图（如电影宽幅 2.39:1/16:9）时，
     * 从现有推荐影调中挑选最贴合氛围的一条作为联动提示。
     */
    fun lutSynergyMatch(
        intent: CompositionIntent?,
        luts: List<LutRecommendation>,
    ): LutRecommendation? {
        if (intent == null || luts.isEmpty()) return null
        val primaryKeywords = when (intent) {
            CompositionIntent.CINEMATIC -> listOf("电影", "胶片", "cine", "eterna", "5207", "5219")
            CompositionIntent.FOCUS_TIGHT -> listOf("人像", "黑白", "经典", "mono", "portrait")
            CompositionIntent.REFINE -> listOf("自然", "通透", "日常", "natural", "clean")
        }
        val secondaryKeywords = when (intent) {
            CompositionIntent.CINEMATIC -> listOf("kodak", "fuji", "leica")
            CompositionIntent.FOCUS_TIGHT -> listOf("clean", "soft")
            CompositionIntent.REFINE -> listOf("均衡", "均衡日常")
        }
        return luts.firstOrNull { rec ->
            val hay = "${rec.profile.displayName} ${rec.profile.intent} ${rec.profile.id}".lowercase()
            primaryKeywords.any { kw -> hay.contains(kw) }
        } ?: luts.firstOrNull { rec ->
            val hay = "${rec.profile.displayName} ${rec.profile.intent} ${rec.profile.id}".lowercase()
            secondaryKeywords.any { kw -> hay.contains(kw) }
        } ?: luts.firstOrNull()
    }

    fun suggestedLutId(
        intent: CompositionIntent?,
        luts: List<LutRecommendation>,
    ): String? = lutSynergyMatch(intent, luts)?.profile?.id

    fun lutSynergyHint(
        intent: CompositionIntent?,
        luts: List<LutRecommendation>,
    ): String? = lutSynergyMatch(intent, luts)?.let {
        "协同影调建议：${it.profile.displayName}（契合${intent!!.displayName}）"
    }
}

/**
 * 端侧个人审美偏好的 Room 持久化与线程安全管理器（纯本地，不上传任何偏好数据）。
 */
@Singleton
class PersonalPreferenceStore @Inject constructor(
    private val dao: PersonalPreferenceDao,
) {
    private val lock = ReentrantLock()
    private var loaded = false
    private var weights = FloatArray(BradleyTerryModel.FEATURE_DIM)
    private var pairCount = 0

    suspend fun ensureLoaded() {
        if (loaded) return
        val entity = runCatching { dao.get() }.getOrNull()
        lock.withLock {
            if (!loaded) {
                if (entity != null) {
                    weights = decodeWeights(entity.weightsJson)
                    pairCount = entity.pairCount.coerceAtLeast(0)
                }
                loaded = true
            }
        }
    }

    fun currentPairCount(): Int = lock.withLock { pairCount }

    fun scoreOffset(
        rect: NormalizedRect,
        pixelAspect: Float,
        rotationDegrees: Float,
        score: CompositionScore,
        intent: CompositionIntent? = null,
    ): Float = lock.withLock {
        val feat = BradleyTerryModel.featureVector(rect, pixelAspect, rotationDegrees, score, intent)
        BradleyTerryModel.scoreOffset(weights, pairCount, feat)
    }

    suspend fun recordAdoptedPair(
        winner: FloatArray,
        losers: List<FloatArray>,
        importance: Float = 1f,
    ) {
        if (losers.isEmpty()) return
        ensureLoaded()
        val snapshotWeights: FloatArray
        val snapshotCount: Int
        lock.withLock {
            for (lose in losers) {
                BradleyTerryModel.sgdUpdate(weights, winner, lose, importance = importance)
                pairCount++
            }
            snapshotWeights = weights.copyOf()
            snapshotCount = pairCount
        }
        runCatching {
            dao.upsert(
                PersonalPreferenceEntity(
                    id = 0,
                    weightsJson = encodeWeights(snapshotWeights),
                    pairCount = snapshotCount,
                    updatedAt = System.currentTimeMillis(),
                )
            )
        }
    }

    suspend fun reset() {
        lock.withLock {
            weights = FloatArray(BradleyTerryModel.FEATURE_DIM)
            pairCount = 0
            loaded = true
        }
        runCatching { dao.clear() }
    }

    companion object {
        internal fun encodeWeights(w: FloatArray): String {
            val arr = JSONArray()
            for (v in w) arr.put(v.toDouble())
            return arr.toString()
        }

        internal fun decodeWeights(json: String): FloatArray {
            val out = FloatArray(BradleyTerryModel.FEATURE_DIM)
            runCatching {
                val arr = JSONArray(json)
                for (i in 0 until minOf(out.size, arr.length())) {
                    out[i] = arr.optDouble(i, 0.0).toFloat()
                }
            }
            return out
        }
    }
}
