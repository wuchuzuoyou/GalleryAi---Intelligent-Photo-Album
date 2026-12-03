package com.galleryai.ui.animation

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier

/**
 * 跨导航目的地的共享元素动画基建(谷歌相册式"缩略图飞入大图")。
 *
 * - [LocalSharedTransitionScope]:AppNavHost 里的 SharedTransitionLayout 提供
 * - [LocalNavAnimatedVisibilityScope]:每个 NavHost 目的地的内容作用域提供
 *
 * 两处都可用时,[Modifier.gallerySharedElement] 才生效;否则原样返回
 * (例如从搜索页打开查看器时没有配对的网格单元,自然退化为普通转场)。
 */
@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }

val LocalNavAnimatedVisibilityScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.gallerySharedElement(
    key: String,
    /** 飞行时长覆盖 (打开ms to 关闭ms);null = 查看器照片默认 288/210。 */
    durations: Pair<Int, Int>? = null,
): Modifier {
    val shared = LocalSharedTransitionScope.current
    val animated = LocalNavAnimatedVisibilityScope.current ?: return this
    return if (shared != null) {
        with(shared) {
            // 网格缩略图(Crop)与查看器大图(Fit)取景不同,内容并非逐像素一致,
            // 按官方指南用 sharedBounds:两侧内容在飞行矩形内交叉淡化,
            // 避免 sharedElement 单侧内容 Fit 悬浮产生黑边/白边的怪异观感
            //
            // 曲线/时长 = OPPO 相册参数:查看器照片 打开 288ms/关闭 210ms;
            // seamless 页面转场(相册卡→详情) 打开 380ms/关闭 320ms(报告 1.3)。
            // 插值器同为 Polynomial10 家族,按飞行方向(矩形放大/缩小)自动选边
            //
            // 内容策略(用户反馈"从预览图延展成照片,不要从点开始闪烁"):
            // - exit = None:源侧内容(打开时=网格预览图/关闭时=查看器大图)全程
            //   保持可见并随矩形连续缩放——即"预览图延展",内容零跳变;
            // - enter = 延迟淡入:目标侧内容(打开时=Fit 大图)在后 55% 飞行时段
            //   淡入接管,落地时完成替换。相比双向交叉淡化(旧版,内容先淡出再
            //   淡入=从无到有的闪烁感),单向延迟接管起跳帧与网格所见逐像素一致。
            // 前提:页面级转场必须为 None(AppNavHost viewer 路由),否则整页 alpha
            // 会牵连飞行元素半透明,透出原地缩略图形成重影。
            val (openMs, closeMs) = durations ?: (288 to 210)
            this@gallerySharedElement.sharedBounds(
                rememberSharedContentState(key = key),
                animatedVisibilityScope = animated,
                enter = fadeIn(
                    tween(
                        (openMs * 0.55f).toInt(),
                        delayMillis = (openMs * 0.45f).toInt(),
                    )
                ),
                exit = ExitTransition.None,
                boundsTransform = { initial, target ->
                    val opening =
                        target.width * target.height >= initial.width * initial.height
                    if (opening) {
                        tween(openMs, easing = OppoInterpolators.Open)
                    } else {
                        tween(closeMs, easing = OppoInterpolators.Close)
                    }
                },
                // 飞行元素提升到 SharedTransitionOverlay 最高层(默认 true,保持显式):
                // overlay 模式下元素只画一份且高于一切页面内容——非 overlay 模式(false)
                // 会在两侧页面各自绘制,照片流页内飞行的矩形会被相邻格子的缩略图遮挡
                // (用户反馈"打开动画被其他照片遮挡")。
                // overlay 的两个历史副作用均已由配套修复化解:
                // · 盖 chrome → PhotoViewerScreen 的 chrome 转场落定后才延迟淡入
                // · 被整页 alpha 牵连半透明 → viewer 路由 enter/popExit 已置 None
                // 【黑段排查结论】曾改 false 做对照:黑段依旧(帧测 ~200ms 全屏纯黑),
                // 故 overlay 不是黑段来源,已回滚为 true(overlay 模式才会让飞行元素
                // 高于各层、不被相邻格子遮挡)。
                renderInOverlayDuringTransition = true,
            )
        }
    } else {
        this
    }
}

/**
 * 共享元素 key 约定:按"打开查看器的来源"加前缀,避免不同网格
 * (照片流/相册/收藏/搜索)对同一张照片争抢同一个 key 导致飞入起点错乱。
 */
object SharedKeys {
    /** 收藏入口卡(相册页)↔ 收藏页根容器的 seamless key */
    const val FAV_CARD = "ac_favorites"

    /** 相册卡(相册页)↔ 相册详情根容器的 seamless key(OPPO seamless 页面转场) */
    fun albumCard(bucketId: Long): String = "ac_$bucketId"

    fun forViewer(bucketId: Long, uri: String): String = when (bucketId) {
        -1L -> "p_$uri"                       // 照片流
        -2L -> "f_$uri"                       // 收藏
        -3L -> "s_$uri"                       // 搜索(无配对网格,退化为普通转场)
        else -> "a_${bucketId}_$uri"          // 相册详情
    }

    fun photos(uri: String) = "p_$uri"
    fun album(bucketId: Long, uri: String) = "a_${bucketId}_$uri"
    fun favorites(uri: String) = "f_$uri"
}
