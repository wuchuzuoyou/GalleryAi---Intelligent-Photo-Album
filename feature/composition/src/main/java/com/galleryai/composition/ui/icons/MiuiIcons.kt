package com.galleryai.composition.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * MIUI/HyperOS 风格手绘图标集:
 * - 统一 24×24 视口,细线圆帽描边(常规 1.7 / 选中加粗 2.2),圆角拐点;
 * - Icon 组件会整体着色(tint),路径统一用纯黑;
 * - 放在 feature:composition 供 app 与裁剪页共用(app 依赖本模块)。
 */

/** 默认描边宽(24 视口下的细线)。 */
private const val W = 1.7f
/** 选中态加粗描边宽。 */
private const val WB = 2.2f

/** 构建一个纯描边图标。 */
private fun miui(name: String, w: Float = W, block: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = w,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        )
    }.build()

/** 构建描边 + 附加实心点缀(圆点等)的图标。 */
private fun miuiWithDots(
    name: String,
    w: Float,
    dots: List<Triple<Float, Float, Float>>,
    block: PathBuilder.() -> Unit,
): ImageVector = ImageVector.Builder(
    name = name,
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    path(
        fill = null,
        stroke = SolidColor(Color.Black),
        strokeLineWidth = w,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
        pathBuilder = block,
    )
    dots.forEach { (cx, cy, r) ->
        path(fill = SolidColor(Color.Black), stroke = null) {
            moveTo(cx + r, cy)
            arcTo(r, r, 0f, false, true, cx - r, cy)
            arcTo(r, r, 0f, false, true, cx + r, cy)
            close()
        }
    }
}.build()

private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
    moveTo(cx + r, cy)
    arcTo(r, r, 0f, false, true, cx - r, cy)
    arcTo(r, r, 0f, false, true, cx + r, cy)
    close()
}

private fun PathBuilder.roundedRect(l: Float, t: Float, r: Float, b: Float, rad: Float) {
    moveTo(l + rad, t)
    lineTo(r - rad, t)
    arcTo(rad, rad, 0f, false, true, r, t + rad)
    lineTo(r, b - rad)
    arcTo(rad, rad, 0f, false, true, r - rad, b)
    lineTo(l + rad, b)
    arcTo(rad, rad, 0f, false, true, l, b - rad)
    lineTo(l, t + rad)
    arcTo(rad, rad, 0f, false, true, l + rad, t)
    close()
}

// ---------- 导航 ----------

/** 返回箭头(MIUI 细线 ←)。 */
val MiBack: ImageVector = miui("MiBack") {
    moveTo(20f, 12f); lineTo(4.6f, 12f)
    moveTo(10.9f, 5.6f); lineTo(4.5f, 12f); lineTo(10.9f, 18.4f)
}

/** 向上箭头(回到顶部)。 */
val MiChevronUp: ImageVector = miui("MiChevronUp") {
    moveTo(6.2f, 14.9f); lineTo(12f, 9.1f); lineTo(17.8f, 14.9f)
}

/** 关闭(面板右上角):与图标集同宽细线端点圆帽,替代原先当图标用的「✕」字形。 */
val MiClose: ImageVector = miui("MiClose") {
    moveTo(6.6f, 6.6f); lineTo(17.4f, 17.4f)
    moveTo(17.4f, 6.6f); lineTo(6.6f, 17.4f)
}

// ---------- 查看器底栏 ----------

/** 发送(节点分享)。 */
val MiShare: ImageVector = miui("MiShare") {
    circle(18.2f, 5.8f, 2.55f)
    circle(5.8f, 12f, 2.55f)
    circle(18.2f, 18.2f, 2.55f)
    moveTo(8.15f, 10.75f); lineTo(15.85f, 6.95f)
    moveTo(8.15f, 13.25f); lineTo(15.85f, 17.05f)
}

/** 编辑(铅笔细线)。 */
val MiEdit: ImageVector = miui("MiEdit") {
    moveTo(4.5f, 19.5f)
    lineTo(5.5f, 15.6f)
    lineTo(15.7f, 5.4f)
    arcTo(2.2f, 2.2f, 0f, false, true, 18.7f, 8.4f)
    lineTo(8.5f, 18.6f)
    close()
    moveTo(7.4f, 13.7f); lineTo(10.4f, 16.7f)
}

/** 收藏(心形细线,未收藏态)。 */
val MiHeart: ImageVector = miui("MiHeart") {
    moveTo(12f, 19.7f)
    curveTo(6.3f, 15.3f, 3.5f, 12.4f, 3.5f, 9.4f)
    curveTo(3.5f, 6.9f, 5.4f, 5.1f, 7.8f, 5.1f)
    curveTo(9.4f, 5.1f, 11f, 6f, 12f, 7.4f)
    curveTo(13f, 6f, 14.6f, 5.1f, 16.2f, 5.1f)
    curveTo(18.6f, 5.1f, 20.5f, 6.9f, 20.5f, 9.4f)
    curveTo(20.5f, 12.4f, 17.7f, 15.3f, 12f, 19.7f)
    close()
}

/** 收藏(心形实心描边,已收藏态)。 */
val MiHeartFill: ImageVector = miui("MiHeartFill", 2f) {
    moveTo(12f, 19.7f)
    curveTo(6.3f, 15.3f, 3.5f, 12.4f, 3.5f, 9.4f)
    curveTo(3.5f, 6.9f, 5.4f, 5.1f, 7.8f, 5.1f)
    curveTo(9.4f, 5.1f, 11f, 6f, 12f, 7.4f)
    curveTo(13f, 6f, 14.6f, 5.1f, 16.2f, 5.1f)
    curveTo(18.6f, 5.1f, 20.5f, 6.9f, 20.5f, 9.4f)
    curveTo(20.5f, 12.4f, 17.7f, 15.3f, 12f, 19.7f)
    close()
}

/** 删除(垃圾桶细线)。 */
val MiTrash: ImageVector = miui("MiTrash") {
    moveTo(4.6f, 6.6f); lineTo(19.4f, 6.6f)
    moveTo(9.7f, 6.6f)
    lineTo(9.7f, 5.3f)
    curveTo(9.7f, 4.6f, 10.3f, 4f, 11f, 4f)
    lineTo(13f, 4f)
    curveTo(13.7f, 4f, 14.3f, 4.6f, 14.3f, 5.3f)
    lineTo(14.3f, 6.6f)
    moveTo(6.5f, 6.6f)
    lineTo(7.1f, 18.7f)
    curveTo(7.2f, 19.7f, 8f, 20.5f, 9f, 20.5f)
    lineTo(15f, 20.5f)
    curveTo(16f, 20.5f, 16.8f, 19.7f, 16.9f, 18.7f)
    lineTo(17.5f, 6.6f)
    moveTo(10.1f, 10.4f); lineTo(10.1f, 16.7f)
    moveTo(13.9f, 10.4f); lineTo(13.9f, 16.7f)
}

/** 更多(圆圈 i 细线)。 */
val MiInfo: ImageVector = miuiWithDots(
    "MiInfo", W, dots = listOf(Triple(12f, 8f, 1.1f)),
) {
    circle(12f, 12f, 8.4f)
    moveTo(12f, 11.3f); lineTo(12f, 16.3f)
}

/** 更多(横向三点,实心;顶栏动作菜单)。 */
val MiDots: ImageVector = miuiWithDots(
    "MiDots", W,
    dots = listOf(
        Triple(5.6f, 12f, 1.45f),
        Triple(12f, 12f, 1.45f),
        Triple(18.4f, 12f, 1.45f),
    ),
) {
    // 纯点图标:无描边主体
}

/** LUT 影调推荐(三滑杆调节 + 右上推荐星芒)。 */
val MiLut: ImageVector = ImageVector.Builder(
    name = "MiLut",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    // 三条滑杆(整体下移右收,给右上星芒留位)
    path(
        fill = null,
        stroke = SolidColor(Color.Black),
        strokeLineWidth = W,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
        pathBuilder = {
            moveTo(4f, 8.6f); lineTo(17.6f, 8.6f)
            moveTo(4f, 13.4f); lineTo(17.6f, 13.4f)
            moveTo(4f, 18.2f); lineTo(17.6f, 18.2f)
        },
    )
    // 滑杆圆点(错位:模拟三路调节)
    listOf(
        Triple(9.4f, 8.6f, 1.75f),
        Triple(13.6f, 13.4f, 1.75f),
        Triple(7.4f, 18.2f, 1.75f),
    ).forEach { (cx, cy, r) ->
        path(fill = SolidColor(Color.Black), stroke = null) {
            moveTo(cx + r, cy)
            arcTo(r, r, 0f, false, true, cx - r, cy)
            arcTo(r, r, 0f, false, true, cx + r, cy)
            close()
        }
    }
    // 右上星芒(推荐/AI 语义,与 MiMagic 同构语言)
    path(
        fill = null,
        stroke = SolidColor(Color.Black),
        strokeLineWidth = 1.5f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
        pathBuilder = {
            moveTo(19.6f, 2.6f)
            quadTo(19.6f, 5.3f, 22.2f, 6.4f)
            quadTo(19.6f, 7.5f, 19.6f, 10.2f)
            quadTo(19.6f, 7.5f, 17f, 6.4f)
            quadTo(19.6f, 5.3f, 19.6f, 2.6f)
            close()
        },
    )
}.build()

// ---------- AI / 工具 ----------

/** AI 构图(四角星芒)。 */
val MiMagic: ImageVector = miui("MiMagic") {
    // 大星芒:中心(9.6,14.4)
    moveTo(9.6f, 7.4f)
    quadTo(9.6f, 12.3f, 14.7f, 14.4f)
    quadTo(9.6f, 16.5f, 9.6f, 21.4f)
    quadTo(9.6f, 16.5f, 4.5f, 14.4f)
    quadTo(9.6f, 12.3f, 9.6f, 7.4f)
    close()
    // 小星芒:中心(17,7)
    moveTo(17f, 3.9f)
    quadTo(17f, 6f, 19.3f, 7f)
    quadTo(17f, 8f, 17f, 10.1f)
    quadTo(17f, 8f, 14.7f, 7f)
    quadTo(17f, 6f, 17f, 3.9f)
    close()
}

/** 网格/热力图(3×3 圆角格)。 */
val MiGrid: ImageVector = miui("MiGrid") {
    roundedRect(4f, 4f, 20f, 20f, 2.6f)
    moveTo(9.67f, 4f); lineTo(9.67f, 20f)
    moveTo(14.33f, 4f); lineTo(14.33f, 20f)
    moveTo(4f, 9.67f); lineTo(20f, 9.67f)
    moveTo(4f, 14.33f); lineTo(20f, 14.33f)
}

/**
 * 添加水印(画框 + 底部信息条)。
 *
 * 语义 = 照片外框里压一条底部信息带(哈苏白框 / 徕卡白底栏都是这个结构)。
 * 第一版做成了「窄条 + 两侧小圆点」,24dp 下被读成一张脸,所以改成
 * **单条几乎通宽的信息带**,靠「框 + 带」两个形就够辨识。
 */
val MiWatermark: ImageVector = ImageVector.Builder(
    name = "MiWatermark",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    // 外框(照片)
    path(
        fill = null,
        stroke = SolidColor(Color.Black),
        strokeLineWidth = W,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
        pathBuilder = { roundedRect(3.4f, 4.4f, 20.6f, 19.6f, 3.2f) },
    )
    // 底部信息带(实心,通宽 6.0→18.0,不贴框边)
    path(fill = SolidColor(Color.Black), stroke = null) {
        moveTo(7.2f, 14.4f)
        lineTo(16.8f, 14.4f)
        arcTo(1.2f, 1.2f, 0f, false, true, 18f, 15.6f)
        lineTo(18f, 15.9f)
        arcTo(1.2f, 1.2f, 0f, false, true, 16.8f, 17.1f)
        lineTo(7.2f, 17.1f)
        arcTo(1.2f, 1.2f, 0f, false, true, 6f, 15.9f)
        lineTo(6f, 15.6f)
        arcTo(1.2f, 1.2f, 0f, false, true, 7.2f, 14.4f)
        close()
    }
}.build()

/** 重置(逆时针旋转箭头:270° 圆弧 + 左上箭头)。 */
val MiReset: ImageVector = miui("MiReset") {
    // 圆心(12,12.2) r=7.6:从 9 点钟位置逆时针 270° 到 12 点钟位置
    moveTo(4.4f, 12.2f)
    arcTo(7.6f, 7.6f, 0f, true, false, 12f, 4.6f)
    // 箭头:竖臂沿弧起点向上,横臂向右张开
    moveTo(4.4f, 4.6f); lineTo(4.4f, 9.6f); lineTo(9.4f, 9.6f)
}

/** 确认(对勾细线)。 */
val MiCheck: ImageVector = miui("MiCheck") {
    moveTo(4.8f, 12.7f); lineTo(9.8f, 17.5f); lineTo(19.2f, 7.1f)
}

/** 旋转 90°(下方待旋转方框 + 上方顺时针半圆箭头)。 */
val MiRotate90: ImageVector = miui("MiRotate90") {
    // 上半圆:圆心(12,9.8) r=6.9(弦 13.6 < 直径 13.8,避免退化弧),从左端顺时针越过顶部到右端
    moveTo(5.2f, 9.8f)
    arcTo(6.9f, 6.9f, 0f, false, true, 18.8f, 9.8f)
    // 箭头:在弧终点张开,指向运动方向(下)
    moveTo(18.8f, 9.8f); lineTo(18.8f, 5.9f)
    moveTo(18.8f, 9.8f); lineTo(14.9f, 9.8f)
    // 方框与圆弧之间留 3.0 间隙
    roundedRect(7.6f, 12.8f, 16.4f, 20.4f, 1.8f)
}

/** 还原旋转(顺时针旋转箭头:270° 圆弧 + 右上箭头)。 */
val MiReplay: ImageVector = miui("MiReplay") {
    // 圆心(12,12.2) r=7.6:从 3 点钟位置顺时针 270° 到 12 点钟位置
    moveTo(19.6f, 12.2f)
    arcTo(7.6f, 7.6f, 0f, true, true, 12f, 4.6f)
    // 箭头:竖臂沿弧起点向上,横臂向左张开
    moveTo(19.6f, 4.6f); lineTo(19.6f, 9.6f); lineTo(14.6f, 9.6f)
}

// ---------- 底部 Tab ----------

/** 照片 Tab(图片+山+太阳)。选中加粗。 */
fun miPhotos(bold: Boolean): ImageVector = miuiWithDots(
    "MiPhotos", if (bold) WB else W, dots = listOf(Triple(8.3f, 9.4f, 1.5f)),
) {
    roundedRect(3.6f, 5.2f, 20.4f, 18.8f, 2.8f)
    moveTo(6.2f, 16.9f)
    lineTo(10.6f, 12.2f)
    lineTo(13.3f, 15f)
    lineTo(15.7f, 12.5f)
    lineTo(17.9f, 15.1f)
}

/** 相册 Tab(叠放两本)。选中加粗。 */
fun miAlbums(bold: Boolean): ImageVector = miui("MiAlbums", if (bold) WB else W) {
    roundedRect(3.8f, 7.4f, 16.8f, 20.2f, 2.5f)
    moveTo(8f, 7.4f)
    lineTo(8f, 6.1f)
    arcTo(2.1f, 2.1f, 0f, false, true, 10.1f, 4f)
    lineTo(17.9f, 4f)
    arcTo(2.1f, 2.1f, 0f, false, true, 20f, 6.1f)
    lineTo(20f, 14.1f)
    arcTo(2.1f, 2.1f, 0f, false, true, 17.9f, 16.2f)
    lineTo(16.8f, 16.2f)
}

/** 搜索 Tab。选中加粗。 */
fun miSearch(bold: Boolean): ImageVector = miui("MiSearch", if (bold) WB else W) {
    circle(11f, 11f, 6.6f)
    moveTo(15.9f, 15.9f); lineTo(20.2f, 20.2f)
}

// ---------- 其它 ----------

/** 设置(三滑杆调谐,MIUI 风格)。 */
val MiTune: ImageVector = miuiWithDots(
    "MiTune", W,
    dots = listOf(
        Triple(9.2f, 7f, 1.9f),
        Triple(15f, 12f, 1.9f),
        Triple(7.2f, 17f, 1.9f),
    ),
) {
    moveTo(4f, 7f); lineTo(20f, 7f)
    moveTo(4f, 12f); lineTo(20f, 12f)
    moveTo(4f, 17f); lineTo(20f, 17f)
}

/** DCP 相机外观(相机机身 + 镜头圈):与 HNCS 的三滑杆(MiTune)、影调的三滑杆+星芒(MiLut)区分。 */
val MiDcp: ImageVector = miui("MiDcp") {
    // 机身:顶部取景凸起 + 圆角矩形
    moveTo(4.2f, 8.6f)
    lineTo(7.3f, 8.6f)
    lineTo(8.6f, 6.4f)
    lineTo(15.4f, 6.4f)
    lineTo(16.7f, 8.6f)
    lineTo(19.8f, 8.6f)
    quadTo(22f, 8.6f, 22f, 10.8f)
    lineTo(22f, 17.6f)
    quadTo(22f, 19.8f, 19.8f, 19.8f)
    lineTo(4.2f, 19.8f)
    quadTo(2f, 19.8f, 2f, 17.6f)
    lineTo(2f, 10.8f)
    quadTo(2f, 8.6f, 4.2f, 8.6f)
    close()
    // 镜头
    circle(12f, 14.2f, 3.3f)
}
