package com.galleryai.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * 多选滑动选中的命中注册表:多选模式下,每个可见缩略图把自己的屏幕矩形
 * (boundsInRoot)注册进来;拖选手势用指针位置做命中测试。
 * 普通可变 Map 即可——注册(布局回调)与命中(手势)都在主线程,且命中
 * 结果不需要触发重组。缩略图离开视口时通过 onDispose 自动注销。
 */
val LocalSelectionRects = compositionLocalOf<MutableMap<String, Rect>?> { null }

private fun hitTest(pos: Offset, rects: Map<String, Rect>): String? =
    rects.entries.firstOrNull { it.value.contains(pos) }?.key

/**
 * 多选滑动选中(谷歌相册式):长按不抬手继续拖动,划过的缩略图批量选中。
 * 挂在网格容器上,手势在 Initial pass 观察(先于子级):
 * - 按下后先放行——网格正常滚动,不受影响;
 * - 长按超时仍未超过 touchSlop → 判定为拖选起始:消费后续所有位移阻止滚动,
 *   指针划过的格子逐个回调 [onHit](已由长按进入多选,划过即追加选中);
 * - 拖选期间指针贴住上/下边缘时自动滚动列表,新滑入视口的格子继续被选中;
 * - 第二根手指按下视为缩放/切挡手势,立即让位。
 *
 * 坐标系:手势指针位置 + 容器 root 原点 = 组合根坐标,与注册表
 * (boundsInRoot)一致。
 */
fun Modifier.selectionDragSelect(
    gridState: LazyGridState,
    rects: MutableMap<String, Rect>,
    onHit: (String) -> Unit,
): Modifier = composed {
    var origin = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(Offset.Zero) }.value
    val density = LocalDensity.current
    // 受限协程(PointerInputScope)内不能直接调 suspend scrollBy,经外部 scope 调度
    val scope = rememberCoroutineScope()
    Modifier
        .onGloballyPositioned { origin = it.boundsInRoot().topLeft }
        .pointerInput(rects) {
            awaitEachGesture {
                val down = awaitFirstDown(
                    pass = PointerEventPass.Initial,
                    requireUnconsumed = false,
                )
                val downTime = down.uptimeMillis
                val downPos = down.position
                val slop = viewConfiguration.touchSlop
                val longPressMs = viewConfiguration.longPressTimeoutMillis
                val edgePx = with(density) { 64.dp.toPx() }
                var dragSelecting = false
                var lastHit: String? = null
                var lastScrollMs = 0L
                while (true) {
                    val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id && it.pressed }
                    if (change == null) break
                    if (!dragSelecting) {
                        // 第二根手指落下 → 缩放/切挡手势,让位
                        if (event.changes.any { it.pressed && it.id != down.id }) break
                        val timedOut = change.uptimeMillis - downTime >= longPressMs
                        // 超时判定必须先于 slop:长按窗口过后首个 MOVE 可能一步超过 slop
                        // (快甩/合成事件),此时应进拖选而非让位给网格滚动
                        if (!timedOut && (change.position - downPos).getDistance() > slop) break
                        if (timedOut) {
                            dragSelecting = true
                            // 长按那张立即选中(子级 combinedClickable 的 onLongClick
                            // 同一刻也会触发 enterSelection,二者幂等)
                            hitTest(downPos + origin, rects)?.let { hit ->
                                lastHit = hit
                                onHit(hit)
                            }
                        }
                    } else {
                        // 拖选:消费位移,网格不滚动,事件不再落回子级
                        event.changes.forEach { c ->
                            if (c.positionChanged()) c.consume()
                        }
                        val hit = hitTest(change.position + origin, rects)
                        if (hit != lastHit) {
                            lastHit = hit
                            if (hit != null) onHit(hit)
                        }
                        // 边缘自动滚动:越贴近边缘越快(0.15→1.0 px/ms)
                        val h = size.height.toFloat()
                        val y = change.position.y
                        val speed = when {
                            y < edgePx -> -(0.15f + 0.85f * ((edgePx - y) / edgePx))
                            y > h - edgePx -> 0.15f + 0.85f * ((y - (h - edgePx)) / edgePx)
                            else -> 0f
                        }
                        if (speed != 0f) {
                            val now = change.uptimeMillis
                            val dt = if (lastScrollMs == 0L) 16L else now - lastScrollMs
                            lastScrollMs = now
                            scope.launch { gridState.scrollBy(speed * dt) }
                        } else {
                            lastScrollMs = 0L
                        }
                    }
                }
            }
        }
}
