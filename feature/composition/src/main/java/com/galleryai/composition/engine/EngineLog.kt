package com.galleryai.composition.engine

/**
 * 引擎诊断日志开关:分析链路的 timing/候选统计等 I 级日志量大,
 * release 包默认静默(宿主按 debuggable 打开),E 级降级日志不受此门控。
 * 宿主打开方式:`EngineLog.enabled = 应用是 debug 包`(见 GalleryAiApp)。
 */
object EngineLog {
    @Volatile
    var enabled: Boolean = false

    fun i(tag: String, msg: String) {
        if (enabled) android.util.Log.i(tag, msg)
    }

    fun w(tag: String, msg: String) {
        if (enabled) android.util.Log.w(tag, msg)
    }
}
