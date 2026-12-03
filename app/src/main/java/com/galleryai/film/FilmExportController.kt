package com.galleryai.film

/**
 * 导出任务的状态中枢（跨 Service / ViewModel / UI）。
 *
 * 为什么要有它：导出是**前台服务**在做（12.6MP 数分钟，离开页面也要继续），
 * 但 UI（页面底部的进度、保存按钮的禁用态）和完成后要不要刷新相册，都需要读到进度。
 * Service 写 [state]，VM/UI 只读——单向数据流，避免 Service 反向持有 ViewModel。
 */
object FilmExportController {

    data class State(
        val running: Boolean = false,
        val progress: Float = 0f,
        /** 最近一次完成是否成功；null = 还没有完成过。 */
        val lastOk: Boolean? = null,
        /** 完成时间戳（UI 用来触发一次性提示后自清）。 */
        val finishedAt: Long = 0L,
        val message: String? = null,
        val progressText: String? = null,
    )

    private val _state = kotlinx.coroutines.flow.MutableStateFlow(State())
    val state: kotlinx.coroutines.flow.StateFlow<State> = _state

    internal fun onStart() {
        _state.value = State(running = true, lastOk = _state.value.lastOk, progressText = FilmExportProgress().text)
    }

    internal fun onProgress(progress: FilmExportProgress) {
        _state.value = _state.value.copy(progress = progress.percent / 100f, progressText = progress.text)
    }

    internal fun onFinish(ok: Boolean, message: String?) {
        _state.value = State(
            running = false,
            progress = if (ok) 1f else 0f,
            lastOk = ok,
            finishedAt = System.currentTimeMillis(),
            message = message,
        )
    }

    /** UI 消费完提示后清掉，避免重组时重复弹 Toast。 */
    fun consumeResult() {
        if (!_state.value.running) _state.value = _state.value.copy(finishedAt = 0L, message = null)
    }
}
