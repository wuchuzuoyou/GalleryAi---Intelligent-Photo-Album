package com.galleryai.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.galleryai.composition.data.AdoptionEventDao
import com.galleryai.composition.data.AnalysisEventDao
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * v3.6 采纳闭环可视化:设置页"智能构图"卡展示本机统计——
 * 分析次数 / 建议采纳次数(含微调)/ 纯手调次数。
 * 数据全部留在本机(composition_feedback.db),不上传。
 *
 * P1-1 扩展:影调维度聚合榜单——每条 LUT 的采纳次数/平均强度/最近使用,
 * 名称经 LutLibraryManager 解析(内置+导入统一)。这是推荐权重反馈的数据侧。
 */
@HiltViewModel
class CompositionStatsViewModel @Inject constructor(
    private val analysisEventDao: AnalysisEventDao,
    private val adoptionEventDao: AdoptionEventDao,
    private val library: com.galleryai.composition.engine.lut.LutLibraryManager,
    private val personalPreferenceStore: com.galleryai.composition.ranking.PersonalPreferenceStore,
) : ViewModel() {

    data class LutStatRow(
        val displayName: String,
        val count: Int,
        val avgStrength: Float,
        val lastAt: Long,
    )

    data class Stats(
        val analyses: Int,
        val adopted: Int,
        val manual: Int,
        val lutBoard: List<LutStatRow>,
        val preferencePairs: Int = 0,
    )

    var stats by mutableStateOf<Stats?>(null)
        private set

    fun refresh() {
        viewModelScope.launch {
            val analyses = runCatching { analysisEventDao.count() }.getOrDefault(0)
            val adopted = runCatching { adoptionEventDao.adoptedCount() }.getOrDefault(0)
            val manual = runCatching { adoptionEventDao.count() }.getOrDefault(0) - adopted
            runCatching { personalPreferenceStore.ensureLoaded() }
            val prefPairs = personalPreferenceStore.currentPairCount()
            // 影调榜单:聚合 → 名称解析 → Top3
            val nameOf = HashMap<String, String>()
            runCatching { library.managed() }.onSuccess { (builtin, imported) ->
                (builtin + imported).forEach { m ->
                    val id = m.userId ?: m.profile?.id ?: return@forEach
                    m.profile?.displayName?.let { nameOf[id] = it }
                }
            }
            val board = runCatching { adoptionEventDao.lutStats() }.getOrDefault(emptyList())
                .sortedByDescending { it.count }
                .take(3)
                .map { s ->
                    LutStatRow(
                        displayName = nameOf[s.lutId] ?: "已删除影调",
                        count = s.count,
                        avgStrength = s.avgStrength,
                        lastAt = s.lastAt,
                    )
                }
            stats = Stats(analyses, adopted, manual.coerceAtLeast(0), board, prefPairs)
        }
    }

    fun resetPersonalPreferences() {
        viewModelScope.launch {
            personalPreferenceStore.reset()
            refresh()
        }
    }
}
