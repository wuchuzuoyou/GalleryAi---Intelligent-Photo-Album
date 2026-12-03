package com.galleryai.ui.animation

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing

/**
 * 传奇一瞬(xyz.shuncongci.leica 2.5.0)动画参数合集,参数取自反编译源码
 * (REA/JADX 逆向,2026-10;报告见会话记录)。
 *
 * 其"质感"来自三件套,与 OPPO 相册的 Polynomial10(见 [OppoInterpolators])是两条路线:
 *
 * 1. 贝塞尔求逆插值器(h9.a + o9.getInterpolation):对 cubic-bezier 先用 28 轮二分
 *    解 X(t)=输入 得参数 t,再代回 Y(t) 输出——即 gre/bezier-easing 算法。
 *    打开 = cubic-bezier(0.2, 0, 0, 1)(M3 emphasized decelerate),
 *    关闭 = cubic-bezier(0.4, 0, 0.8, 1)。
 *    Compose 的 CubicBezierEasing 内部就是同款求逆,无需自写。
 * 2. 单进度派生一切(a.s9.e):一条 0..1 进度驱动全部 chrome——
 *    子元素级联 起始点 = 0.1 + min(i,10)·0.035,alpha = smoothstep(归一化局部进度),
 *    translateY = (1-alpha)·8dp;幕布 alpha = smoothstep(p)·0.42;阴影 = 12dp·p。
 *    smoothstep(t)=t²(3-2t),全程代替线性淡入淡出。
 * 3. 比例关闭时长(s9.b):关闭动画 duration = 180ms + 100ms·当前展开进度,
 *    展开越多收得越从容。打开时长 580ms(紧凑布局 340ms),构造时传入。
 */
object LeicaMomentInterpolators {

    /** 打开/揭示 chrome(M3 emphasized decelerate;原配 340–580ms) */
    val Open: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** 关闭/收起(原配 180+100p ms 比例时长) */
    val Close: Easing = CubicBezierEasing(0.4f, 0f, 0.8f, 1f)

    /** 光圈拨盘/舞台视口 warp(R0.setAperture 420ms 与 b7.h 网格插值共用的曲线族) */
    val Dial: Easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

    /** smoothstep(t)=t²(3-2t):传奇一瞬的万能缓动(a.s9.e / a.t9 交叉淡化) */
    val Smoothstep: Easing = Easing { t ->
        val x = t.coerceIn(0f, 1f)
        x * x * (3f - 2f * x)
    }

    /**
     * 五次 smootherstep 6t⁵-15t⁴+10t³:智能构图状态机的段内缓动(l5.f/E1.y 原式)。
     * 比 smoothstep 更"静":两端二阶导为零,卡片堆起停无顿挫。
     */
    val Smootherstep: Easing = Easing { t ->
        val x = t.coerceIn(0f, 1f)
        ((6f * x - 15f) * x + 10f) * x * x * x
    }

    // ===== 智能构图(a.Q4/a.l5)状态机时长 =====

    /** 构图 overlay 进入:姿态从收拢散开到就位(l5 状态 0) */
    const val COMPOSITION_ENTER_MS = 700

    /** 构图 overlay 退出(l5 状态 1) */
    const val COMPOSITION_EXIT_MS = 650

    /** 构图候选切换/提交大形变(l5 状态 2;本版未启用,留作候选模型接入后使用) */
    const val COMPOSITION_MORPH_MS = 1450

    /** 打开时长(常规布局,a.s9 构造参数) */
    const val OPEN_MS = 580

    /** 打开时长(紧凑布局/小屏,a.s9 构造参数) */
    const val OPEN_MS_COMPACT = 340

    /**
     * 顶/底栏错峰档(占进度的比例)。源自 a.s9.e 的级联思想,但原版子项步进
     * 0.035 是为十余个子元素准备的;两条栏直接用会几乎同时出现,放大到 0.12
     * 才能读出"底栏跟上顶栏"的节奏。
     */
    const val BAR_STAGGER_FRACTION = 0.12f

    /** 级联第 i 项的起始点(0..1 进度域):0.1 + min(i,10)·0.035(a.s9.e 原式) */
    fun staggerStart(index: Int): Float = 0.1f + index.coerceAtMost(10) * 0.035f

    /** 子元素级联 alpha:smoothstep(局部进度),局部进度在 [start,1] 内归一化(a.s9.e 原式) */
    fun childAlpha(progress: Float, index: Int): Float {
        val start = staggerStart(index)
        val local = ((progress - start) / (1f - start)).coerceIn(0f, 1f)
        val x = local * local * (3f - 2f * local)
        return x
    }

    /** 子元素级联位移系数 = 1 - alpha,乘 8dp 即原版 translateY(a.s9.e 原式) */
    fun childRise(progress: Float, index: Int): Float = 1f - childAlpha(progress, index)

    /** 比例关闭时长(s9.b 原式):随当前展开进度线性增长,展开越多收得越从容 */
    fun closeDurationMs(currentProgress: Float): Int = (180 + 100 * currentProgress).toInt()
}
