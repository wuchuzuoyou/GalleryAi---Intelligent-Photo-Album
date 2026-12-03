package com.galleryai.composition.engine

/**
 * 分析失败原因的用户可读化。
 *
 * 此前失败直接把 `e.message` 丢到界面上:多数情况是 `null`(显示"分析失败"),
 * 少数是 "decodeStream returned null" 这类只有开发者能读懂的话。用户既不知道
 * 发生了什么,也不知道下一步该做什么。
 *
 * 这里只做一件事:把异常分成**用户能行动**的几类,每类给一句"怎么办"。
 * 无法归类时保留原始类型与 message(排查仍需细节),但不伪装成已知原因。
 */
object AnalysisFailure {

    fun describe(t: Throwable): String = when {
        t is OutOfMemoryError ->
            "内存不足：这张照片太大，可重启应用后再试"

        t is SecurityException ->
            "没有读取这张照片的权限：请在系统设置里允许访问照片后重试"

        t is java.io.FileNotFoundException ->
            "照片已不存在：可能被移动或删除，请刷新相册"

        t is java.io.IOException ->
            "读取照片失败：文件可能损坏或暂时不可用，可稍后重试"

        isDecodeProblem(t) ->
            "这张照片解码失败：格式可能不受支持(如部分 HEIF / 特殊编码)"

        t is IllegalStateException ->
            "分析引擎状态异常：可退出后重新进入；若反复出现请反馈"

        else ->
            "分析失败：" + (t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName)
    }

    private fun isDecodeProblem(t: Throwable): Boolean {
        val m = t.message?.lowercase() ?: return false
        return "decode" in m || "bitmap" in m || "image" in m
    }
}
