package com.galleryai.composition.engine.lut

import com.galleryai.composition.ai.AiLutPick

/**
 * AI 影调建议的门控与融合(方案 §4.3):
 * 越权过滤 / 噪声阈 / top-N 的**唯一实现点**——AI 结果进入排序前的硬门都在这里,
 * 别处不得再做 id 校验(否则两处规则漂移)。
 *
 * 三条硬规则:
 * 1. id 必须命中**当前推荐池**(`LutLibraryManager.recommendPool()`,已应用
 *    hidden/权重)——管理页隐藏的 LUT 不允许被 AI 复活;
 * 2. boost 低于 [MIN_BOOST] 视为噪声丢弃(模型偶尔会凑数给 0.0x);
 * 3. 至多 [MAX_PICKS] 条——超过的截断(排序权重只认前几条,防摊薄)。
 */
object LutAiFusion {

    /** 噪声阈:低于此值的 boost 不参与排序加成。 */
    const val MIN_BOOST = 0.15f

    /** 单张照片最多采纳的 AI 偏好条数。 */
    const val MAX_PICKS = 3

    /**
     * AI picks → id→boost 映射(已过滤越权/噪声,按 boost 降序取前 [MAX_PICKS])。
     * 空输入返回空表——调用方据此短路(与 AI 关闭时行为逐位一致)。
     */
    /**
     * AI picks → id→boost 映射(已过滤越权/噪声,按 boost 降序取前 [MAX_PICKS])。
     * 空输入返回空表——调用方据此短路(与 AI 关闭时行为逐位一致)。
     *
     * P1-2 补丁:id 归一匹配——模型偶尔把下划线写成连字符/大小写漂移
     * ("Night-Lift"),精确匹配失败会让整条白给;归一(小写+统一分隔符)
     * 后仍对不上才按越权丢弃(真机 2026-09-25:cool_calm 这类意译 id 归一
     * 也救不回,靠 prompt 端强调原样复制压制)。
     */
    fun boostMap(picks: List<AiLutPick>, pool: List<LutProfile>): Map<String, Float> {
        if (picks.isEmpty() || pool.isEmpty()) return emptyMap()
        val exact = pool.associateBy { it.id }
        fun norm(s: String): String = s.lowercase().replace("-", "_").replace(" ", "")
        val relaxed = pool.associateBy { norm(it.id) }
        return picks.asSequence()
            .mapNotNull { pick ->
                val p = exact[pick.id] ?: relaxed[norm(pick.id)] ?: return@mapNotNull null
                pick.copy(id = p.id)
            }
            .filter { it.boost >= MIN_BOOST }
            .sortedByDescending { it.boost }
            .take(MAX_PICKS)
            .associate { it.id to it.boost }
    }
}
