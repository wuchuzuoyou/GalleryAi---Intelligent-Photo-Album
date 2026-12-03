package com.galleryai.data.tagging

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** 后台打标的实时进度(UI 可订阅)。 */
data class LabelingStatus(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
)

/**
 * 打标进度共享状态:MediaLabeler(运行于 WorkManager 协程)写入,
 * SearchViewModel 读取。同一进程内单例,天然共享。
 */
@Singleton
class LabelingProgress @Inject constructor() {
    private val _status = MutableStateFlow(LabelingStatus())
    val status: StateFlow<LabelingStatus> = _status.asStateFlow()

    fun update(done: Int, total: Int) {
        _status.value = LabelingStatus(running = true, done = done, total = total)
    }

    fun finished() {
        _status.value = LabelingStatus()
    }
}
