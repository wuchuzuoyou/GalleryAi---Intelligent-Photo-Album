package com.galleryai.composition.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.galleryai.composition.api.CompositionIntent
import com.galleryai.composition.api.NormalizedRect
import com.galleryai.composition.api.ProposalSource
import com.galleryai.composition.geometry.HorizonEstimator
import com.galleryai.composition.geometry.InscribedRectSolver
import com.galleryai.composition.model.AnalysisResult
import com.galleryai.composition.model.ComposedAnalysis
import com.galleryai.composition.model.CompositionScore
import com.galleryai.composition.model.CropSuggestion
import com.galleryai.composition.perception.CroppingNetScorer
import com.galleryai.composition.perception.EdgeClutterAnalyzer
import com.galleryai.composition.perception.GaicMath
import com.galleryai.composition.perception.PoseAndObjectDetector
import com.galleryai.composition.perception.YoloPoseDecoder
import com.galleryai.composition.ranking.BradleyTerryModel
import com.galleryai.composition.ranking.DiversitySlotSelector
import com.galleryai.composition.ranking.FunnelCandidate
import com.galleryai.composition.ranking.FunnelScorer
import com.galleryai.composition.ranking.HardConstraintFilter
import com.galleryai.composition.ranking.PersonalPreferenceStore
import com.galleryai.composition.ranking.RankedCropCandidate
import com.galleryai.composition.ranking.ShortlistSelector
import com.galleryai.composition.ranking.SourceImageMeta
import com.galleryai.composition.util.rethrowIfCancellation
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

@Singleton
class ComposeEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val nimaScorer: NimaScorer,
    private val faceAnalyzer: FaceAnalyzer,
    private val compositionRules: CompositionRules,
    private val cropGenerator: CropCandidateGenerator,
    private val advisor: CompositionAdvisor,
    private val subjectSegmenter: SubjectSegmenter,
    private val session: CompositionSession,
    private val lutService: com.galleryai.composition.engine.lut.LutRecommendationService,
    private val personalPreferenceStore: PersonalPreferenceStore,
    private val poseDetector: PoseAndObjectDetector,
    private val croppingNetScorer: CroppingNetScorer,
) {

    /** B2:需要主体分割的题材;风光/极简/建筑跳过 u2netp(主体≈整幅或无主体)。 */
    private val SUBJECT_SCENES = setOf(
        SceneType.PORTRAIT, SceneType.STREET, SceneType.GENERAL,
        SceneType.ANIMAL, SceneType.FLOWER_MACRO,
    )

    /** B1:热力图/前置筛的网格密度(与 M4 热力图口径一致)。 */
    private val HEATMAP_GRID_N = 16

    /**
     * 规则评分的并发上限(实验档,见 [ruleGate])。
     * 实测(24031PN0DC,576×384 工作图):全并发时单候选规则评分 1.3s,其中
     * 不含循环的"组装"步骤也要 125ms——瓶颈是 CPU 争用与分配压力,不是算法。
     * C 项重测(2026-09-22,评分源已降为 1024):并发度改为可调字段——
     * scoreWithCrop 纯函数无共享可变状态,并行前后分数一致(axis-fingerprint
     * 对拍验证);真机对拍确认收益后经此字段调档,默认仍 1(保守)。
     */
    @Volatile
    var rulesParallelism: Int = RULES_PARALLELISM
        set(value) {
            field = value.coerceIn(1, 8)
            ruleGate = Semaphore(field)
        }
    private var ruleGate = Semaphore(RULES_PARALLELISM)

    /** 分析代次计数:快照 ID,供读取方判断"我拿到的还是不是同一次分析"。 */
    private val analysisCounter = java.util.concurrent.atomic.AtomicLong()

    /** B3:旋转候选排序软补偿幅度(≈重采样对 NIMA+技术轴的系统性低估)。 */
    private val ROTATION_RANK_BONUS = 0.015f

    private companion object {
        /** P0 漏斗后单图仅精评 ≤12 候选，适度 3 并发压低 rulesC 延迟且控制 ThreadLocal Scratch 驻留。 */
        const val RULES_PARALLELISM = 3
    }

    suspend fun analyze(
        bitmap: Bitmap,
        imageId: String? = null,
        sourceMeta: SourceImageMeta? = null,
    ): AnalysisResult = withContext(Dispatchers.Default) {
        // M1 验收埋点:全流程耗时(进入时取起点,结果组装后输出)
        val startedAt = System.currentTimeMillis()
        // Q6 提速:脸检测 / 评分源降采样并行
        val facesDeferred = async { faceAnalyzer.detectFaces(bitmap) }
        val scoringSourceDeferred = async { downsample(bitmap, 1024) }
        val poseDeferred = async { poseDetector.detect(scoringSourceDeferred.await()) }

        // Step 2: Compute simple saliency center (edge-weighted centroid, 64px 极快)
        val subjectCenter = computeSubjectCenter(bitmap)

        // Step 3: Adjust subject center if faces found (faces are strong subject indicators)
        val faces = facesDeferred.await()
        val scoringSource = scoringSourceDeferred.await()

        // B2 分级分割:题材先行判定(96px 采样统计,几毫秒)——
        // 风光/极简/建筑(无明确主体或主体≈整幅)跳过 u2netp(并行件中最重的
        // 一项,此前每张必跑),主体信息走边缘质心/脸框回退口径;
        // 人像/街拍/通用/动物/微距照常跑分割。串行成本 ≈ 一次 96px 统计,
        // 换来无主体题材省掉整个分割(百毫秒级)。
        val tPre = System.currentTimeMillis()
        val sceneStats = detectScene(scoringSource, faces)
        val scene = ScenePresets.classify(sceneStats)
        EngineLog.i(
            "ComposeEngine",
            "scene=$scene faces=${faces.size} stats=$sceneStats"
        )
        val subjectDeferred = if (scene in SUBJECT_SCENES)
            async { subjectSegmenter.segment(bitmap) } else null
        val subject = subjectDeferred?.await()
            ?: SubjectInfo(0.5f, 0.5f, RectF(0f, 0f, 1f, 1f), 0f, available = false)
        val poseResult = poseDeferred.await()
        val primaryPerson = poseResult.people.maxByOrNull { it.box.area }
        if (subjectDeferred == null) {
            EngineLog.i("ComposeEngine", "segmentation skipped for scene=$scene")
        }

        val adjustedCenter = when {
            faces.isNotEmpty() && subject.available -> {
                // 脸与 mask 双证据融合:脸 0.6 / mask 0.4(脸是强主体信号)
                val mainFace = faces.maxByOrNull {
                    it.boundingBox.width() * it.boundingBox.height()
                }!!
                Pair(
                    (0.6f * mainFace.centerX + 0.4f * subject.centerX).coerceIn(0f, 1f),
                    (0.6f * mainFace.centerY + 0.4f * subject.centerY).coerceIn(0f, 1f),
                )
            }
            faces.isNotEmpty() -> {
                val mainFace = faces.maxByOrNull {
                    it.boundingBox.width() * it.boundingBox.height()
                }!!
                Pair(
                    (0.7f * mainFace.centerX + 0.3f * subject.centerX).coerceIn(0f, 1f),
                    (0.7f * mainFace.centerY + 0.3f * subject.centerY).coerceIn(0f, 1f),
                )
            }
            primaryPerson != null -> {
                // 背影/侧影人像 ML Kit 人脸漏检时，用 YOLO11n-pose 上半身包络中心补位
                val px = (primaryPerson.box.left + primaryPerson.box.right) * 0.5f
                val py = (primaryPerson.box.top * 0.65f + primaryPerson.box.bottom * 0.35f)
                if (subject.available) {
                    Pair(
                        (0.6f * px + 0.4f * subject.centerX).coerceIn(0f, 1f),
                        (0.6f * py + 0.4f * subject.centerY).coerceIn(0f, 1f),
                    )
                } else {
                    Pair(px.coerceIn(0f, 1f), py.coerceIn(0f, 1f))
                }
            }
            subject.available -> Pair(subject.centerX, subject.centerY)
            else -> subjectCenter
        }

        // 主体框(P1):优先 mask 外接框;分割不可用但有人脸时用人脸框，其次用人物全身框
        // (Q5 红利:即便无分割,人脸/背影人物照片的主体尺寸感知也能生效)
        val subjectBBox = when {
            subject.available -> subject.bbox
            faces.isNotEmpty() -> {
                val f = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }!!
                android.graphics.RectF(
                    (f.boundingBox.left - 0.01f).coerceAtLeast(0f),
                    (f.boundingBox.top - 0.01f).coerceAtLeast(0f),
                    (f.boundingBox.right + 0.01f).coerceAtMost(1f),
                    (f.boundingBox.bottom + 0.01f).coerceAtMost(1f),
                )
            }
            primaryPerson != null -> android.graphics.RectF(
                primaryPerson.box.left, primaryPerson.box.top,
                primaryPerson.box.right, primaryPerson.box.bottom,
            )
            else -> null
        }
        // 分析内部一律用局部值:并发分支里读 session 会与本次分析自己的写入打架,
        // 完整快照在分析结束时一次性发布(见下方 publishAnalysisSnapshot)
        val subjectCenterLocal = adjustedCenter
        val subjectMaskLocal = subject.mask
        val subjectMaskSizeLocal = subject.maskSize

        // M6 + v2.0 P1：优先 ML Kit 主脸；侧脸/半背身漏检时由 YOLO11n-pose 头部关键点推算包围框与视线方向兜底
        val mainFace = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
        val yoloHeadBox = primaryPerson?.let {
            YoloPoseDecoder.inferHeadBox(it.pose, it.box)?.let { h ->
                RectF(h.left, h.top, h.right, h.bottom)
            }
        }
        val yoloFacingDir = primaryPerson?.let { YoloPoseDecoder.inferFacingDir(it.pose) } ?: 0
        val faceBoxLocal = mainFace?.boundingBox ?: yoloHeadBox
        val faceDirLocal = when {
            mainFace != null && mainFace.facingDir != 0 -> mainFace.facingDir
            yoloFacingDir != 0 -> yoloFacingDir
            else -> 0
        }
        // 多人照保护:所有脸框(归一化 [l,t,r,b])算一次,候选评分时逐个比对
        val allFaceBoxes: List<FloatArray> = faces.map {
            floatArrayOf(
                it.boundingBox.left, it.boundingBox.top,
                it.boundingBox.right, it.boundingBox.bottom,
            )
        }

        // Step 4: Score original image through the same crop-scoring path as the
        // candidates, so the comparison is apples-to-apples.
        // 评分源 1024:归一化特征下精度足够,拷贝/缩放开销只有全尺寸的 ~1/16。
        // Q6 提速:原图 NIMA / 原图规则评分 / 倾斜检测三者并行(互不依赖,
        // 与后续候选生成阶段也重叠);倾斜检测提前并行,旋转段直接取结果。
        val originalNimaDeferred = async {
            try {
                nimaScorer.score(scoringSource)
            } catch (t: Throwable) {
                t.rethrowIfCancellation()
                logStage("nima-original", t); null
            }
        }
        val originalRulesDeferred = async {
            try {
                compositionRules.scoreWithCrop(
                    scoringSource, RectF(0f, 0f, 1f, 1f), adjustedCenter.first, adjustedCenter.second,
                    subjectBBox, subject.mask, subject.maskSize,
                    faceBoxLocal, faceDirLocal,
                )
            } catch (t: Throwable) {
                t.rethrowIfCancellation()
                logStage("rules-original", t); com.galleryai.composition.model.CompositionScore()
            }
        }
        val lumaGridDeferred = async { EdgeClutterAnalyzer.extractLumaGrid(scoringSource, 384) }
        val tiltDeferred = async {
            val est = HorizonEstimator.estimate(lumaGridDeferred.await())
            when {
                est.autoStraightenRecommended -> est.degrees
                abs(est.degrees) > InscribedRectSolver.SAFE_MAX_ABS_DEG && est.confidence >= 0.20f -> 0f
                else -> detectTiltDegrees(scoringSource)
            }
        }
        // B1:通用窗口评分器(热力图升维)——原图 NIMA/规则分与窗口评分
        // **不在原地等**,先与候选生成重叠,Phase A 前取结果做前置筛
        val windowScorerDeferred = async {
            runCatching { WindowScorer(scoringSource, subjectBBox, compositionRules) }
                .onFailure { logStage("window-scorer", it) }
                .getOrNull()
        }

        // Step 5: Generate candidates, then score in two phases (M1 提速版):
        //   Phase A 并行裁剪候选小图(纯位图操作,多核友好);
        //   Phase B NIMA **批量推理**——拼 [N,224,224,3] 一次 run,替代逐候选单发(Q4);
        //   Phase C 并行规则评分 + 组装建议。
        // 512 中间降采样已删除(Q3):候选图直接缩 224,NIMA 内部本就做同样的事。
        //
        // M8:候选生成需要地平线位置,而它藏在原图规则评分里(quality[6]→horizonY)。
        // 这里显式 await 一次:该任务本来就在与其他阶段并行跑,取它的结果只多等
        // 它自己的耗时(单张 1024 规则评分,实测 release 下几十毫秒),
        // 却能换来"地平线压在三分线上"这类候选——比纯枚举网格更贴构图原则。
        // 注意:这里是**唯一**允许读 originalRulesDeferred 的时机(下方 327 行复用)。
        val horizonYForGen = originalRulesDeferred.await()?.horizonY ?: -1f
        // §2.3 画幅动态提权:题材基线 + 本图几何证据(对称度 / 地平线 / 原图横竖)。
        // 必须等在这里才能算——地平线来自原图规则评分,而这里正是它唯一被 await 的点。
        val imageIsLandscape = bitmap.width > bitmap.height
        val preferredAspects = ScenePresets.dynamicPreferredAspects(
            scene = scene,
            symmetry = sceneStats.symmetry,
            horizonY = horizonYForGen,
            imageIsLandscape = imageIsLandscape,
        )
        EngineLog.i(
            "ComposeEngine",
            "aspect-route: preferred=$preferredAspects sym=${
                String.format(java.util.Locale.US, "%.3f", sceneStats.symmetry)
            } hy=${String.format(java.util.Locale.US, "%.3f", horizonYForGen)} landscape=$imageIsLandscape"
        )
        var candidates = cropGenerator.generate(
            adjustedCenter.first, adjustedCenter.second,
            bitmap.width, bitmap.height,
            subjectBBox,
            preferredAspects,
            horizonY = horizonYForGen,
        )
        // 指标口径:生成器产出(粗筛前的分母)必须在此快照——后面 pool 会被
        // 粗筛与窗口补入改写,拿不到「原始生成数」就算不出保留率。
        val generatedCount = candidates.size
        val generatedCandidates = candidates.toList()

        // B1:热力图引导候选——① 前置筛:中心落在明确低分区的候选不进 NIMA 批
        // (最多裁 40%,保底 60 个);② 热力图最优窗口(80% 档 4 个 + 62% 档 2 个)
        // 直接成候选,补回"盲枚举锚点覆盖不到的好位置"。评分器降级(null)时
        // 跳过,行为回退纯枚举。
        val windowScorer = windowScorerDeferred.await()
        // 候选池归属:粗筛前每条候选的去留 + 粗筛采样分,离线算保留率的原始数据
        var poolEntries: List<CandidatePoolEntry> = emptyList()
        var windowAdded = 0
        if (windowScorer != null) {
            val before = candidates.size
            val scores62 = windowScorer.rawScores(0.62f, HEATMAP_GRID_N)
            val keepIdx = HeatmapPolicy.filterIndices(
                FloatArray(candidates.size) { (candidates[it].rect.left + candidates[it].rect.right) / 2f },
                FloatArray(candidates.size) { (candidates[it].rect.top + candidates[it].rect.bottom) / 2f },
                scores62, HEATMAP_GRID_N,
            )
            var pool = keepIdx.map { candidates[it] }
            val windowLabel = aspectLabelOfRatio(
                scoringSource.width.toFloat() / scoringSource.height
            )
            val windowQuads =
                HeatmapPolicy.topWindowQuads(windowScorer.rawScores(0.8f, 20), 20, 0.8f, 4) +
                    HeatmapPolicy.topWindowQuads(
                        windowScorer.rawScores(0.62f, HEATMAP_GRID_N),
                        HEATMAP_GRID_N, 0.62f, 2,
                    )
            val keptIdx = keepIdx.toHashSet()
            poolEntries = generatedCandidates.mapIndexed { i, c ->
                CandidatePoolEntry(
                    c.rect.left, c.rect.top, c.rect.right, c.rect.bottom, c.aspectLabel,
                    source = "generated",
                    kept = keptIdx.contains(i),
                    centerScore = centerScoreOf(scores62, c.rect, HEATMAP_GRID_N),
                )
            } + windowQuads.map { q ->
                CandidatePoolEntry(
                    q[0], q[1], q[2], q[3], windowLabel,
                    source = "window", kept = true, centerScore = null,
                )
            }
            windowAdded = windowQuads.size
            pool = pool + windowQuads.map { q ->
                CropCandidateGenerator.CropCandidate(
                    RectF(q[0], q[1], q[2], q[3]), windowLabel
                )
            }
            // 拼接去重(0.02 容差,与生成器同口径)
            candidates = pool.fold(mutableListOf<CropCandidateGenerator.CropCandidate>()) { acc, c ->
                if (acc.none { e ->
                        HeatmapPolicy.isNearDuplicate(
                            e.rect.left, e.rect.top, e.rect.right, e.rect.bottom, e.aspectLabel,
                            c.rect.left, c.rect.top, c.rect.right, c.rect.bottom, c.aspectLabel,
                        )
                    }
                ) acc.add(c)
                acc
            }
            EngineLog.i(
                "ComposeEngine",
                "heatmap-guided: $before -> ${candidates.size} (windows+${windowQuads.size})"
            )
        } else {
            // 窗口评分器降级:没有粗筛,全部生成候选直接进 NIMA
            poolEntries = generatedCandidates.map { c ->
                CandidatePoolEntry(
                    c.rect.left, c.rect.top, c.rect.right, c.rect.bottom, c.aspectLabel,
                    source = "generated", kept = true, centerScore = null,
                )
            }
        }
        val keptCount = poolEntries.count { it.kept && it.source == "generated" }

        val sw = scoringSource.width
        val sh = scoringSource.height
        // Q6 诊断:单候选规则评分抽样计数(每次分析前 2 个)
        val sampleRulesLeft = java.util.concurrent.atomic.AtomicInteger(2)

        // Phase 2 GAICv2：单次前向特征抽取 + 全候选 RoI/RoD 并发批打分
        val gaicRects = candidates.map {
            NormalizedRect(it.rect.left, it.rect.top, it.rect.right, it.rect.bottom)
        } + NormalizedRect(0f, 0f, 1f, 1f)
        val gaicDeferred = async { croppingNetScorer.scoreBoxes(scoringSource, gaicRects) }

        val effectiveMeta = sourceMeta ?: SourceImageMeta(bitmap.width, bitmap.height)
        val originalAspect = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)
        val lumaGrid = lumaGridDeferred.await()
        val faceNorm = faceBoxLocal?.let { NormalizedRect(it.left, it.top, it.right, it.bottom) }
        val subjectNormBox = subjectBBox?.let { NormalizedRect(it.left, it.top, it.right, it.bottom) }

        // Stage-1 全候选快速漏斗：委托 FunnelScorer 聚合 GAIC + 几何/边缘/骨架约束，再由 ShortlistSelector 分桶精选 ≤16 框
        val gaicScores = gaicDeferred.await()
        val originalGaic = gaicScores?.lastOrNull()
        val funnelCtx = FunnelScorer.Context(
            imageWidth = bitmap.width,
            imageHeight = bitmap.height,
            subjectCenterX = adjustedCenter.first,
            subjectCenterY = adjustedCenter.second,
            preferredAspects = preferredAspects,
            lumaGrid = lumaGrid,
            faceNorm = faceNorm,
            faceDir = faceDirLocal,
            subjectNormBox = subjectNormBox,
            people = poseResult.people,
            allFaceBoxes = allFaceBoxes,
            subjectMask = subjectMaskLocal,
            subjectMaskSize = subjectMaskSizeLocal,
            sourceMeta = effectiveMeta,
        )
        val funnelList = FunnelScorer.buildFunnelCandidates(
            candidates = candidates,
            gaicScores = gaicScores,
            originalGaic = originalGaic,
            ctx = funnelCtx,
        )
        val shortlistCap = if (gaicScores != null) ShortlistSelector.DEFAULT_MAX_SHORTLIST else 30
        val shortlistIndices = ShortlistSelector.selectIndices(
            funnelList,
            originalAspect = originalAspect,
            maxTotal = shortlistCap,
        )

        // Phase A: 并行裁剪入围候选小图（仅 ≤12 张，替代旧全池 ~85 张裁切）
        data class CandidateCrop(
            val candidateIdx: Int,
            val rect: android.graphics.RectF,
            val aspectLabel: String,
            val crop: Bitmap,
        )
        val crops = shortlistIndices.map { idx ->
            val candidate = candidates[idx]
            async {
                try {
                    val r = candidate.rect
                    val cx = (r.left * sw).toInt().coerceIn(0, sw - 1)
                    val cy = (r.top * sh).toInt().coerceIn(0, sh - 1)
                    val cw = ((r.right - r.left) * sw).toInt().coerceIn(1, sw - cx)
                    val ch = ((r.bottom - r.top) * sh).toInt().coerceIn(1, sh - cy)
                    CandidateCrop(idx, candidate.rect, candidate.aspectLabel,
                        Bitmap.createBitmap(scoringSource, cx, cy, cw, ch))
                } catch (t: Throwable) {
                    t.rethrowIfCancellation()
                    logStage("crop:${candidate.aspectLabel}", t)
                    null
                }
            }
        }.awaitAll().filterNotNull()

        // Phase B: NIMA 批量推理（批大小从 ~85 降至 ≤12）
        val tA = System.currentTimeMillis()
        val nimaScores = nimaScorer.scoreBatch(crops.map { it.crop })
        crops.forEach { if (it.crop !== scoringSource) it.crop.recycle() }
        val tB = System.currentTimeMillis()
        EngineLog.i(
            "ComposeEngine",
            "pose-gaic: people=${poseResult.people.size} poseAvail=${poseResult.available} gaicAvail=${gaicScores != null} gaicOrig=${originalGaic?.let { "%.2f".format(it) } ?: "n/a"} shortlist=${crops.size}/${candidates.size}"
        )

        // Q6:此处才收原图评分——NIMA 原图推理已与 PhaseA/B 重叠完成
        val originalNimaScored = originalNimaDeferred.await()
        val nimaAvailable = originalNimaScored != null
        val originalNima = originalNimaScored ?: 0f
        val originalComposition = originalRulesDeferred.await()
        // 并发重叠 LUT 推荐（与 Phase C 细规则/旋转阶段并行，消除 tail 末尾 ~650ms 串行阻塞）
        val lutDeferred = async {
            try {
                lutService.recommend(
                    source = scoringSource,
                    originalComposition = originalComposition,
                    scene = scene,
                    subjectCenterX = adjustedCenter.first,
                    subjectCenterY = adjustedCenter.second,
                    subjectBBox = subjectBBox,
                    subjectMask = subjectMaskLocal,
                    subjectMaskSize = subjectMaskSizeLocal,
                    faceBox = faceBoxLocal,
                    faceFacingDir = faceDirLocal,
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                logStage("lut-recommend", t)
                emptyList()
            }
        }
        // 模型不可用时不留"看起来正常"的占位分:基线退化为纯构图规则分,
        // 与候选侧同一口径(见 CropSuggestion.finalScore)
        val originalFinal = if (nimaAvailable) {
            0.5f * (originalNima / 10f) + 0.5f * originalComposition.composite
        } else {
            originalComposition.composite
        }
        val tOrig = System.currentTimeMillis()

        val gaicBoostMap = java.util.Collections.synchronizedMap(java.util.IdentityHashMap<CropSuggestion, Float>())

        // Phase C: 并行规则评分 + 组装
        val scoredCandidates = crops.zip(nimaScores).map { (cropData, nimaOpt) ->
            async {
                ruleGate.withPermit {
                try {
                    val nima = nimaOpt ?: 0f
                    val nimaOk = nimaOpt != null
                    // Q6 诊断:抽样计时单候选规则评分(仅前 2 个,稳态后可删)
                    val tSingle = if (sampleRulesLeft.getAndDecrement() > 0) System.currentTimeMillis() else 0L
                    val compScore = compositionRules.scoreWithCrop(
                        scoringSource, cropData.rect, adjustedCenter.first, adjustedCenter.second,
                        subjectBBox, subject.mask, subject.maskSize,
                        faceBoxLocal, faceDirLocal,
                    )
                    if (tSingle > 0L) EngineLog.i(
                        "ComposeEngine",
                        "single-rules=${System.currentTimeMillis() - tSingle} ms (${cropData.aspectLabel})"
                    )

                    // Human-readable composition rationale for the suggestion card
                    val relX = ((adjustedCenter.first - cropData.rect.left) / cropData.rect.width()).coerceIn(0f, 1f)
                    val relY = ((adjustedCenter.second - cropData.rect.top) / cropData.rect.height()).coerceIn(0f, 1f)
                    val advice = advisor.advise(
                        subjectCenterX = relX,
                        subjectCenterY = relY,
                        composition = compScore,
                        nimaScore = nima,
                        aspectLabel = cropData.aspectLabel,
                        original = originalComposition,
                        sceneLabel = scene.displayName,
                        cropAreaFraction = cropData.rect.width() * cropData.rect.height(),
                    )

                    // 校准综合分(0-100),与原图 overallScore 同口径可比
                    val suggestionOverall = advisor.overallScore(nima, compScore, nimaOk)
                    val baseSafety = subjectSafetyOf(
                        allFaceBoxes, subjectMaskLocal, subjectMaskSizeLocal, cropData.rect,
                    )
                    val normCrop = NormalizedRect(
                        cropData.rect.left, cropData.rect.top,
                        cropData.rect.right, cropData.rect.bottom,
                    )
                    val poseSafety = HardConstraintFilter.evaluatePeopleSafety(
                        crop = normCrop,
                        people = poseResult.people,
                        subjectBox = subjectNormBox,
                    )
                    val suggestion = CropSuggestion(
                        cropRect = cropData.rect,
                        nimaScore = nima,
                        compositionScore = compScore,
                        aspectLabel = cropData.aspectLabel,
                        advice = advice,
                        overallScore = suggestionOverall,
                        nimaAvailable = nimaOk,
                        subjectSafety = minOf(baseSafety, poseSafety),
                    )
                    val candGaic = gaicScores?.getOrNull(cropData.candidateIdx)
                    val boost = GaicMath.relativeRankBoost(candGaic, originalGaic)
                    if (boost != 0f) {
                        gaicBoostMap[suggestion] = boost
                    }
                    suggestion
                } catch (t: Throwable) {
                    t.rethrowIfCancellation()
                    logStage("candidate:${cropData.aspectLabel}", t)
                    null
                }
                }
            }
        }.awaitAll().filterNotNull()
        val tC = System.currentTimeMillis()

        // Step 5.5 (M5):旋转拉直候选——委托 RotationCandidateEvaluator 仅对安全倾角 [0.6°, 6.0°] 评估
        val tiltDegrees = tiltDeferred.await()
        EngineLog.i("ComposeEngine", "detected tilt = ${"%.1f".format(tiltDegrees)}°")
        val rotatedSuggestions = RotationCandidateEvaluator.evaluate(
            scope = this,
            input = RotationCandidateEvaluator.Input(
                scoringSource = scoringSource,
                origWidth = bitmap.width,
                origHeight = bitmap.height,
                tiltDegrees = tiltDegrees,
                adjustedCenterX = adjustedCenter.first,
                adjustedCenterY = adjustedCenter.second,
                subjectBBox = subjectBBox,
                subjectMask = subject.mask,
                subjectMaskSize = subject.maskSize,
                faceBox = faceBoxLocal,
                faceDir = faceDirLocal,
                originalComposition = originalComposition,
                sceneLabel = scene.displayName,
            ),
            nimaScorer = nimaScorer,
            compositionRules = compositionRules,
            advisor = advisor,
            ruleGate = ruleGate,
            downsample = ::downsample,
            logStage = ::logStage,
        )
        val tRot = System.currentTimeMillis()

        // Step 6: 通过 FunnelScorer.scoreFinalRank 计算综合排序分并交给 DiversitySlotSelector
        val overall = advisor.overallScore(originalNima, originalComposition)
        personalPreferenceStore.ensureLoaded()
        val scoredAll = scoredCandidates + rotatedSuggestions
        fun rankScore(s: CropSuggestion): Float = FunnelScorer.scoreFinalRank(
            suggestion = s,
            gaicBoost = gaicBoostMap[s] ?: 0f,
            rotationRankBonus = ROTATION_RANK_BONUS,
            ctx = funnelCtx,
            personalPreferenceStore = personalPreferenceStore,
        )

        val rankedPool = scoredAll.map { s ->
            val r = s.cropRect
            val computedRank = rankScore(s)
            RankedCropCandidate(
                rect = NormalizedRect(r.left, r.top, r.right, r.bottom),
                aspectLabel = s.aspectLabel,
                pixelAspect = CropGeometry.pixelAspectRatio(
                    r.left, r.top, r.right, r.bottom, bitmap.width, bitmap.height
                ),
                rotationDegrees = s.rotationDegrees,
                score = s.finalScore,
                rankScore = computedRank,
                overallScore = s.overallScore,
                subjectSafety = s.subjectSafety,
                shortReason = s.advice.firstOrNull().orEmpty(),
            )
        }
        val slotOutput = DiversitySlotSelector.selectAndEvaluate(
            candidates = rankedPool,
            originalScore = originalFinal,
            originalOverallScore = overall,
            originalAspect = originalAspect,
            tiltDegrees = tiltDegrees,
        )

        val improved = scoredAll
            .filter { it.finalScore > originalFinal && it.overallScore >= overall }
            .sortedByDescending(::rankScore)
        val slottedSuggestions = slotOutput.orderedIndices.mapIndexed { pos, idx ->
            val s = scoredAll[idx]
            s.copy(
                intent = slotOutput.assignedIntents.getOrNull(pos),
                proposalSource = ProposalSource.LOCAL_ENGINE,
                gainOverOriginal = s.finalScore - originalFinal,
            )
        }
        val topSuggestions = if (slottedSuggestions.isNotEmpty()) {
            slottedSuggestions
        } else {
            selectDiverseSuggestions(
                improved.filter { it.finalScore > originalFinal + 0.01f },
                count = 3,
            ).ifEmpty { selectDiverseSuggestions(improved, count = 3) }
        }

        // M5.1 + Phase 3 荷兰角保护:仅在明显倾斜但未超 6° 安全拉直区间，且拉直分不劣于原图时强保拉直
        val finalSuggestions = if (abs(tiltDegrees) in 2.5f..InscribedRectSolver.SAFE_MAX_ABS_DEG) {
            val target = -tiltDegrees
            val straighten = rotatedSuggestions
                .filter { it.finalScore >= originalFinal && it.overallScore >= overall }
                .minByOrNull { abs(it.rotationDegrees - target) }
            if (straighten != null && topSuggestions.none { abs(it.rotationDegrees - target) < 1.5f }) {
                (listOf(
                    straighten.copy(
                        intent = straighten.intent ?: CompositionIntent.REFINE,
                        proposalSource = ProposalSource.LOCAL_ENGINE,
                        gainOverOriginal = straighten.finalScore - originalFinal,
                    )
                ) + topSuggestions).take(3)
            } else topSuggestions
        } else topSuggestions

        // 诊断日志:原图/Top3 的校准分与原始 NIMA——批量推理健康度一眼可见
        EngineLog.i(
            "ComposeEngine",
            "scores: original=" + "%.2f".format(originalFinal) +
                "(nima=" + (if (nimaAvailable) "%.2f".format(originalNima) else "n/a") + ") top=" +
                topSuggestions.joinToString("; ") {
                    "%s f=%.2f o=%d nima=%s".format(
                        it.aspectLabel, it.finalScore, it.overallScore,
                        if (it.nimaAvailable) "%.2f".format(it.nimaScore) else "n/a",
                    )
                }
        )
        // 回归判据:轴值指纹(4 位小数)。上面的 scores 行只到 %.2f,分辨率不足以
        // 证明"性能优化没有动分数"——缓冲区复用这类改动的验收就靠这一行逐字比对。
        if (EngineLog.enabled) {
            EngineLog.i(
                "ComposeEngine",
                "axis-fingerprint: original nima=" +
                    (if (nimaAvailable) "%.4f".format(originalNima) else "n/a") +
                    " comp=%.4f final=%.4f | ".format(
                        originalComposition.composite, originalFinal,
                    ) + finalSuggestions.joinToString("; ") {
                    "%s final=%.4f overall=%d nima=%s rot=%+.1f".format(
                        it.aspectLabel, it.finalScore, it.overallScore,
                        if (it.nimaAvailable) "%.4f".format(it.nimaScore) else "n/a",
                        it.rotationDegrees,
                    )
                }
            )
        }
        // 主体保护 + 边界/平衡指纹:本行专门用来在真机上回答
        // 「关节禁区到底罚了没」「边界简洁还夹不夹零」「权重重分后谁在赢」——
        // 这三件事在离线口径里只能算、不能证,必须逐候选打出来。
        // 真阳取证:Top3 里看到 safe=1.000 只能证明"没误罚",不能证明"该罚的罚到了"。
        // 这里把**全部候选**的受罚数量与最差样本打出来,并附人脸框归一化坐标
        // (据此可反推脖子禁区 0.497~0.561 那条窄带落在哪儿)。
        if (EngineLog.enabled) {
            val penalized = scoredAll.filter { it.subjectSafety < 0.999f }
            val worstSafe = scoredAll.minByOrNull { it.subjectSafety }
            // mask 可信度:na=没有 mask(不适用),0=有 mask 但不可信(整条跳过保留率罚),
            // 1=可信(照常罚)。必须打出来,否则"penalized 变少了"到底是闸门生效
            // 还是罚得轻了分不清;而 na 与 0 必须分开,否则无 mask 的照片会被误读成"闸门命中"。
            //
            // vc185 起 safety 用的是**解剖学包络净化后**的 mask(见
            // SubjectProtection.anatomicalEnvelope),所以 body=/trust= 都必须按净化后的
            // 那份算,否则日志会指着原始 mask 说"body 宽 0.906"而实际判定用的是窄框。
            // env= 单独标"包络是否生效":0 表示无主体级人脸/本来就没被污染。
            val envelopeMask = SubjectProtection.anatomicalEnvelope(
                subjectMaskLocal, subjectMaskSizeLocal, allFaceBoxes,
            )
            val safetyMask = envelopeMask ?: subjectMaskLocal
            val bodyBounds = SubjectProtection.subjectBounds(safetyMask, subjectMaskSizeLocal)
            val trustLabel = when {
                subjectMaskLocal == null || subjectMaskSizeLocal <= 0 -> "na"
                SubjectProtection.maskTrustworthy(safetyMask, subjectMaskSizeLocal, bodyBounds) -> "1"
                else -> "0"
            }
            val rawBounds = if (envelopeMask != null) {
                SubjectProtection.subjectBounds(subjectMaskLocal, subjectMaskSizeLocal)
            } else {
                null
            }
            EngineLog.i(
                "ComposeEngine",
                "safety-summary: total=%d penalized=%d worst=%s".format(
                    scoredAll.size, penalized.size,
                    if (worstSafe == null) "n/a" else
                        "%.3f@[%.3f,%.3f,%.3f,%.3f]".format(
                            worstSafe.subjectSafety,
                            worstSafe.cropRect.left, worstSafe.cropRect.top,
                            worstSafe.cropRect.right, worstSafe.cropRect.bottom,
                        ),
                ) + " faces=" + allFaceBoxes.joinToString(",") {
                    "[%.3f,%.3f,%.3f,%.3f]".format(it[0], it[1], it[2], it[3])
                } + " body=" + (bodyBounds
                    ?.let { "[%.3f,%.3f,%.3f,%.3f]".format(it[0], it[1], it[2], it[3]) } ?: "n/a") +
                    " raw=" + (rawBounds
                        ?.let { "[%.3f,%.3f,%.3f,%.3f]".format(it[0], it[1], it[2], it[3]) } ?: "same") +
                    " trust=" + trustLabel +
                    " env=" + (if (envelopeMask != null) "1" else "0")
            )
        }
        if (EngineLog.enabled) EngineLog.i(
            "ComposeEngine",
            "safety-fingerprint: faces=" + allFaceBoxes.size +
                " mask=" + (if (subjectMaskLocal != null) subjectMaskSizeLocal else 0) +
                " orig[bnd=%.3f vb=%.3f iso=%.3f comp=%.4f] | ".format(
                    originalComposition.boundarySimplicity,
                    originalComposition.visualBalance,
                    originalComposition.subjectIsolation,
                    originalComposition.composite,
                ) + finalSuggestions.joinToString("; ") {
                "%s r=[%.3f,%.3f,%.3f,%.3f] bnd=%.3f vb=%.3f iso=%.3f safe=%.3f comp=%.4f".format(
                    it.aspectLabel,
                    it.cropRect.left, it.cropRect.top, it.cropRect.right, it.cropRect.bottom,
                    it.compositionScore.boundarySimplicity,
                    it.compositionScore.visualBalance,
                    it.compositionScore.subjectIsolation,
                    it.subjectSafety,
                    it.compositionScore.composite,
                )
            }
        )
        // M5 诊断:旋转候选逐个得分(vs originalFinal)——线上观察一段时间后可删
        EngineLog.i(
            "ComposeEngine",
            "rot-candidates: " + rotatedSuggestions.joinToString("; ") {
                "%+.0f° r=[%.2f,%.2f,%.2f,%.2f] f=%.3f nima=%.2f".format(
                    it.rotationDegrees,
                    it.cropRect.left, it.cropRect.top, it.cropRect.right, it.cropRect.bottom,
                    it.finalScore, it.nimaScore,
                )
            }
        )

        val bstats = averageBrightness(scoringSource)
        val brightness = bstats.average
        // 主脸是否贴边(人脸被裁是硬伤,点评必提)
        val edgeFace = faces.firstOrNull()?.let { f ->
            f.centerX < 0.15f || f.centerX > 0.85f || f.centerY < 0.12f || f.centerY > 0.88f
        } ?: false
        // M6(ws-01):主脸视线前方留白(全幅口径,占画面宽比例)——朝向未知时 null
        val gazeFrontMargin: Float? = if (faceDirLocal != 0) {
            faceBoxLocal?.let { fb ->
                if (faceDirLocal < 0) fb.left else 1f - fb.right
            }
        } else null
        val critique = advisor.critiqueOriginal(
            subjectX = adjustedCenter.first,
            subjectY = adjustedCenter.second,
            composition = originalComposition,
            nima = originalNima,
            aspectLabel = aspectLabelFor(bitmap),
            overall = overall,
            brightness = brightness,
            faceCount = faces.size,
            edgeFace = edgeFace,
            sceneLabel = scene.displayName,
            gazeFrontMargin = gazeFrontMargin,
            // 主体占比 → 景别判断(《电影镜头设计》sp-01);框是归一化坐标,宽×高即面积占比
            subjectAreaFraction = subjectBBox?.let { it.width() * it.height() },
            shadowClip = bstats.shadowClip,
            highlightClip = bstats.highlightClip,
            hasViableCrop = finalSuggestions.isNotEmpty(),
        )

        // M4:热力图(16×16 @ 62%)已在窗口评分器中算好,这里取归一化结果
        val heatmap = windowScorer?.normalizedScores(0.62f, HEATMAP_GRID_N) ?: FloatArray(0)

        val lutRecommendations = lutDeferred.await()
        val tEnd = System.currentTimeMillis()

        // Phase 4.2: 构图意图 × LUT 影调协同（例如 16:9 / 3:2 叙事重构联动电影感影调）
        val enrichedSuggestions = if (lutRecommendations.isNotEmpty()) {
            finalSuggestions.map { s ->
                val hint = BradleyTerryModel.lutSynergyHint(s.intent, lutRecommendations)
                val lutId = BradleyTerryModel.suggestedLutId(s.intent, lutRecommendations)
                val newAdvice = if (hint != null && hint !in s.advice) s.advice + hint else s.advice
                s.copy(advice = newAdvice, suggestedLutId = lutId ?: s.suggestedLutId)
            }
        } else finalSuggestions

        val slotIds = listOf("A", "B", "C")
        val finalV2Result = slotOutput.result.copy(
            proposals = enrichedSuggestions.mapIndexed { idx, s ->
                com.galleryai.composition.api.CropProposal(
                    id = slotIds.getOrElse(idx) { "P${idx + 1}" },
                    intent = s.intent ?: slotOutput.assignedIntents.getOrElse(idx) { CompositionIntent.REFINE },
                    rotationDegrees = s.rotationDegrees,
                    normalizedRect = NormalizedRect(
                        s.cropRect.left, s.cropRect.top, s.cropRect.right, s.cropRect.bottom
                    ),
                    aspectLabel = s.aspectLabel,
                    score = s.finalScore,
                    gainOverOriginal = s.finalScore - originalFinal,
                    overallScore = s.overallScore,
                    source = s.proposalSource,
                    shortReason = s.advice.firstOrNull().orEmpty(),
                )
            }
        )

        AnalysisResult(
            originalNimaScore = originalNima,
            nimaAvailable = nimaAvailable,
            originalComposition = originalComposition,
            suggestions = enrichedSuggestions,
            subjectCenter = adjustedCenter,
            overallScore = overall,
            calibratedAxes = advisor.calibratedAxes(originalComposition),
            critique = critique,
            heatmap = heatmap,
            lutRecommendations = lutRecommendations,
            scene = scene.displayName,
            candidateCount = candidates.size,
            scoredCount = scoredCandidates.size + rotatedSuggestions.size,
            durationMs = tEnd - startedAt,
            v2Result = finalV2Result,
        ).also {
            // 一次性发布本次分析的一致状态(替换语义):读者不会再读到混合字段
            session.publish(
                AnalysisSnapshot(
                    analysisId = analysisCounter.incrementAndGet(),
                    imageUri = imageId,
                    subjectBBox = subjectBBox,
                    subjectCenter = subjectCenterLocal,
                    mask = subjectMaskLocal,
                    maskSize = subjectMaskSizeLocal,
                    faceBox = faceBoxLocal,
                    faceDir = faceDirLocal,
                    heatmap = heatmap,
                    suggestions = enrichedSuggestions,
                    lutRecommendations = lutRecommendations,
                    analysisEventId = -1L,
                    publishedAtMs = System.currentTimeMillis(),
                )
            )
            // 结构化指标:阶段耗时 + 候选池去留(离线统计 P95 与粗筛保留率的唯一来源)
            CompositionMetrics.record(
                AnalyzeMetrics(
                    imageId = imageId,
                    totalMs = tEnd - startedAt,
                    stages = linkedMapOf(
                        "pre" to (tPre - startedAt),
                        "genA" to (tA - tPre),
                        "nimaB" to (tB - tA),
                        "orig" to (tOrig - tB),
                        "rulesC" to (tC - tOrig),
                        "rot" to (tRot - tC),
                        "tail" to (tEnd - tRot),
                    ),
                    pool = CandidatePool(
                        generated = generatedCount,
                        kept = keptCount,
                        windowAdded = windowAdded,
                        final = candidates.size,
                        entries = poolEntries,
                    ),
                    scored = scoredCandidates.size,
                    rotated = rotatedSuggestions.size,
                    nimaAvailable = nimaAvailable,
                    rulesParallelism = rulesParallelism,
                )
            )
            // Q6 分段计时:pre=前置(脸/分割/降采样) orig=原图三并行 A=裁候选小图
            // B=NIMA批 C=规则批 rot=旋转段 tail=点评/热力图/组装
            EngineLog.i(
                "ComposeEngine",
                "timing: pre=%d genA=%d nimaB=%d orig=%d rulesC=%d rot=%d tail=%d total=%d ms".format(
                    tPre - startedAt, tA - tPre, tB - tA, tOrig - tB, tC - tOrig,
                    tRot - tC, tEnd - tRot, tEnd - startedAt,
                )
            )
            EngineLog.i(
                "ComposeEngine",
                "analyze done in ${tEnd - startedAt} ms, " +
                    "candidates=${candidates.size} scored=${scoredCandidates.size} nimaOK=$nimaAvailable"
            )
        }
    }

    /**
     * Lightweight analysis of an already-composed (cropped) photo: score, subject
     * position and a textual interpretation. Optionally compares against the original.
     */
    suspend fun analyzeComposed(cropped: Bitmap, original: Bitmap? = null): ComposedAnalysis =
        withContext(Dispatchers.Default) {
            val center = computeSubjectCenter(cropped)
            val composition = compositionRules.scoreWithCrop(
                cropped, RectF(0f, 0f, 1f, 1f), center.first, center.second
            )
            val nima = nimaScorer.score(cropped)
            val label = aspectLabelFor(cropped)

            var originalComposition: CompositionScore? = null
            var originalNima: Float? = null
            if (original != null) {
                val oc = computeSubjectCenter(original)
                originalComposition = compositionRules.scoreWithCrop(
                    original, RectF(0f, 0f, 1f, 1f), oc.first, oc.second
                )
                originalNima = nimaScorer.score(original)
            }

            ComposedAnalysis(
                subjectCenter = center,
                composition = composition,
                nimaScore = nima,
                aspectLabel = label,
                advice = advisor.advise(
                    subjectCenterX = center.first,
                    subjectCenterY = center.second,
                    composition = composition,
                    nimaScore = nima,
                    aspectLabel = label,
                    original = originalComposition,
                ),
                originalComposition = originalComposition,
                originalNimaScore = originalNima,
            )
        }

    /**
     * v2.9.0:AI 建议裁剪框走本地评分管线——与本地候选完全同口径
     * (NIMA 批推理 + 规则轴 + 校准综合分),推荐卡可与本地结果直接并存。
     * 主体/遮罩/人脸信息复用最近一次 analyze 的会话缓存;按 finalScore 降序。
     */
    suspend fun scoreExternalCrops(
        bitmap: Bitmap,
        crops: List<com.galleryai.composition.ai.VisionCrop>,
    ): List<CropSuggestion> = withContext(Dispatchers.Default) {
        if (crops.isEmpty()) return@withContext emptyList()
        try {
            val scoringSource = downsample(bitmap, 1024)
            try {
                val sw = scoringSource.width
                val sh = scoringSource.height
                val bitmaps = crops.mapNotNull { vc ->
                    try {
                        val cx = (vc.left * sw).toInt().coerceIn(0, sw - 1)
                        val cy = (vc.top * sh).toInt().coerceIn(0, sh - 1)
                        val cw = ((vc.right - vc.left) * sw).toInt().coerceIn(1, sw - cx)
                        val ch = ((vc.bottom - vc.top) * sh).toInt().coerceIn(1, sh - cy)
                        vc to Bitmap.createBitmap(scoringSource, cx, cy, cw, ch)
                    } catch (t: Throwable) {
                        t.rethrowIfCancellation()
                        logStage("ai-crop", t); null
                    }
                }
                val nimaScores = nimaScorer.scoreBatch(bitmaps.map { it.second })
                bitmaps.forEach { if (it.second !== scoringSource) it.second.recycle() }
                // 取一次快照引用:此前逐字段读 session,遇到"AI 建议到达时用户已
                // 切到下一张图"就会把新图的主体/mask 配到旧图的裁剪框上
                val snap = session.current
                val sx = snap?.subjectCenter?.first ?: 0.5f
                val sy = snap?.subjectCenter?.second ?: 0.5f
                bitmaps.zip(nimaScores).mapNotNull { (pair, nimaOpt) ->
                    val (vc, _) = pair
                    try {
                        val nima = nimaOpt ?: 0f
                        val nimaOk = nimaOpt != null
                        val rect = RectF(vc.left, vc.top, vc.right, vc.bottom)
                        val compScore = compositionRules.scoreWithCrop(
                            scoringSource, rect, sx, sy,
                            snap?.subjectBBox, snap?.mask, snap?.maskSize ?: 0,
                            snap?.faceBox, snap?.faceDir ?: 0,
                        )
                        CropSuggestion(
                            cropRect = rect,
                            nimaScore = nima,
                            compositionScore = compScore,
                            // 画幅标签必须按真实像素比例算:归一化宽高之比只在
                            // 原图为正方形时才等于真实比例(4000×3000 等比裁 80%
                            // 会被错标成 1:1,实际仍是 4:3)。
                            aspectLabel = aspectLabelOfRatio(
                                CropGeometry.pixelAspectRatio(
                                    rect.left, rect.top, rect.right, rect.bottom, sw, sh
                                )
                            ),
                            advice = if (vc.reason.isNotBlank())
                                listOf("AI 视角：${vc.reason}") else emptyList(),
                            overallScore = advisor.overallScore(nima, compScore, nimaOk),
                            source = "ai",
                            nimaAvailable = nimaOk,
                            subjectSafety = subjectSafetyOf(
                                boxListOf(snap?.faceBox), snap?.mask, snap?.maskSize ?: 0, rect,
                            ),
                        )
                    } catch (t: Throwable) {
                        t.rethrowIfCancellation()
                        logStage("ai-candidate", t); null
                    }
                }.sortedByDescending { it.finalScore }
            } finally {
                if (scoringSource !== bitmap) scoringSource.recycle()
            }
        } catch (t: Throwable) {
            t.rethrowIfCancellation()
            logStage("ai-crops", t)
            emptyList()
        }
    }

    private fun aspectLabelFor(bitmap: Bitmap): String {
        val r = bitmap.width.toFloat() / bitmap.height
        return aspectLabelOfRatio(r)
    }

    /** 展示标签的唯一实现已收到 CropGeometry(纯函数,可单测),此处仅转发。 */
    private fun aspectLabelOfRatio(r: Float): String = CropGeometry.aspectLabelOfRatio(r)

    /** 长边压到 [maxSide];小于等于时原样返回(调用方注意别名判断)。 */
    private fun downsample(bitmap: Bitmap, maxSide: Int): Bitmap {
        val current = maxOf(bitmap.width, bitmap.height)
        if (current <= maxSide) return bitmap
        val f = maxSide.toFloat() / current
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * f).toInt().coerceAtLeast(1),
            (bitmap.height * f).toInt().coerceAtLeast(1),
            true,
        )
    }

    /**
     * 主体保护总罚(1 = 不罚):最重的一处硬伤(人脸截断 / 脖子或膝盖下刀)
     * × 主体保留率罚,口径见 [SubjectProtection.subjectSafety]。
     *
     * 三个候选来源(常规裁剪 / 旋转 / AI)统一走这一个入口。此前常规裁剪调
     * `worstFaceTruncationPenalty`,旋转与 AI 调 `faceSafetyOf`,语义虽等价,
     * 但每新增一条保护规则就得改三处,漏掉一处就会出现"同一个人的同一处硬伤
     * 在不同来源里罚法不同"——排序直接失去可比性。
     */
    private fun subjectSafetyOf(
        faceBoxes: List<FloatArray>,
        mask: FloatArray?, maskSize: Int,
        rect: RectF,
    ): Float = SubjectProtection.subjectSafety(
        faceBoxes, mask, maskSize, rect.left, rect.top, rect.right, rect.bottom,
    )

    /** 单个脸框 → 保护规则要的 `[l, t, r, b]` 列表(null 视为没有人脸)。 */
    private fun boxListOf(faceBox: android.graphics.RectF?): List<FloatArray> =
        if (faceBox == null) emptyList()
        else listOf(floatArrayOf(faceBox.left, faceBox.top, faceBox.right, faceBox.bottom))

    /**
     * 粗筛采样分:候选中心落在 [gridN]×[gridN] 热力图上的取值。
     * 只作诊断记录用(与 [HeatmapPolicy.filterIndices] 的采样口径一致),
     * 数组形状不符时返回 null,不参与任何评分决策。
     */
    private fun centerScoreOf(scores: FloatArray, rect: RectF, gridN: Int): Float? {
        if (scores.size < gridN * gridN) return null
        val cx = (((rect.left + rect.right) / 2f) * gridN).toInt().coerceIn(0, gridN - 1)
        val cy = (((rect.top + rect.bottom) / 2f) * gridN).toInt().coerceIn(0, gridN - 1)
        return scores[cy * gridN + cx]
    }

    /** 阶段降级日志:分析链路任一级失败时记录阶段名与完整堆栈,根因可从 logcat 追溯。 */
    private fun logStage(stage: String, t: Throwable) {
        android.util.Log.e("ComposeEngine", "stage [$stage] degraded: ${t.javaClass.simpleName}: ${t.message}", t)
    }

    /**
     * M5.1:主导边缘方向的倾斜角(°,**顺时针为正**,与 rotationDegrees 同约定)。
     *
     * 幅度加权方向直方图:每条强边缘的线角度按 90° 折叠进 (-45,45]
     * (水平线与垂直线都参与投票——斜了 12° 的图,水平/垂直两组边缘
     * 会同时投到 +12° 的峰上),峰值 ±1 bin 质心细化。
     * 峰值能量占比 <6% 视为无明显主导方向,返回 0(不推荐拉直)。
     */
    private fun detectTiltDegrees(src: Bitmap): Float = try {
        val scale = 256f / maxOf(src.width, src.height).coerceAtLeast(1)
        val w = (src.width * scale).toInt().coerceIn(16, 256)
        val h = (src.height * scale).toInt().coerceIn(16, 256)
        val small = Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== src) small.recycle()

        fun lum(p: Int): Int = (p shr 16 and 0xFF) + (p shr 8 and 0xFF) + (p and 0xFF)
        val nb = 45   // 2°/bin
        val hist = FloatArray(nb)
        var total = 0f
        // 先做 3×3 盒滤波:Android createScaledBitmap 缩放是点采样,
        // 会保留 JPEG 8×8 块边(恰好 0°/90°)的单像素尖峰,足以污染直方图;
        // 盒滤波把这类孤立尖峰抹平,真实线条(成片强边缘)不受影响。
        val gray = IntArray(w * h)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                gray[i] = (lum(px[i]) + lum(px[i - 1]) + lum(px[i + 1]) +
                    lum(px[i - w]) + lum(px[i + w]) +
                    lum(px[i - w - 1]) + lum(px[i - w + 1]) +
                    lum(px[i + w - 1]) + lum(px[i + w + 1])) / 9
            }
        }
        for (y in 2 until h - 2) {
            for (x in 2 until w - 2) {
                val i = y * w + x
                val dx = (gray[i + 1] - gray[i - 1]).toFloat()
                val dy = (gray[i + w] - gray[i - w]).toFloat()
                val mag = kotlin.math.sqrt(dx * dx + dy * dy)
                if (mag < 180f) continue
                var deg = Math.toDegrees(kotlin.math.atan2(dy.toDouble(), dx.toDouble())).toFloat()
                deg = ((deg % 90f) + 90f) % 90f      // 折叠到 [0,90)
                if (deg > 45f) deg -= 90f            // 再折叠到 (-45,45]
                val bin = ((deg + 45f) / 2f).toInt().coerceIn(0, nb - 1)
                hist[bin] += mag
                total += mag
            }
        }
        if (total <= 0f) return 0f
        // ±1 bin 圆周平滑
        val sm = FloatArray(nb)
        for (k in 0 until nb) {
            sm[k] = hist[(k + nb - 1) % nb] + hist[k] * 2f + hist[(k + 1) % nb]
        }
        var best = 0
        for (k in 1 until nb) if (sm[k] > sm[best]) best = k
        // M5 诊断:前 3 峰 bin/占比——线上观察后可删
        val top3 = (0 until nb).sortedByDescending { sm[it] }.take(3)
            .joinToString { "bin$it=${"%.2f".format(sm[it] / 4f / total)}" }
        EngineLog.i(
            "ComposeEngine",
            "tilt-hist: w=${w}h=$h edges=${"%.0f".format(total / 180f)} top3=[$top3]"
        )
        if (sm[best] / 4f < total * 0.06f) return 0f
        // 峰值 ±1 bin 线性质心细化,精度 ~0.5°
        val peakDeg = -45f + best * 2f + 1f
        val wPrev = sm[(best + nb - 1) % nb]
        val wNext = sm[(best + 1) % nb]
        val refine = if (wPrev + wNext > 0f) (wNext - wPrev) / (wPrev + wNext) * 1.2f else 0f
        var out = peakDeg + refine
        if (out > 45f) out -= 90f
        if (out < -45f) out += 90f
        out
    } catch (t: Throwable) {
        t.rethrowIfCancellation()
        logStage("tilt-detect", t); 0f
    }

    /**
     * M6:题材判定——96px 采样统计(植被色/天空/平坦/镜像对称)+ 人脸证据,
     * 交给 ScenePresets.classify 决策树。任何异常降级为 GENERAL(现行行为)。
     */
    /**
     * 题材统计采样(96px)。返回**原始统计**而不是判定结果:§2.3 的画幅动态提权
     * 要用 symmetry / flatRatio 本身,而不是它们被决策树压成的那个枚举。
     *
     * 采样失败时返回全零统计(经 [ScenePresets.classify] 落到「通用」,与旧行为一致)。
     */
    private fun detectScene(src: Bitmap, faces: List<FaceInfo>): SceneStats = try {
        val s = 96
        val small = Bitmap.createScaledBitmap(src, s, s, true)
        val px = IntArray(s * s)
        small.getPixels(px, 0, s, 0, 0, s, s)
        if (small !== src) small.recycle()

        fun lum(p: Int) = (p shr 16 and 0xFF) * 0.299f + (p shr 8 and 0xFF) * 0.587f + (p and 0xFF) * 0.114f

        var green = 0
        var skyCnt = 0
        var skyTotal = 0
        var symDiff = 0.0
        for (y in 0 until s) {
            for (x in 0 until s) {
                val p = px[y * s + x]
                val r = p shr 16 and 0xFF
                val g = p shr 8 and 0xFF
                val b = p and 0xFF
                // 植被色:绿通道显著压过红/蓝(树叶草地,排除灰白与肤色)
                if (g > r + 15 && g > b + 15 && g > 60) green++
                // 天空:上部 40% 的亮蓝/亮白区
                if (y < s * 0.4f) {
                    skyTotal++
                    if ((r + g + b) / 3 > 170 && b >= r - 10) skyCnt++
                }
                // 左右镜像亮度差(对称轴判定用)
                val mirror = px[y * s + (s - 1 - x)]
                symDiff += abs(lum(p) - lum(mirror))
            }
        }
        var flat = 0
        var flatTotal = 0
        for (y in 1 until s - 1) {
            for (x in 1 until s - 1) {
                val l = lum(px[y * s + x])
                val surround = (lum(px[(y - 1) * s + x]) + lum(px[(y + 1) * s + x]) +
                    lum(px[y * s + x - 1]) + lum(px[y * s + x + 1])) / 4f
                flatTotal++
                if (abs(l - surround) < 6f) flat++
            }
        }

        SceneStats(
            faceCount = faces.size,
            maxFaceArea = faces.maxOfOrNull { it.boundingBox.width() * it.boundingBox.height() } ?: 0f,
            greenRatio = green.toFloat() / (s * s),
            skyRatio = if (skyTotal > 0) skyCnt.toFloat() / skyTotal else 0f,
            flatRatio = flat.toFloat() / flatTotal.coerceAtLeast(1),
            symmetry = (1.0 - symDiff / (s * s) / 60.0).toFloat().coerceIn(0f, 1f),
        )
    } catch (t: Throwable) {
        t.rethrowIfCancellation()
        logStage("scene", t)
        SceneStats(0, 0f, 0f, 0f, 0f, 0f)
    }

    /** 平均亮度(0..1):32x32 采样亮度均值,用于点评的曝光评价。 */
    /** 亮度统计:均值 + 两端占比(点评用,不参与评分)。 */
    internal data class BrightnessStats(
        val average: Float,
        /** 亮度低于 0.06 的像素占比(《摄影画面语言》暗部不失层次) */
        val shadowClip: Float,
        /** 亮度高于 0.94 的像素占比(《摄影画面语言》亮部不失质感) */
        val highlightClip: Float,
    )

    /**
     * 单趟遍历同时得出均值与两端占比。
     *
     * 采样从 32×32 提到 64×64:均值对采样率不敏感,但**两端占比**要的是尾部,
     * 1024 个样本里 1 个像素就代表 0.1%,噪声太大;4096 个样本仍有 16 倍降采样,
     * 成本可以忽略。
     */
    private fun averageBrightness(bitmap: Bitmap): BrightnessStats = try {
        val n = 64
        val s = Bitmap.createScaledBitmap(bitmap, n, n, true)
        val px = IntArray(n * n)
        s.getPixels(px, 0, n, 0, 0, n, n)
        if (s !== bitmap) s.recycle()
        var sum = 0.0
        var dark = 0
        var bright = 0
        for (p in px) {
            val l = ((p shr 16 and 0xFF) * 0.299 + (p shr 8 and 0xFF) * 0.587 + (p and 0xFF) * 0.114) / 255.0
            sum += l
            if (l < 0.06) dark++
            if (l > 0.94) bright++
        }
        BrightnessStats(
            average = (sum / px.size).toFloat(),
            shadowClip = dark.toFloat() / px.size,
            highlightClip = bright.toFloat() / px.size,
        )
    } catch (t: Throwable) {
        t.rethrowIfCancellation()
        logStage("brightness", t); BrightnessStats(0.5f, 0f, 0f)
    }

    private fun selectDiverseSuggestions(
        ranked: List<CropSuggestion>,
        count: Int,
    ): List<CropSuggestion> {
        val picked = mutableListOf<CropSuggestion>()
        for (s in ranked) {
            if (picked.size >= count) break
            val tooSimilar = picked.any { p ->
                p.rotationDegrees == s.rotationDegrees &&   // 不同角度不算重复
                    p.aspectLabel == s.aspectLabel &&
                    abs(p.cropRect.left - s.cropRect.left) < 0.05f &&
                    abs(p.cropRect.top - s.cropRect.top) < 0.05f &&
                    abs(p.cropRect.width() - s.cropRect.width()) < 0.05f
            }
            if (!tooSimilar) picked.add(s)
        }
        return picked
    }

    private fun computeSubjectCenter(bitmap: Bitmap): Pair<Float, Float> {
        // Downsample for speed
        val sw = 64; val sh = 64
        val small = try {
            Bitmap.createScaledBitmap(bitmap, sw, sh, true)
        } catch (_: Exception) {
            return Pair(0.5f, 0.5f)  // 位图异常时退回中心,不让单点故障杀死分析
        }
        val pixels = IntArray(sw * sh)
        small.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        if (small !== bitmap) small.recycle()

        // Edge-weighted centroid (simple saliency proxy)
        var sumX = 0f; var sumY = 0f; var sumW = 0f
        for (y in 1 until sh - 1) {
            for (x in 1 until sw - 1) {
                val i = y * sw + x
                val px = pixels[i]
                val gray = (0.299f * (px shr 16 and 0xFF) + 0.587f * (px shr 8 and 0xFF) + 0.114f * (px and 0xFF))

                // Simple edge strength via center-surround
                val surround = (
                    (0.299f * (pixels[(y-1)*sw+x] shr 16 and 0xFF) + 0.587f * (pixels[(y-1)*sw+x] shr 8 and 0xFF) + 0.114f * (pixels[(y-1)*sw+x] and 0xFF)) +
                    (0.299f * (pixels[(y+1)*sw+x] shr 16 and 0xFF) + 0.587f * (pixels[(y+1)*sw+x] shr 8 and 0xFF) + 0.114f * (pixels[(y+1)*sw+x] and 0xFF)) +
                    (0.299f * (pixels[y*sw+x-1] shr 16 and 0xFF) + 0.587f * (pixels[y*sw+x-1] shr 8 and 0xFF) + 0.114f * (pixels[y*sw+x-1] and 0xFF)) +
                    (0.299f * (pixels[y*sw+x+1] shr 16 and 0xFF) + 0.587f * (pixels[y*sw+x+1] shr 8 and 0xFF) + 0.114f * (pixels[y*sw+x+1] and 0xFF))
                ) / 4f
                val saliency = max(0f, (gray - surround).let { it * it })

                sumX += x * saliency
                sumY += y * saliency
                sumW += saliency
            }
        }

        return if (sumW > 0) {
            Pair(sumX / sumW / sw, sumY / sumW / sh)
        } else {
            Pair(0.5f, 0.5f)
        }
    }
}
