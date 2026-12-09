package com.galleryai.ui.components

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import com.galleryai.data.MediaType
import com.galleryai.data.MediaStoreScanner.MediaItem
import com.galleryai.ui.animation.gallerySharedElement
import com.galleryai.ui.photos.LOW_RES_PREFETCH_PX
import com.galleryai.ui.theme.Radius

/** 占位色提升为静态:避免每个格子每次组合都重新分配。
 *  圆角:2026-11-08 恢复 4dp 微圆角,但**不用 `Modifier.clip`** —— 那会给每格
 *  新增一个 GraphicsLayer(正是当初"去圆角省开销"的原因)。这里用 drawWithCache
 *  在绘制期做路径裁剪,零图层、路径按尺寸缓存一次。 */
private val THUMB_PLACEHOLDER = Color.LightGray.copy(alpha = 0.2f)
private val THUMB_PLACEHOLDER_LIVE = Color(0xFFB0B0B0).copy(alpha = 0.55f)

/**
 * 绘制期圆角裁剪 + 实体相纸微高光轮廓:不额外分配图层,路径/画笔随尺寸缓存。
 * 顶部微高光 + 极淡外沿描边让浅色照片在纯白背景上也有清晰的立体边界。
 */
private fun Modifier.thumbRoundClip(radius: androidx.compose.ui.unit.Dp): Modifier =
    this.drawWithCache {
        val r = radius.toPx()
        val path = Path().apply {
            addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(r, r)))
        }
        val innerRimBrush = Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.28f),
            0.35f to Color.White.copy(alpha = 0.08f),
            1f to Color.Black.copy(alpha = 0.06f),
        )
        val rimStroke = Stroke(width = 0.8.dp.toPx())
        onDrawWithContent {
            clipPath(path) {
                this@onDrawWithContent.drawContent()
                drawPath(path, brush = innerRimBrush, style = rimStroke)
            }
        }
    }

/**
 * 网格缩略图单元:图片直接加载;视频取首帧 + 时长角标。
 * - 支持多选模式:勾选角标、未选中压暗、长按进入多选;
 * - [sharedKey] 非空时挂共享元素(谷歌相册式缩略图飞入大图);
 * - 解码尺寸默认 512px([targetSizePx] 可按实际单元格像素收紧);
 * - 不做 crossfade:快速滑动时每个新解码图都会跑一轮透明度动画,
 *   几十个并发 ValueAnimator + 重绘本身就是掉帧源,网格内直出更顺滑。
 *
 * 【滚动相位内化(P-波次根治)】fastScrolling/livePreview 不再作为参数传入:
 * 作为参数时,快滚/停稳/拖动的每次状态翻转都会让父级(items 作用域)整屏
 * 重组——所有格子重执行组合,热态实测 p50 ~75ms/帧的主成分。改为传
 * [fastPhaseAt] 稳定 provider(lambda 由调用方 remember 一次,identity 恒定),
 * 格子内部用逐格 derivedStateOf 求相位并选择 model:
 * - 内存缓存命中的格子,相位翻转前后 model 是**同一实例** → derived 值不变
 *   → **完全跳过重组**;
 * - 未命中(需要暂缓/切低清)的格子才重组——正是语义上必须变化的那部分。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaThumbnail(
    item: MediaItem,
    modifier: Modifier = Modifier,
    ratio: Float = 1f,
    contentScale: ContentScale = ContentScale.Crop,
    isSelected: Boolean = false,
    selectionMode: Boolean = false,
    sharedKey: String? = null,
    targetSizePx: Int = 512,
    /** 滚动相位 provider:0=正常 1=快滚暂缓 2=拖动快滚条(低清铺底)。
     *  必须由调用方 remember 一次(identity 恒定),内部读取易变状态。 */
    fastPhaseAt: (Int, android.net.Uri) -> Int = { _, _ -> 0 },
    /** 本格在网格中的条目下标(供 [fastPhaseAt] 计算与预热覆盖的距离)。 */
    itemIndex: Int = 0,
    /**
     * 正在被打开(转场中):该格改用 Fit 显示并**去掉灰色占位底**。
     * 目的:让飞行源内容的取景与查看器(完整照片)一致,且不露出灰框
     * (Fit 后四周留白若带灰底,飞行时会看到"灰框在收缩")。
     */
    openingFit: Boolean = false,
    /**
     * 入场动画相位 provider(0..1),null = 直接以终态出现。
     * 由 [com.galleryai.ui.photos.PhotosScreen] 的天块级 Animatable 提供——
     * **读取发生在 graphicsLayer 绘制期**,动画期间不产生任何重组;
     * 同一块内按 [enterIndex] 做 stagger(交错),形成自上而下的瀑布。
     */
    enterPhase: (() -> Float)? = null,
    /** 本格在块内的序号(0 起),决定交错延迟。 */
    enterIndex: Int = 0,
    /**
     * 轻量档(滚动**中**滑入,Spring Cascade)。
     *
     * 幅度演进史:14dp/460ms(vc159)→ 24dp/620ms(vc160)→ **38dp/820ms(vc165)**。
     * 前两次都是"加大一点"的保守调参,真机反馈始终是"只是快甩时有点感觉"。
     * vc165 换了诊断:入场时钟的**起跑点**是"块首刚进视口 1px",那一刻块首恰好贴在
     * 屏幕下边缘——慢速拖动 620ms 内块只上升约 200px,动画基本在屏幕外/最下方被
     * 裁掉的带状区里跑完;快速甩动时块整体扫过屏幕,动画才落到视线中央。
     * 也就是说,**同一个时间轴,滚动越快越看得见**——这才是"只有快滑明显"的成因,
     * 不是幅度太小。
     *
     * 时间轴受"块级一次性动画"的结构限制改不了(要彻底解决得让入场跟随滚动位置,
     * 属另一套机制),所以这一版把预算一次性给足:幅度超过全幅档、时钟拉到 820ms、
     * 交错放宽到相位的 11%,并让 alpha 在前 30% 就到位——**看到的是位移,不是从
     * 白底里淡出来**。淡入慢会让块在屏幕边缘"从无到有",读起来像占位加载。
     */
    enterSubtle: Boolean = false,
    cellPadding: androidx.compose.ui.unit.Dp = 1.dp,
    cornerRadius: androidx.compose.ui.unit.Dp = Radius.micro,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val interaction = remember { MutableInteractionSource() }
    val imageLoader = remember { context.imageLoader }
    // 多选滑动选中:把自己的屏幕矩形注册进命中表,离开组合时注销
    val selectionRects = LocalSelectionRects.current
    if (selectionMode && selectionRects != null) {
        androidx.compose.runtime.DisposableEffect(item.uri, selectionMode) {
            onDispose { selectionRects.remove(item.uri.toString()) }
        }
    }
    // 请求对象按 uri/尺寸记忆化(不含 fastScrolling:避免快滚状态翻转时
    // 全部格子重建请求,快滚期间已解码的结果得以复用)
    val request = remember(item.uri, item.mediaType, targetSizePx) {
        ImageRequest.Builder(context)
            .data(item.uri)
            .size(targetSizePx)
            .crossfade(false)
            .build()
    }
    // 低清兜底请求:尺寸固定 96px,与 PhotosScreen 的低清预热层 key 对齐。
    // 仅快滚时可能被选用,平时不发起(不占解码线程)。
    val lowResRequest = remember(item.uri, item.mediaType) {
        ImageRequest.Builder(context)
            .data(item.uri)
            .size(LOW_RES_PREFETCH_PX)
            .crossfade(false)
            .build()
    }
    // 滚动相位处理(逐格派生,P-波次根治的核心):
    // - isLive:仅拖动边沿翻转(极简分支结构切换,固有成本);
    // - modelState:值 = 具体请求实例。**内存缓存命中的格子相位翻转前后
    //   model 是同一实例 → derived 值不变 → 完全跳过重组**;只有语义上
    //   必须变化的格子(暂缓/切低清/补齐)才重组。
    // 注意不要在组合作用域直接读相位值——那会让命中格子也随翻转重组。
    val isLiveState = remember(item.uri) {
        androidx.compose.runtime.derivedStateOf { fastPhaseAt(itemIndex, item.uri) == 2 }
    }
    val modelState = remember(item.uri, item.mediaType, targetSizePx) {
        androidx.compose.runtime.derivedStateOf {
            when (fastPhaseAt(itemIndex, item.uri)) {
                2 -> lowResRequest
                1 -> {
                    val fullKey = request.memoryCacheKey
                    when {
                        fullKey != null && imageLoader.memoryCache?.get(fullKey) != null -> request
                        else -> {
                            val lowKey = lowResRequest.memoryCacheKey
                            if (lowKey != null && imageLoader.memoryCache?.get(lowKey) != null) {
                                lowResRequest
                            } else {
                                null
                            }
                        }
                    }
                }
                else -> request
            }
        }
    }
    val model = modelState.value
    val isLive = isLiveState.value
    // 拖动快滚条中(livePreview):极简渲染分支——拖动中每帧 scrollToItem 跨几十块,
    // LazyGrid 每帧要组合整屏 30 格完整单元格(交互/状态注册/共享元素/角标),
    // 实测 p50 105ms/帧主线程压死 → 整屏空白(方案实测:白屏 75~100%)。
    // 极简格只保留"几何 + 灰骨架 + 低清图",组合成本降到零头,
    // 拖动中即有内容可见(《快滚拖动白屏优化方案》P0 修正实现)
    if (isLive) {
        Box(
            modifier = modifier
                .aspectRatio(ratio)
                .then(if (cellPadding > 0.dp) Modifier.padding(cellPadding) else Modifier)
                .background(THUMB_PLACEHOLDER_LIVE),
        ) {
            coil.compose.AsyncImage(
                model = lowResRequest,
                contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )
        }
        return
    }
    // 快滚感知加载(小米相册方案·正解 + 低清兜底):命中的内存缓存照常直出,
    // 未命中的**暂缓发起请求**(model=null 只出占位),停稳后 fastScrolling 复原、
    // 请求自动补齐。此前实现用 READ_ONLY/DISABLED 缓存策略——请求照发、
    // 解码结果又不写缓存,变成"更贵的加载+停稳全量重解码"(实测掉帧 2%+),
    // 与小米"快速滑动暂停重载"的本意相反。
    //
    // 【低清兜底】快甩跨度过大时全尺寸预热盖不住,未命中即白屏。此处追加:
    // 全尺寸 miss 时退而求其次用 96px 低清缓存(key 独立),快滚看到的是
    // 模糊缩略图而非空白块,停稳后 fastScrolling 复原 → 自动升级为全尺寸。
    // (决策逻辑已整体上移进 modelState 派生;此处只消费结果)

    // 性能:不做逐格按压缩放动画——每个格子一套 Animatable+按压监听,快滑时
    // 每帧组合 10-20 格的开销可观;按压反馈交给水波纹(indication),观感不劣化。

    Box(
        modifier = modifier
            // 入场动画(2026-11-01 Stagger + Spring Cascade;11-02 加大幅度;
            // vc159 增加滚动轻量档 + 修正回弹强度;vc160/vc165 两次按真机反馈加大):
            // 每格延迟 = 序号 × 相位比例(封顶),位移自下而上,
            // 缓动用 easeOutBack 做过冲——峰值 1.074(7.4% 过冲),38dp 档回弹 2.8dp,
            // 读起来是"弹上来稳住"。相位值在绘制期读取,零重组。
            // 12dp/3% 那版真机反馈"几乎看不见",故全幅档位移翻倍;
            // 而 s=0.45 那版回弹只有 0.18dp(见 easeOutBack 注释),等于没弹。
            // 滚动档:14dp→24dp→38dp;38dp 已**大于**全幅档 28dp,是刻意的——
            // 滚动档要在"画面本身正在移动"的背景噪声里被读出来,幅度必须压过它。
            // 全幅档是静止出现(首屏/切挡),观众注意力已在画面上,反而不用那么大。
            .graphicsLayer {
                val fn = enterPhase
                // 被点开的那一格立刻回到终态:飞行源不能带着入场透明度出发
                if (fn != null && !openingFit) {
                    val p = fn()
                    val rise = if (enterSubtle) 38.dp else 28.dp
                    // 交错比例:滚动档 11%(封顶 55%)、全幅档 7%(封顶 45%)。
                    // 滚动档放宽是因为它时钟更长(820 vs 720),绝对延迟 90ms/格
                    // vs 50ms/格,瀑布感更明确;封顶比例也更高,避免长块前半段挤成一团。
                    val start = (enterIndex * (if (enterSubtle) 0.11f else 0.07f))
                        .coerceAtMost(if (enterSubtle) 0.55f else 0.45f)
                    val t = ((p - start) / (1f - start)).coerceIn(0f, 1f)
                    val e = easeOutBack(t)
                    // 滚动档 alpha 前 30% 就拉满:块在屏幕最下方"从无到有"会被读成
                    // 占位加载,而不是入场;限制可见时间留给位移,观感才对。
                    alpha = if (enterSubtle) (t / 0.3f).coerceIn(0f, 1f)
                        else e.coerceIn(0f, 1f)
                    translationY = rise.toPx() * (1f - e)
                }
            }
            .aspectRatio(ratio)
            .then(if (cellPadding > 0.dp) Modifier.padding(cellPadding) else Modifier)
            .then(if (cornerRadius > 0.dp) Modifier.thumbRoundClip(cornerRadius) else Modifier)
            // 共享元素门控跟随 model:占位格(null)本就没有可飞的源,不挂;
            // 真图格恒挂——命中缓存的格子翻转相位时 model 不变 → 门控不变
            // → 不产生重组(比按相位门控少一半波次)
            .then(
                if (sharedKey != null && model != null) Modifier.gallerySharedElement(sharedKey)
                else Modifier
            )
            // 滑动选中:多选模式下注册屏幕矩形(boundsInRoot),供拖选手势命中
            .then(
                if (selectionMode && selectionRects != null) {
                    Modifier.onGloballyPositioned { coords ->
                        selectionRects[item.uri.toString()] = coords.boundsInRoot()
                    }
                } else {
                    Modifier
                }
            )
            .combinedClickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick,
                onLongClick = onLongClick,
            )
    ) {
        AsyncImage(
            // ImageRequest 记忆化:每次重组都 new 一个请求实例会被 Coil 判定为
            // "新请求",即使命中内存缓存也要重走主线程装配,滑动时被反复重组
            // 的格子会放大成明显掉帧;按 uri 记住请求对象即可消除
            model = model,
            contentDescription = item.displayName,
            // 转场期(openingFit)改用 Fit:源侧取景与查看器完整照片一致
            contentScale = if (openingFit) ContentScale.Fit else contentScale,
            modifier = Modifier
                .matchParentSize()
                .background(
                    when {
                        openingFit -> Color.Transparent          // 转场期:不露灰框
                        isLive -> THUMB_PLACEHOLDER_LIVE
                        else -> THUMB_PLACEHOLDER
                    }
                ),
        )
        if (item.mediaType == MediaType.VIDEO) {
            Text(
                text = formatDuration(item.durationMs),
                color = Color.White,
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            )
        }
        // RAW/UltraRAW 标识（2026-09-28,用户需求）:图片项左下角,LEICA 一瞬式胶囊。
        // 非图项 rememberRawKind 同步返回 NONE(无 IO);DNG 项 4KB 探针异步判定。
        if (item.mediaType == MediaType.IMAGE) {
            val rawKind = rememberRawKind(item.uri, item.displayName, item.mediaType)
            if (rawKind != RawKind.NONE) {
                RawBadgePill(
                    kind = rawKind,
                    compact = true,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp),
                )
            }
        }
        // 徕卡一瞬标识（2026-10-01）:JPEG 头部探针命中 XMP Legend.* 时,
        // 左下角 LEICA 取景框标（与 RAW 标互斥:徕卡一瞬走 JPEG,RAW 走 DNG）。
        // 2026-11-08 扩到老版本:旧版导出的 Pictures/LeicaMoment/LEICA_*.jpg 没有
        // 任何内容标记,bucketName 参与判定（零 IO 先判,命中连 64KB 都不读）。
        if (item.mediaType == MediaType.IMAGE) {
            val leica = com.galleryai.leica.rememberLeicaMoment(
                item.uri, item.displayName, item.mediaType, item.bucketName,
            )
            if (leica) {
                com.galleryai.leica.LeicaBadge(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp),
                )
            }
        }
        if (selectionMode) {
            if (!isSelected) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(Color.Black.copy(alpha = 0.25f))
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .size(22.dp)
                    .background(
                        if (isSelected) MaterialTheme.colorScheme.primary
                        else Color.Black.copy(alpha = 0.45f),
                        CircleShape
                    )
                    .border(1.5.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = "已选择",
                        tint = Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

/**
 * easeOutBack(t, s):末端轻微过冲的回弹缓动,`s` 直接就是回弹强度系数。
 *
 * ⚠️ 真实峰值(2026-11-06 vc159 数值验证,别再用注释里的口头数字):
 * s=0.22 → 1.0011(+0.11%)· s=0.45 → **1.0064(+0.64%)** · s=1.0 → 1.0370(+3.7%)
 * · s=1.4 → **1.0740(+7.4%)** · s=1.7 → 1.0998(+10%) · s=2.7 → 1.213(+21%)
 *
 * 历史坑:2026-11-01 那版传 s=0.45 并在注释里写"峰值约 1.08(8% 过冲)",
 * 实测只有 **0.64%** —— 28dp 位移对应的回弹是 **0.18dp**,肉眼等于没有,
 * 所以"Spring Cascade"实际上一直是纯 easeOut。vc159 把默认值提到 1.4(真 7.4%),
 * 28dp 档回弹 2.1dp、14dp 档 1.0dp,才读得出"弹一下再稳住"。
 *
 * 纯函数、无分配,适合在绘制期逐帧调用。
 */
private fun easeOutBack(t: Float, s: Float = 1.4f): Float {
    val u = t - 1f
    return 1f + (s + 1f) * u * u * u + s * u * u
}

fun formatDuration(ms: Long): String {
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
