package com.galleryai.composition.engine.lut

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.galleryai.composition.engine.CompositionRules
import com.galleryai.composition.engine.SceneType
import com.galleryai.composition.model.CompositionScore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LUT 推荐的端上编排：色彩统计 → 推荐 → 应用后重评。
 *
 * 集成口径（v2 方案 S3/S4，基于 v3.9.6-release）：
 *  - 统计与重评都跑在 `ComposeEngine.analyze()` 的 1024px 评分源上（与题材判定、
 *    原图全幅评分同一张图、同一组主体参数），保证 delta 与 originalComposition 可比；
 *  - **重评复用同一块像素缓冲，且不再建位图**（审美升维 3.1）：delta 来自
 *    `CompositionRules.sampleColorTone` 的三轴微评（和谐/层次/主体分离），
 *    套 LUT 不改变几何，12 轴里的 8 个几何轴只会稀释分差；
 *  - 主体 mask 仍按全幅归一化传入（主体分离轴要用它），其余几何参数
 *    （subjectCenter / subjectBBox / faceBox）保留在签名里只为不改调用方，
 *    当前不参与重评——不要再拿它们解释 delta；
 *  - 本类不做任何 catch(Throwable) 吞取消除——取消语义由调用方（ComposeEngine）
 *    的既有模式处理，这里只做纯计算。
 */
@Singleton
class LutRecommendationService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val assets: LutAssets,
    private val compositionRules: CompositionRules,
    private val library: LutLibraryManager,
    private val impressionDao: com.galleryai.composition.data.LutImpressionDao,
) {

    suspend fun recommend(
        source: Bitmap,
        originalComposition: CompositionScore,
        scene: SceneType,
        subjectCenterX: Float,
        subjectCenterY: Float,
        subjectBBox: RectF?,
        subjectMask: FloatArray?,
        subjectMaskSize: Int,
        faceBox: RectF?,
        faceFacingDir: Int,
        /** AI 影调加成(方案 §4.1):id→契合度;null = 无 AI(与现版本逐位一致)。 */
        aiBoost: ((LutProfile) -> Float)? = null,
        /**
         * 曝光埋点归属(P1-1):推荐结果与哪张图关联。空串 = 不埋点。
         * (imageUri,lutId) 唯一索引天然去重——翻页/重算不重复计数。
         */
        imageUri: String = "",
    ): List<LutRecommendation> = withContext(Dispatchers.Default) {
        val w = source.width
        val h = source.height
        if (w <= 0 || h <= 0) return@withContext emptyList()

        // ① 色彩统计（一趟像素遍历；FloatArray 由计算器内部分配，一次性）
        val px = IntArray(w * h)
        source.getPixels(px, 0, w, 0, 0, w, h)
        val stats = ColorStatsCalculator.computeFromArgb(px, w, h)

        // 候选池:影调库统一来源(内置 + 用户导入,应用 hidden/权重)
        val pool = library.recommendPool()
        if (pool.isEmpty()) return@withContext emptyList()

        // P1-1:scene 条件化 CTR 在打分层求值(池层无 scene 上下文);
        // 冷启动(enabled=false)时权重恒 1.0 → 与纯画像逐位一致
        val fbCtx = library.feedbackContext()
        val sceneCtrOf: ((String) -> Float) = { lutId ->
            library.ctrToWeightFor(fbCtx, lutId, scene.name)
        }
        // P1-1④ 探索位候选:曝光低于全池中位数的 LUT(冷启动为空集)
        val lowExposure = library.lowExposureLutIds()
        // P2-2 强度先验:每 LUT 的实测平均强度与采纳次数(单次聚合查询)
        val adoptStats = runCatching { library.adoptStats() }.getOrDefault(emptyMap())
        val strengthPrior: ((LutProfile) -> Pair<Float, Int>?)? =
            if (adoptStats.isEmpty()) null else { p -> adoptStats[p.id] }

        // ② 重评工作区:一块缓冲,全部候选复用。
        // **不再建位图**(审美升维 3.1):旧路径每候选 setPixels 一张 w x h 位图,
        // 再在 scoreWithCrop 里 createBitmap + createScaledBitmap 两次分配——
        // 1024x1024 源下就是每候选数 MB 的拷贝与 GC 压力,而套 LUT 根本不改变几何。
        val work = IntArray(w * h)
        // 原图基线必须用同一个采样器算:换口径会让 delta 变成两把尺子相减。
        val base = compositionRules.sampleColorTone(px, w, h, subjectMask, subjectMaskSize)

        // 构图上下文(3.2):原图结构特征只影响规则分,不影响 delta。
        val structure = StructureContext(
            colorHarmony = originalComposition.colorHarmony,
            boundarySimplicity = originalComposition.boundarySimplicity,
            subjectIsolation = originalComposition.subjectIsolation,
            depthLayering = originalComposition.depthLayering,
            tonalStructure = originalComposition.tonalStructure,
        )

        val rescorer = object : LutRescorer {
            override fun deltaAfterApply(lut: Lut3D, strength: Float): Float? {
                System.arraycopy(px, 0, work, 0, px.size)
                LutApply.applyArgbInPlace(work, lut, strength)
                val after = compositionRules.sampleColorTone(work, w, h, subjectMask, subjectMaskSize)
                // P2-1 色彩硬否决优先:硬损伤返回 -1f(远低于任何连续量),
                // LutRecommender 按量级区分沉底文案(色彩损伤 != 构图分下降)。
                ColorVeto.evaluate(base, after)?.let { reason ->
                    android.util.Log.i("LutRecommend", "color veto: $reason")
                    return -1f
                }
                return after.composite - base.composite
            }
        }
        val recs = LutRecommender().recommend(
                stats, scene,
                profiles = pool,
                rescorer = rescorer,
                lutOf = { assets.get(it) },
                aiBoost = aiBoost,
                sceneCtrOf = sceneCtrOf,
                lowExposureIds = lowExposure,
                strengthPrior = strengthPrior,
                structure = structure,
            )
            // P1-1① 曝光埋点:推荐出口统一写入(同图同 LUT 唯一索引去重)。
            // 失败不阻塞推荐——埋点是观测,不是链路依赖。
            if (imageUri.isNotEmpty()) {
                runCatching {
                    val now = System.currentTimeMillis()
                    recs.forEachIndexed { i, r ->
                        impressionDao.insertIfAbsent(
                            com.galleryai.composition.data.LutImpressionEntity(
                                imageUri = imageUri,
                                lutId = r.profile.id,
                                rank = i + 1,
                                scene = scene.name,
                                matchScore = r.matchScore,
                                aiBoost = aiBoost?.invoke(r.profile) ?: 0f,
                                shownAt = now,
                            )
                        )
                    }
                }.onFailure {
                    android.util.Log.w("LutRecommend", "impression write failed: ${it.message}")
                }
            }
        recs
    }
}
