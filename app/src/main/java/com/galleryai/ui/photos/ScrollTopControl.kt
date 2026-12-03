package com.galleryai.ui.photos

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 「回到顶部」悬浮玻璃按钮的跨组件状态(2026-11-09,vc185)。
 *
 * ## 为什么要单独抽一个对象
 * 按钮必须画在 NavHost 采集层**之外**(在采集层内部再采自己会自引用,见
 * `GlassScrollTopButton` 的注释),而"什么时候该出现"完全取决于页面里的
 * `LazyGridState`。两边隔着一次组合层级,于是用这个极小的状态持有者接线:
 *
 * - 页面内:读网格首项下标 → 写 [visible];监听 [request] → 执行滚动;
 * - 外层(MainScreen):读 [visible] 决定画不画;点击 → [scrollToTop]。
 *
 * 用"请求序号 + LaunchedEffect"而不是回调,是因为页面可能尚未组合(不在照片 tab),
 * 此时点击本来也不会有按钮出现;加一而不是传事件,幂等且不会丢。
 */
class ScrollTopControl {

    /** 页面内写、外层读:是否显示按钮。 */
    internal var visible by mutableStateOf(false)

    /** 外层写(自增)、页面内读:滚动请求序号。 */
    internal var request by mutableIntStateOf(0)

    /** 外层点击时调用:请页面把网格滚回顶部。 */
    fun scrollToTop() {
        request++
    }
}
