package com.galleryai.composition.engine

import android.os.SystemClock

/**
 * 用户交互节拍器（2026-11-01,v4.6.0 流畅度）。
 *
 * 存在的唯一理由：让**后台重负载**（构图模型的 ONNX 会话初始化）避开用户手感最敏感的
 * 窗口。此前 `CompositionWarmup` 是「启动后固定 1.5s 开跑」——而冷启动到用户第一次滑动
 * 通常只要 0.5~2s，两个 ONNX 会话（NIMA 12.8MB + u2netp 4.5MB）的加载 / 图优化恰好
 * 压在这次滑动上，在渲染线程同核竞争。
 *
 * 这里不引入状态订阅、不持有 Compose 状态：网格只需在滚动开始/结束时 [markInteraction]，
 * 预热侧轮询 [idleSince] 决定何时动手。跨模块（app ↔ feature:composition）用 object 直连，
 * 与 [EngineLog] 同风格，避免为一个布尔节拍引入 Hilt 依赖边。
 */
object InteractionGate {

    @Volatile
    private var lastInteractionMs: Long = 0L

    /** 网格/查看器开始或结束滚动、手指按下等"用户在动"的时刻调用。 */
    fun markInteraction() {
        lastInteractionMs = SystemClock.elapsedRealtime()
    }

    /** 距最近一次交互已静默多少毫秒（未发生过视为很久以前，可立即开跑）。 */
    fun idleForMs(): Long {
        val last = lastInteractionMs
        if (last == 0L) return Long.MAX_VALUE
        return SystemClock.elapsedRealtime() - last
    }
}
