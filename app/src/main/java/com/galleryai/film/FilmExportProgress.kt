package com.galleryai.film

internal data class FilmExportProgress(
    val percent: Int = 0,
    val phase: Phase = Phase.PREPARING,
) {
    enum class Phase(val label: String) {
        PREPARING("读取 RAW"),
        RENDERING("显影中"),
        SAVING("保存到相册"),
        CANCELLING("正在取消"),
    }

    val text: String get() = if (phase == Phase.RENDERING) "${phase.label} $percent%" else phase.label
    val compactText: String get() = if (phase == Phase.RENDERING) "$percent%" else phase.label
    val canCancel: Boolean get() = phase == Phase.PREPARING || phase == Phase.RENDERING

    fun rendered(fraction: Float): FilmExportProgress {
        if (!canCancel || !fraction.isFinite()) return this
        // The final 5% represents encoding and writing the finished photo.
        val step = 5 + (fraction.coerceIn(0f, 1f) * 89).toInt()
        return FilmExportProgress(maxOf(percent, step), Phase.RENDERING)
    }

    fun saving() = FilmExportProgress(95, Phase.SAVING)
}
