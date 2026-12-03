package com.galleryai.composition.engine.lut

import android.content.Context
import android.net.Uri
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LUT 影调库统一管理层:
 *
 * - **候选池** [recommendPool]:内置目录(LutCatalog,当前 80 条)+ 用户导入(ready),应用管理状态
 *   (hidden 剔除 / weightMultiplier 折叠)——推荐器与「全部影调」抽屉的唯一来源;
 * - **导入流水线** [import]:SAF uri → 私有目录 → .cube 解析(重采样 33³) →
 *   PNG 拼图 → 端上探针画像 + 输入域判别 → ready 自动进池 / failed 带原因;
 * - **管理操作**:隐藏/恢复(内置的"删除"语义)、权重倍率、删除(仅导入项)。
 *
 * 守卫:库容量 32 条、单文件 16MB、同 sha1 去重。
 */
@Singleton
class LutLibraryManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val overrides: com.galleryai.composition.data.LutOverrideDao,
    private val userLuts: com.galleryai.composition.data.UserLutDao,
    private val lutAssets: LutAssets,
    private val adoptionEventDao: com.galleryai.composition.data.AdoptionEventDao,
    private val impressionDao: com.galleryai.composition.data.LutImpressionDao,
) {

    companion object {
        const val MAX_COUNT = 32
        const val MAX_FILE_BYTES = 16L * 1024 * 1024
        private const val DIR = "luts"

        /**
         * 画像口径版本:2 = P0-3 统一强度定标(2026-09-23,与 tools/lut 同公式)。
         * profileJson 的 version 低于此值的导入项,在进池前从 .cube 原件重画像——
         * 旧口径(max=0.565/aggr、default=max)给出的强度上限偏松、默认偏浓。
         */
        const val CALIBRATION_VERSION = 2

        // ---- P1-1 反馈去偏参数 ----

        /** 冷启动开关:曝光图数低于此值时反馈整体关闭(小样本噪声会污染排序)。 */
        const val MIN_IMPRESSIONS = 200

        /** 贝叶斯平滑强度:展示 2 次采纳 1 次不等于 50%,先拉回全局均值附近。 */
        const val CTR_ALPHA = 5f

        /** scene 分桶的最小曝光数:不足则回落该 LUT 的全局 CTR(分层回退)。 */
        const val MIN_BUCKET = 8
    }

    /** 管理页行(内置 + 导入,统一视图)。 */
    data class ManagedLut(
        val profile: LutProfile?,
        val hidden: Boolean,
        /** **用户显式**权重(影调库滑杆 0.5~3.0)——"我的设置"。 */
        val weight: Float,
        /**
         * **实际参与打分**的生效权重 = user × 反馈(P3-1):与 [weight] 并列展示,
         * 两者不一致时 UI 注明"系统微调"——管理页显示 = 真实生效值(验收项)。
         */
        val effectiveWeight: Float = 1f,
        val isUser: Boolean,
        val userId: String? = null,
        val status: String? = null,       // 导入项:processing/ready/failed
        val statusReason: String? = null,
        val importedAt: Long = 0,
    )

    // ---------- 候选池 ----------

    /**
     * 反馈上下文(P1-1):一次查询聚合出"平滑 CTR + 条件化 + 时间衰减"的全部原料。
     *
     * - **曝光去偏**:曝光按 (imageUri,lutId) 去重(lut_impressions 唯一索引),
     *   采纳按 (lutId,imageUri) 配对——CTR 奖励"被选中的比例",展示次数多的
     *   LUT 不再因分母大而天然占优(旧 adoptRate = 采纳数/最高采纳数,是曝光偏差)。
     * - **贝叶斯平滑**:`ctr = (adopts + α·prior) / (impressions + α)`,α=5,
     *   prior = 全库均值——小样本回到均值附近而非爆表。
     * - **scene 条件化**:按 (lutId,scene) 分桶,桶曝光 ≥ [MIN_BUCKET] 用桶 CTR,
     *   否则回落该 LUT 全局 CTR(分层回退)——同一 LUT 在人像/风光上的偏好可能相反。
     *   **scene 只在打分层可知** → 池层(feedbackMultiplier)只承载时间衰减,
     *   CTR 条件化由 LutRecommendationService 以 sceneCtrOf 回调注入打分。
     * - **冷启动开关**:曝光 < [MIN_IMPRESSIONS] 时 enabled=false,
     *   所有回调退化为中性(CTR 0.5 映射后 =1.0、衰减 1.0)——纯画像 + 用户显式权重。
     * - **映射约定**:ctrOf/globalCtrOf 返回**原始平滑 CTR**(0..1);
     *   反馈权重 = 0.6 + 0.4×ctr(0.6~1.0),由消费方按场景映射。
     */
    data class FeedbackContext(
        val enabled: Boolean,
        /** (lutId, scene) → 平滑 CTR 0..1(桶不足时回落全局);冷启动恒 0.5。 */
        val ctrOf: (lutId: String, scene: String) -> Float,
        /** lutId → 该 LUT 全局平滑 CTR 0..1(不分 scene);冷启动恒 0.5。 */
        val globalCtrOf: (lutId: String) -> Float,
        /** lutId → 最近采纳时间衰减(0.7~1.0);冷启动恒 1。 */
        val recentDecayOf: (lutId: String) -> Float,
    )

    /** 曝光低于全池中位数的 LUT(P1-1④ 探索位):保证新 LUT 有曝光机会。 */
    suspend fun lowExposureLutIds(): Set<String> {
        val all = runCatching { impressionDao.getAll() }.getOrDefault(emptyList())
        if (all.size < MIN_IMPRESSIONS) return emptySet()   // 冷启动不做探索
        val perLut = all.groupingBy { it.lutId }.eachCount()
        if (perLut.isEmpty()) return emptySet()
        val median = perLut.values.sorted()[perLut.size / 2]
        return perLut.filterValues { it < median }.keys
    }

    /** P2-2 强度先验数据:lutId → (实测平均强度, 采纳次数)。 */
    suspend fun adoptStats(): Map<String, Pair<Float, Int>> =
        runCatching { adoptionEventDao.lutStats() }.getOrDefault(emptyList())
            .associate { it.lutId to (it.avgStrength to it.count) }

    suspend fun feedbackContext(): FeedbackContext {
        val impressions = runCatching { impressionDao.getAll() }.getOrDefault(emptyList())
        // 聚合委托给 FeedbackMath(纯函数层,JVM 单测覆盖 P1-1 核心判据)
        val s = FeedbackMath.aggregate(
            impressions = impressions.map {
                FeedbackMath.Impression(it.lutId, it.scene, it.imageUri)
            },
            adoptedPairs = runCatching { adoptionEventDao.adoptedPairs() }
                .getOrDefault(emptyList())
                .map { FeedbackMath.AdoptedPair(it.lutId, it.imageUri) },
            totalImpressions = impressions.size,
            minImpressions = MIN_IMPRESSIONS,
            alpha = CTR_ALPHA,
            minBucket = MIN_BUCKET,
        )
        if (!s.enabled) {
            return FeedbackContext(false, { _, _ -> 0.5f }, { _ -> 0.5f }, { _ -> 1f })
        }
        // 时间衰减:查询在挂起上下文一次完成,回调只查内存表(lambda 不可挂起)
        val decayMap = runCatching { adoptionEventDao.recentAdoptions() }.getOrDefault(emptyList())
            .associate { (lutId, lastAt) ->
                lutId to FeedbackMath.recentDecay((System.currentTimeMillis() - lastAt) / 86_400_000.0)
            }
        return FeedbackContext(
            enabled = true,
            ctrOf = s.ctrOf,
            globalCtrOf = s.globalCtrOf,
            recentDecayOf = { lutId -> decayMap[lutId] ?: 1f },
        )
    }

    /** CTR → 反馈权重:委托 [FeedbackMath.ctrToWeight](唯一映射点,JVM 单测覆盖)。 */
    private fun ctrToWeight(enabled: Boolean, ctr: Float): Float =
        FeedbackMath.ctrToWeight(enabled, ctr)

    /** 服务层打分用的 scene 条件化权重(公共入口;内部走 [ctrToWeight] 唯一映射)。 */
    fun ctrToWeightFor(
        fbCtx: FeedbackContext,
        lutId: String,
        scene: String,
    ): Float = ctrToWeight(fbCtx.enabled, fbCtx.ctrOf(lutId, scene))

    /**
     * 权重折叠(P3-1 语义分离 + P1-1 反馈接入):
     *  - user:影调库滑杆的显式值(0.5~3.0,无设置 = 1.0);
     *  - feedback:**时间衰减**部分(最近采纳 0.7~1.0;冷启动/无记录 = 1.0)——
     *    scene 条件化 CTR 在打分层由 sceneCtrOf 回调注入,不进此字段。
     */
    private fun foldWeight(
        o: com.galleryai.composition.data.LutOverrideEntity?,
        recentDecay: Float,
    ): Pair<Float, Float> = (o?.weightMultiplier ?: 1f) to recentDecay

    /**
     * 推荐器/全部影调抽屉的唯一候选来源:内置 + 导入(ready),应用三层状态折叠:
     * ① hidden 剔除;② 用户权重倍率 ×0.5~3.0(「强化优先级」)——写入
     * [LutProfile.weightMultiplier];③ 反馈(时间衰减进 [LutProfile.feedbackMultiplier],
     * scene 条件化 CTR 由服务层回调注入)——与用户值分开承载(P3-1),打分时相乘。
     */
    suspend fun recommendPool(): List<LutProfile> {
        recalibrateIfNeeded()
        val ovs = overrides.getAll().associateBy { it.lutId }
        val fbCtx = feedbackContext()

        fun fold(p: LutProfile): LutProfile? {
            val o = ovs[p.id]
            if (o?.hidden == true) return null
            val (user, fb) = foldWeight(o, fbCtx.recentDecayOf(p.id))
            return p.copy(weightMultiplier = user, feedbackMultiplier = fb)
        }

        val builtin = com.galleryai.composition.engine.lut.LutCatalog.ALL.mapNotNull { fold(it) }
        val user = userLuts.getReady().mapNotNull { e ->
            val p = LutProfileJson.fromJson(e.profileJson) ?: return@mapNotNull null
            fold(p)
        }
        return builtin + user
    }

    /**
     * 已导入 LUT 的画像重算(P0-3):profileJson 的 version 低于
     * [CALIBRATION_VERSION] 的 ready 项,从私有目录的 .cube 原件重跑探针,
     * 得到与新口径一致的强度三字段 + 画像。幂等:全部 v2 后只剩一次空查询。
     * 失败保持原画像(可用性优先,下次进池再试);重画像判为拒收同样保持原画像,
     * 不在推荐路径上悄悄"删除"用户已导入的 LUT。
     */
    private suspend fun recalibrateIfNeeded() {
        val outdated = runCatching { userLuts.getReady() }.getOrDefault(emptyList())
            .mapNotNull { e -> LutProfileJson.fromJson(e.profileJson)?.let { e to it } }
            .filter { (_, p) -> p.version < CALIBRATION_VERSION }
        if (outdated.isEmpty()) return
        Log.i("LutLibrary", "recalibrating ${outdated.size} imported luts to v$CALIBRATION_VERSION")
        for ((entity, old) in outdated) {
            runCatching {
                val parsed = com.galleryai.composition.engine.lut.CubeParser
                    .parse(File(entity.cubePath).readText())
                when (val pr = LutProfiler.probe(parsed.lut)) {
                    is LutProfiler.Result.Ready -> {
                        val updated = old.copy(
                            warmthShift = pr.probe.warmthShift,
                            castGreen = pr.probe.castGreen,
                            saturationGain = pr.probe.saturationGain,
                            contrastGain = pr.probe.contrastGain,
                            liftShadow = pr.probe.liftShadow,
                            rollHighlight = pr.probe.rollHighlight,
                            skinDe = pr.probe.skinDe,
                            skinSafe = (1f - pr.probe.skinDe / 20f).coerceIn(0f, 1f),
                            monoIndex = pr.probe.monoIndex,
                            monoSafe = pr.probe.monoSafe,
                            hueAffinity = pr.probe.hueAffinity,
                            hueAffinityGain = pr.probe.hueAffinityGain,
                            aggressiveness = pr.probe.aggressiveness,
                            maxStrength = pr.probe.maxStrength,
                            defaultStrength = pr.probe.defaultStrength,
                            version = CALIBRATION_VERSION,
                        )
                        userLuts.updateStatus(entity.id, "ready", "", LutProfileJson.toJson(updated))
                        Log.i(
                            "LutLibrary",
                            "recalibrated ${entity.id}: max ${old.maxStrength} -> ${updated.maxStrength}, " +
                                "default ${old.defaultStrength} -> ${updated.defaultStrength}"
                        )
                    }
                    is LutProfiler.Result.Rejected ->
                        Log.w("LutLibrary", "recalibrate ${entity.id} rejected(${pr.reason}), keep old profile")
                }
            }.onFailure { Log.w("LutLibrary", "recalibrate ${entity.id} failed: ${it.message}") }
        }
    }

    /** 管理页数据:内置全部 + 导入全部(含 hidden/failed)。effectiveWeight = user × 反馈。 */
    suspend fun managed(): Pair<List<ManagedLut>, List<ManagedLut>> {
        val ovs = overrides.getAll().associateBy { it.lutId }
        // 反馈上下文与 recommendPool 同源(P3-1/P1-1:显示 = 生效)。
        // 管理页无 scene 上下文 → 用该 LUT 的全局 CTR(条件化 CTR 只在打分层)。
        val fbCtx = feedbackContext()

        fun row(p: LutProfile?, isUser: Boolean, e: com.galleryai.composition.data.UserLutEntity? = null): ManagedLut? {
            if (p == null && e == null) return null
            val id = p?.id ?: e?.id ?: ""
            val o = ovs[id]
            val (user, fb) = foldWeight(o, fbCtx.recentDecayOf(id))
            val effective = user * fb * ctrToWeight(fbCtx.enabled, fbCtx.globalCtrOf(id))
            return ManagedLut(
                profile = p,
                hidden = o?.hidden ?: false,
                weight = user,
                effectiveWeight = effective,
                isUser = isUser,
                userId = e?.id,
                status = e?.status,
                statusReason = e?.statusReason,
                importedAt = e?.importedAt ?: 0,
            )
        }
        val builtin = com.galleryai.composition.engine.lut.LutCatalog.ALL.mapNotNull { row(it, isUser = false) }
        val user = userLuts.getAll().mapNotNull {
            row(LutProfileJson.fromJson(it.profileJson), isUser = true, e = it)
        }
        return builtin to user
    }

    // ---------- 导入流水线 ----------

    sealed class ImportResult {
        data class Ok(val id: String, val displayName: String) : ImportResult()
        data class Failed(val reason: String) : ImportResult()
    }

    /** 导入 .cube:拷贝 → 入库(processing) → 解析/画像 → ready/failed。全程 IO 线程。 */
    suspend fun import(uri: Uri): ImportResult = withContext(Dispatchers.IO) {
        try {
            if (userLuts.count() >= MAX_COUNT) {
                return@withContext ImportResult.Failed("影调库已满($MAX_COUNT 条)，请先删除部分导入项")
            }
            val dir = File(context.filesDir, DIR).apply { mkdirs() }

            // ① 读源文件(限 16MB)
            val bytes = context.contentResolver.openInputStream(uri)?.use { ins ->
                val buf = java.io.ByteArrayOutputStream()
                val tmp = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = ins.read(tmp)
                    if (n < 0) break
                    total += n
                    if (total > MAX_FILE_BYTES) {
                        return@withContext ImportResult.Failed("文件超过 16MB 上限")
                    }
                    buf.write(tmp, 0, n)
                }
                buf.toByteArray()
            } ?: return@withContext ImportResult.Failed("无法读取所选文件")
            if (bytes.isEmpty()) return@withContext ImportResult.Failed("所选文件为空")

            // ② sha1 去重
            val sha1 = MessageDigest.getInstance("SHA-1").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            if (userLuts.countBySha1(sha1) > 0) {
                return@withContext ImportResult.Failed("该 LUT 已在库中(内容相同)")
            }

            // ③ 显示名:优先 TITLE,退文件名
            val text = String(bytes, Charsets.UTF_8)
            val parsed = CubeParser.parse(text)   // 抛异常 → failed
            val displayName = parsed.title.ifEmpty {
                val name = queryDisplayName(uri)
                name.substringBeforeLast('.').ifEmpty { "导入影调" }
            }.take(20)

            // ④ 持久化:.cube 原件 + 33³ 拼图
            val id = "user_${sha1.take(10)}"
            val cubeFile = File(dir, "$id.cube")
            cubeFile.writeBytes(bytes)
            val tileFile = File(dir, "$id.png")
            TileWriter.toBitmap(parsed.lut).compress(
                android.graphics.Bitmap.CompressFormat.PNG, 100, tileFile.outputStream()
            )

            // ⑤ 入库 processing(先占位,后续状态更新)
            userLuts.insert(
                com.galleryai.composition.data.UserLutEntity(
                    id = id,
                    displayName = displayName,
                    cubePath = cubeFile.absolutePath,
                    tilePath = tileFile.absolutePath,
                    fileSha1 = sha1,
                    size = parsed.lut.size,
                    importedAt = System.currentTimeMillis(),
                    status = "processing",
                    statusReason = "",
                    profileJson = "",
                )
            )

            // ⑥ 端上画像 + 输入域判别 → ready / failed
            when (val pr = LutProfiler.probe(parsed.lut)) {
                is LutProfiler.Result.Ready -> {
                    val profile = LutProfile(
                        id = id,
                        displayName = displayName,
                        scene = com.galleryai.composition.engine.SceneType.GENERAL,
                        intent = "导入影调 · ${parsed.title.ifEmpty { "自定义" }}".take(24),
                        note = "导入自 ${queryDisplayName(uri)}(33³ 重采样)",
                        asset = "$id.png",
                        assetSha1 = sha1.take(16),
                        sourceSha1 = sha1.take(16),
                        source = queryDisplayName(uri),
                        warmthShift = pr.probe.warmthShift,
                        castGreen = pr.probe.castGreen,
                        saturationGain = pr.probe.saturationGain,
                        contrastGain = pr.probe.contrastGain,
                        liftShadow = pr.probe.liftShadow,
                        rollHighlight = pr.probe.rollHighlight,
                        skinDe = pr.probe.skinDe,
                        skinSafe = (1f - pr.probe.skinDe / 20f).coerceIn(0f, 1f),
                        monoIndex = pr.probe.monoIndex,
                        monoSafe = pr.probe.monoSafe,
                        hueAffinity = pr.probe.hueAffinity,
                        hueAffinityGain = pr.probe.hueAffinityGain,
                        aggressiveness = pr.probe.aggressiveness,
                        maxStrength = pr.probe.maxStrength,
                        defaultStrength = pr.probe.defaultStrength,
                        version = 1,
                        sourcePath = tileFile.absolutePath,
                    )
                    userLuts.updateStatus(id, "ready", "", LutProfileJson.toJson(profile))
                    ImportResult.Ok(id, displayName)
                }
                is LutProfiler.Result.Rejected -> {
                    userLuts.updateStatus(id, "failed", pr.reason, "")
                    ImportResult.Failed(pr.reason)
                }
            }
        } catch (e: IllegalArgumentException) {
            failedQuick(e.message ?: "解析失败")
        } catch (e: Exception) {
            Log.w("LutLibrary", "import failed", e)
            failedQuick("导入失败：${e.message ?: "未知错误"}")
        }
    }

    /** 流水线早期失败(未入库):直接返回原因。 */
    private fun failedQuick(reason: String): ImportResult.Failed = ImportResult.Failed(reason)

    private fun queryDisplayName(uri: Uri): String =
        try {
            context.contentResolver.query(
                uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: "导入.cube"
        } catch (_: Exception) {
            "导入.cube"
        }

    // ---------- 管理操作 ----------

    suspend fun setHidden(lutId: String, hidden: Boolean) {
        val cur = overrides.get(lutId)
        overrides.upsert(lutId, hidden, cur?.weightMultiplier ?: 1f, System.currentTimeMillis())
    }

    suspend fun setWeight(lutId: String, weight: Float) {
        val cur = overrides.get(lutId)
        overrides.upsert(
            lutId, cur?.hidden ?: false,
            weight.coerceIn(0.5f, 3f), System.currentTimeMillis(),
        )
    }

    /** 恢复内置默认(清 override 行)。 */
    suspend fun resetOverride(lutId: String) {
        overrides.delete(lutId)
    }

    /** 删除导入 LUT:文件 + DB 行 + 缓存失效。悬空 adoption 记录保留。 */
    suspend fun deleteUserLut(id: String) {
        val e = userLuts.getAll().firstOrNull { it.id == id } ?: return
        try { File(e.cubePath).delete() } catch (_: Exception) {}
        try { File(e.tilePath).delete() } catch (_: Exception) {}
        userLuts.delete(id)
        overrides.delete(id)
        lutAssets.evict(id)
    }
}
