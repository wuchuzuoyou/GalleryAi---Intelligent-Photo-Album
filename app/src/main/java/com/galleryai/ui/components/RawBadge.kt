package com.galleryai.ui.components

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galleryai.data.MediaType
import com.galleryai.ui.settings.BadgeStyle
import com.galleryai.ui.settings.BadgeTier
import com.galleryai.ui.settings.DotMode
import com.galleryai.ui.settings.LargeMode
import com.galleryai.ui.settings.LocalBadgeStyle
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 照片的 RAW 类型：普通 DNG / 小米 UltraRAW / 非 RAW。 */
enum class RawKind { NONE, RAW, ULTRA }

/** 列表态角标高度（vc181 起由 [BadgeStyle] 下发，这里只作兜底引用）。 */
internal val BadgeChipHeight = 14.dp

/** 经典档（vc180）的文字软阴影：0.65 / 2f 比默认更实更紧。 */
internal const val BadgeChipShadowAlpha = 0.65f
internal const val BadgeChipShadowBlur = 2f

/** 框线到文字的水平空隙（× 框高）。0.16 时只剩 1.4px、读作"双竖线"，0.20 定稿。 */
internal const val BadgeChipTextInsetFactor = 0.20f

/**
 * 取景框的绘制参数。**默认值 = vc180 的旧几何**（线宽 h×0.09、圆头、
 * 贴边无圆角、臂长 h×0.30），所以老调用点不传 spec 时行为逐像素不变。
 */
internal data class FrameSpec(
    /** 线宽（dp）；0 = 按框高 0.09 比例 */
    val strokeDp: Float = 0f,
    /** true = Round 圆头（旧），false = Butt 平切 */
    val capRound: Boolean = true,
    /** 拐角外圆角；0 = 直角（旧） */
    val cornerRadiusDp: Float = 0f,
    /** 框线相对外框的内收量；0 = 贴边（旧，半线宽溢出边界） */
    val insetDp: Float = 0f,
    /** 臂长（dp）；0 = 按框高 0.30 比例 */
    val armHDp: Float = 0f,
    val armVDp: Float = 0f,
    /** false = 只画左上 + 右下两个对角（"基础档"备选形态） */
    val fourCorners: Boolean = true,
)

/**
 * RAW/UltraRAW 判别器（2026-09-28 实测标定）：
 * - 扩展名 `.dng` = RAW 家族（与查看器 HNCS 入口同口径）；
 * - UltraRAW 与普通 DNG 的区分：小米 UltraRAW 的 DNG 在文件头 ~760B 处
 *   （IFD0 ASCII tag 值区）写有 "ultraraw" 字符串，普通 RAW（专业模式单帧 DNG）
 *   没有该字段（实测 6 张样片：5 UltraRAW 命中、1 普通 RAW 无命中）；
 *   读前 4KB 即可可靠判定，无需解析 TIFF 全量。
 * - 结果按 uri 全局缓存（网格复组合/翻页不再重复读流）。
 */
object RawBadgeDetector {

    private val cache = ConcurrentHashMap<String, RawKind>()
    private const val PROBE_BYTES = 4096

    fun detect(context: Context, uri: Uri, displayName: String): RawKind {
        val key = uri.toString()
        cache[key]?.let { return it }
        val kind = if (displayName.endsWith(".dng", ignoreCase = true)) {
            try {
                context.contentResolver.openInputStream(uri)?.use { ins ->
                    val head = ByteArray(PROBE_BYTES)
                    var off = 0
                    while (off < head.size) {
                        val n = ins.read(head, off, head.size - off)
                        if (n < 0) break
                        off += n
                    }
                    val headStr = String(head, 0, off, Charsets.ISO_8859_1)
                    if (headStr.contains("ultraraw", ignoreCase = true)) RawKind.ULTRA
                    else RawKind.RAW
                } ?: RawKind.NONE
            } catch (t: Throwable) {
                android.util.Log.w("RawBadge", "detect failed: $uri ${t.message}")
                RawKind.NONE
            }
        } else {
            RawKind.NONE
        }
        if (kind != RawKind.NONE) cache[key] = kind
        android.util.Log.i("RawBadge", "detect $displayName -> $kind")
        return kind
    }
}

/**
 * 异步判别 RAW 类型（组合不阻塞：非 DNG 同步 NONE，DNG 才发起 4KB 探针读）。
 */
@Composable
fun rememberRawKind(uri: Uri, displayName: String, mediaType: MediaType): RawKind {
    val context = androidx.compose.ui.platform.LocalContext.current
    // 快路径：非 DNG 直接 NONE（大多数项，无 IO 无状态挂载）
    if (mediaType != MediaType.IMAGE || !displayName.endsWith(".dng", ignoreCase = true)) {
        return RawKind.NONE
    }
    val kind by produceState(initialValue = RawKind.RAW, uri) {
        value = withContext(Dispatchers.IO) {
            RawBadgeDetector.detect(context, uri, displayName)
        }
    }
    return kind
}

/**
 * 取景框角标（vc181）。三级共用：RAW / U·RAW / LEICA —— 差别只在
 * 文字、色点、框线白度（RAW 更淡一档），几何与高度完全一致。
 *
 * - [onPhoto] = true（网格角标）：95% 白字 + 按样式给暗舱 / 软阴影。
 * - [onPhoto] = false（查看器顶栏等实底容器）：主题 onSurface 深色字，
 *   强制无暗舱无阴影 —— 白底上再叠 24% 黑舱会变成一块脏灰。
 * - [scale] 只给大图态用（20dp 基准），列表态恒为 1。
 */
@Composable
internal fun BadgeChipCore(
    tier: BadgeTier,
    modifier: Modifier = Modifier,
    onPhoto: Boolean = true,
    scale: Float = 1f,
) {
    val st = LocalBadgeStyle.current
    val (padStart, padEndRaw) = st.paddings(tier)
    // Compose 的 letterSpacing 会在**最后一个字母后面**也留一份间距，等于悄悄加宽了右侧。
    // 光学补偿要求右侧真的比左侧窄，所以这里把末尾那份追踪减掉（仅新方案档）。
    val trailingSp = when (tier) {
        BadgeTier.RAW -> st.rawTrackingSp
        BadgeTier.ULTRA -> if (st.dot == DotMode.FONT) 0.3f else 0.4f
        BadgeTier.LEICA -> st.leicaTrackingSp
    }
    val padEnd = if (st.optical) padEndRaw - trailingSp else padEndRaw
    val textColor = if (onPhoto) {
        Color.White.copy(alpha = st.textAlpha)
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
    }
    val frameColor = if (onPhoto) {
        Color.White.copy(alpha = st.frameAlphaFor(tier))
    } else {
        // 实底上不需要"退居其次"的半透明白，改用主题色（深色字 → 灰框）
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    }
    val scrim = if (onPhoto && st.scrimAlpha > 0f) {
        Color.Black.copy(alpha = st.scrimAlpha)
    } else {
        null
    }
    // 经典档靠文字软阴影扛亮底（暗舱档不需要，有暗舱还加影子会糊成一团）
    val textShadow = if (onPhoto && st.shadow) {
        androidx.compose.ui.graphics.Shadow(
            color = Color.Black.copy(alpha = BadgeChipShadowAlpha),
            offset = Offset(0.5f, 1f),
            blurRadius = BadgeChipShadowBlur,
        )
    } else {
        null
    }
    ViewfinderFrame(
        height = (BadgeStyle.HEIGHT_DP * scale).dp,
        paddingStart = (padStart * scale).dp,
        paddingEnd = (padEnd * scale).dp,
        frameColor = frameColor,
        spec = FrameSpec(
            strokeDp = st.strokeDp * scale,
            capRound = st.capRound,
            cornerRadiusDp = st.cornerRadiusDp * scale,
            insetDp = st.insetDp * scale,
            armHDp = st.armHDp * scale,
            armVDp = st.armVDp * scale,
            fourCorners = if (tier == BadgeTier.RAW) st.fourCorners else true,
        ),
        background = scrim,
        backgroundRadius = (st.scrimRadiusDp * scale).dp,
        shadow = onPhoto && st.shadow,
        modifier = modifier,
    ) {
        val fontSize = (BadgeStyle.TEXT_SP * scale).sp
        when (tier) {
            BadgeTier.RAW -> Text(
                text = "RAW",
                color = textColor,
                fontSize = fontSize,
                fontWeight = FontWeight.Bold,
                lineHeight = fontSize,
                style = androidx.compose.ui.text.TextStyle(
                    letterSpacing = (st.rawTrackingSp * scale).sp,
                    shadow = textShadow,
                ),
            )

            BadgeTier.ULTRA -> if (st.dot == DotMode.FONT) {
                // vc180 的做法：整串一个 Text，中点来自字体
                Text(
                    text = "U·RAW",
                    color = textColor,
                    fontSize = fontSize,
                    fontWeight = FontWeight.Bold,
                    lineHeight = fontSize,
                    style = androidx.compose.ui.text.TextStyle(letterSpacing = (0.3f * scale).sp, shadow = textShadow),
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "U",
                        color = textColor,
                        fontSize = fontSize,
                        fontWeight = FontWeight.Bold,
                        lineHeight = fontSize,
                        style = androidx.compose.ui.text.TextStyle(
                            letterSpacing = (0.3f * scale).sp,
                            shadow = textShadow,
                        ),
                    )
                    Box(
                        Modifier
                            .padding(horizontal = (1.8f * scale).dp)
                            .size((2.0f * scale).dp)
                            .background(
                                color = if (st.dot == DotMode.AMBER) Color(0xFFF59E0B)
                                else textColor,
                                shape = CircleShape,
                            )
                    )
                    Text(
                        text = "RAW",
                        color = textColor,
                        fontSize = fontSize,
                        fontWeight = FontWeight.Bold,
                        lineHeight = fontSize,
                        style = androidx.compose.ui.text.TextStyle(
                            letterSpacing = (0.4f * scale).sp,
                            shadow = textShadow,
                        ),
                    )
                }
            }

            BadgeTier.LEICA -> Row(verticalAlignment = Alignment.CenterVertically) {
                if (st.redDot) {
                    Box(
                        Modifier
                            .padding(end = (2.5f * scale).dp)
                            .size((2.2f * scale).dp)
                            .background(color = Color(0xFFE11D48), shape = CircleShape)
                    )
                }
                Text(
                    text = "LEICA",
                    color = textColor,
                    fontSize = fontSize,
                    fontWeight = FontWeight.Bold,
                    lineHeight = fontSize,
                    style = androidx.compose.ui.text.TextStyle(
                        letterSpacing = (st.leicaTrackingSp * scale).sp,
                        shadow = textShadow,
                    ),
                )
            }
        }
    }
}

/**
 * RAW/UltraRAW 徽章。
 * - 网格（[compact] / 默认）：走 [BadgeChipCore]，样式由 `LocalBadgeStyle` 决定。
 * - [onSurface] / [large]（查看器顶栏）：结构跟随样式，配色走主题。
 */
@Composable
fun RawBadgePill(
    kind: RawKind,
    modifier: Modifier = Modifier,
    /** true = 实底容器内（查看器顶栏）：主题化配色；false = 照片上：白标。 */
    onSurface: Boolean = false,
    /** 尺寸档：网格角标 false，查看器顶栏 true（20dp 基准）。 */
    large: Boolean = false,
    /**
     * 历史参数（2026-11-08 vc178/vc180 引入）。vc181 起三级统一实现，
     * 列表态与查看器只在配色 / 尺寸上分档，这个参数不再分支。
     */
    @Suppress("UNUSED_PARAMETER") compact: Boolean = false,
) {
    if (kind == RawKind.NONE) return
    // vc182：默认档 = 经典（vc180）。大图态也要回到 vc180 原样 ——
    // RAW 20dp/11sp 单行；UltraRAW 26dp/9sp 两行。统一 scale 会把 UltraRAW
    // 压成单行 12.9sp（框只有 20dp），顶栏一行字比原来大 17%，肉眼一眼能看出。
    if (large && LocalBadgeStyle.current.largeMode == LargeMode.LEGACY_V180) {
        val tint = if (onSurface) {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
        } else {
            Color.White
        }
        if (kind == RawKind.ULTRA) {
            ViewfinderMark(
                tint = tint,
                lines = listOf("ULTRA", "RAW"),
                lineSize = 9.sp,
                frameHeight = 26.dp,
                shadow = !onSurface,
                modifier = modifier,
            )
        } else {
            ViewfinderMark(
                tint = tint,
                lines = listOf("RAW"),
                lineSize = 11.sp,
                frameHeight = 20.dp,
                shadow = !onSurface,
                modifier = modifier,
            )
        }
        return
    }
    val tier = if (kind == RawKind.ULTRA) BadgeTier.ULTRA else BadgeTier.RAW
    BadgeChipCore(
        tier = tier,
        modifier = modifier,
        onPhoto = !onSurface,
        scale = if (large) 20f / BadgeStyle.HEIGHT_DP else 1f,
    )
}

/**
 * 徽章底板：Canvas 画框线（+ 可选底衬），内容由 [content] 提供。
 *
 * 两种绘制分支：
 * - **legacy**（圆头 + 无圆角）：逐个端点 drawLine，靠 Round cap 在拐角处自然成圆 ——
 *   这是 vc180 的观感，必须逐像素保留（"经典档"靠它）。
 * - **path**（平头 或 有圆角）：带 quadratic 的 Path + Stroke(join = Round)，
 *   才有"刀锋平切 + 微倒角"的蚀刻感。
 */
@Composable
internal fun ViewfinderFrame(
    height: Dp,
    paddingStart: Dp,
    paddingEnd: Dp,
    frameColor: Color,
    spec: FrameSpec,
    modifier: Modifier = Modifier,
    background: Color? = null,
    backgroundRadius: Dp = 0.dp,
    shadow: Boolean = false,
    shadowAlpha: Float = BadgeChipShadowAlpha,
    shadowBlur: Float = BadgeChipShadowBlur,
    content: @Composable () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.height(height),
    ) {
        Canvas(Modifier.matchParentSize()) {
            val s = size
            val inset = spec.insetDp.dp.toPx()
            if (background != null) {
                drawRoundRect(
                    color = background,
                    cornerRadius = CornerRadius(backgroundRadius.toPx()),
                )
            }
            val left = inset
            val top = inset
            val right = s.width - inset
            val bottom = s.height - inset
            val armH = if (spec.armHDp > 0f) spec.armHDp.dp.toPx() else (bottom - top) * 0.30f
            val armV = if (spec.armVDp > 0f) spec.armVDp.dp.toPx() else (bottom - top) * 0.30f
            val w = if (spec.strokeDp > 0f) spec.strokeDp.dp.toPx() else (bottom - top) * 0.09f
            val r = spec.cornerRadiusDp.dp.toPx()
            val legacy = spec.capRound && r <= 0f

            if (legacy) {
                fun h(c: Color, dx: Float, dy: Float, x1: Float, y1: Float, x2: Float, y2: Float) =
                    drawLine(
                        c, Offset(x1 + dx, y1 + dy), Offset(x2 + dx, y2 + dy),
                        strokeWidth = w, cap = StrokeCap.Round,
                    )
                // 逐条 drawLine 而不是 buildList:这里在绘制期执行,滚动时每帧都跑,
                // 不能每次分配 8 个 FloatArray。
                fun frame(c: Color, dx: Float, dy: Float) {
                    h(c, dx, dy, left, top + armV, left, top)
                    h(c, dx, dy, left, top, left + armH, top)
                    h(c, dx, dy, left, bottom - armV, left, bottom)
                    h(c, dx, dy, left, bottom, left + armH, bottom)
                    if (spec.fourCorners) {
                        h(c, dx, dy, right - armH, top, right, top)
                        h(c, dx, dy, right, top, right, top + armV)
                        h(c, dx, dy, right - armH, bottom, right, bottom)
                        h(c, dx, dy, right, bottom, right, bottom - armV)
                    }
                }
                if (shadow) {
                    // 框线阴影比文字略淡(0.85×):线条比笔画细,同浓度会显脏
                    frame(Color.Black.copy(alpha = shadowAlpha * 0.85f), 1.2f, 1.6f)
                }
                frame(frameColor, 0f, 0f)
                return@Canvas
            }

            val path = Path().apply {
                // 左上
                moveTo(left, top + armV)
                lineTo(left, top + r)
                quadraticTo(left, top, left + r, top)
                lineTo(left + armH, top)
                // 右下
                moveTo(right - armH, bottom)
                lineTo(right - r, bottom)
                quadraticTo(right, bottom, right, bottom - r)
                lineTo(right, bottom - armV)
                if (spec.fourCorners) {
                    // 右上
                    moveTo(right - armH, top)
                    lineTo(right - r, top)
                    quadraticTo(right, top, right, top + r)
                    lineTo(right, top + armV)
                    // 左下
                    moveTo(left, bottom - armV)
                    lineTo(left, bottom - r)
                    quadraticTo(left, bottom, left + r, bottom)
                    lineTo(left + armH, bottom)
                }
            }
            val cap = if (spec.capRound) StrokeCap.Round else StrokeCap.Butt
            val stroke = Stroke(width = w, cap = cap, join = StrokeJoin.Round)
            if (shadow) {
                val sc = Color.Black.copy(alpha = shadowAlpha * 0.85f)
                translate(1.2f, 1.6f) { drawPath(path, sc, style = stroke) }
            }
            drawPath(path, frameColor, style = stroke)
        }
        Box(Modifier.padding(start = paddingStart, end = paddingEnd)) { content() }
    }
}

/**
 * 取景框四角括号（多行文字版，供入口小标等复用）。
 * [lines] 全部内嵌框内；[shadow] = 照片上使用（框线画一层黑影偏移 + 文字带阴影）。
 *
 * internal（2026-10-01）：徕卡一瞬徽标等复用。
 */
@Composable
internal fun ViewfinderMark(
    tint: Color,
    lines: List<String>,
    lineSize: TextUnit,
    frameHeight: Dp,
    shadow: Boolean = false,
    modifier: Modifier = Modifier,
    /** 框线离文字的水平空隙（× 框高）。0.22 = 原值；紧凑档给更小的值。 */
    textInsetFactor: Float = 0.22f,
    /** 阴影浓度 / 模糊半径（经典档 0.65 + 2f 比默认更实更紧）。 */
    shadowAlpha: Float = 0.45f,
    shadowBlur: Float = 3f,
    /** 底色，null = 透明（默认）。 */
    background: Color? = null,
    backgroundRadius: Dp = 2.dp,
    /** 有底色时框线相对边缘的内收量，避免圆角把 L 括号的角吃掉。 */
    backgroundInset: Dp = 1.2.dp,
    spec: FrameSpec = FrameSpec(),
) {
    val textShadow = if (shadow) {
        androidx.compose.ui.graphics.Shadow(
            color = Color.Black.copy(alpha = shadowAlpha),
            offset = Offset(0.5f, 1f),
            blurRadius = shadowBlur,
        )
    } else {
        null
    }
    ViewfinderFrame(
        height = frameHeight,
        paddingStart = frameHeight * textInsetFactor,
        paddingEnd = frameHeight * textInsetFactor,
        frameColor = tint,
        spec = if (background != null && spec.insetDp == 0f) {
            spec.copy(insetDp = backgroundInset.value)
        } else {
            spec
        },
        modifier = modifier,
        background = background,
        backgroundRadius = backgroundRadius,
        shadow = shadow,
        shadowAlpha = shadowAlpha,
        shadowBlur = shadowBlur,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            lines.forEach { line ->
                Text(
                    text = line,
                    color = tint,
                    fontSize = lineSize,
                    fontWeight = FontWeight.Bold,
                    lineHeight = lineSize,
                    style = androidx.compose.ui.text.TextStyle(
                        letterSpacing = 0.3.sp,
                        shadow = textShadow,
                    ),
                )
            }
        }
    }
}
