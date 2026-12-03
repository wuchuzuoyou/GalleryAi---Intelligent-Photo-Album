package com.galleryai.composition.cloud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Base64
import com.galleryai.composition.api.CropProposal
import com.galleryai.composition.util.ImageUtils
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * 云端隐私脱敏与 2x2 接触表（Contact Sheet）生成器：
 * 1. 强制将上传图片限制在长边 ≤ 1024px 的内存位图并重编码 JPEG（彻底剥离 GPS/时间/机身序列号等 EXIF/XMP/IPTC）；
 * 2. 将 [原图 + 至多 3 个正交裁切候选 A/B/C] 拼合为带高对比编号角的 2x2 对比图，供强 VLM 执行并排横向评审。
 */
object CloudPrivacySanitizer {

    const val MAX_UPLOAD_EDGE_PX = 1024
    const val JPEG_QUALITY = 82

    private val SENSITIVE_TOKENS = listOf(
        ".trash", "/trash/", ".hidden", "/hidden/", ".private", "/private/",
        "private_space", "locked_album", "/locked/", "secret_album", "/vault/",
    )

    /** 私密/锁定/回收站目录熔断检查（§2.2）：命中则返回 true，强制禁止云端上传并隐藏入口。 */
    fun isSensitiveSource(uriOrPath: String?): Boolean {
        if (uriOrPath.isNullOrBlank()) return false
        val lower = uriOrPath.lowercase()
        return SENSITIVE_TOKENS.any { it in lower }
    }

    /** 仅保留像素数据，重编码为无任何 EXIF/XMP 的 JPEG Base64。 */
    fun encodeSanitizedJpegBase64(bitmap: Bitmap, maxEdge: Int = MAX_UPLOAD_EDGE_PX): String {
        val scaled = scaleDownIfNeeded(bitmap, maxEdge)
        val bos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, bos)
        if (scaled !== bitmap) scaled.recycle()
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    /**
     * 构建 2x2 接触表位图（不超过 1024×1024）：
     * - 左上 `[Orig 原图]`
     * - 右上 `[A]`，左下 `[B]`，右下 `[C]`
     */
    fun buildContactSheetBitmap(
        originalBitmap: Bitmap,
        proposals: List<CropProposal>,
        sheetSizePx: Int = MAX_UPLOAD_EDGE_PX,
    ): Bitmap {
        val size = sheetSizePx.coerceIn(512, MAX_UPLOAD_EDGE_PX)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.rgb(20, 20, 22))

        val gap = 12
        val half = (size - gap * 3) / 2
        val cells = listOf(
            Rect(gap, gap, gap + half, gap + half),
            Rect(gap * 2 + half, gap, gap * 2 + half * 2, gap + half),
            Rect(gap, gap * 2 + half, gap + half, gap * 2 + half * 2),
            Rect(gap * 2 + half, gap * 2 + half, gap * 2 + half * 2, gap * 2 + half * 2),
        )

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(90, 255, 255, 255)
            strokeWidth = 2f
        }
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(220, 18, 18, 20)
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = (size * 0.032f).coerceAtLeast(24f)
            isFakeBoldText = true
        }

        // 左上格：原图
        val origScaled = scaleDownIfNeeded(originalBitmap, half)
        drawFitted(canvas, origScaled, cells[0])
        if (origScaled !== originalBitmap) origScaled.recycle()
        canvas.drawRect(cells[0], borderPaint)
        drawBadge(canvas, cells[0], "Orig", pillPaint, textPaint)

        // 其余格：候选 A / B / C
        val candidates = proposals.take(3)
        for (i in candidates.indices) {
            val p = candidates[i]
            val cell = cells[i + 1]
            val cropped = renderProposalBitmap(originalBitmap, p, half)
            if (cropped != null) {
                drawFitted(canvas, cropped, cell)
                cropped.recycle()
            }
            canvas.drawRect(cell, borderPaint)
            drawBadge(canvas, cell, "${p.id} · ${p.intent.displayName}", pillPaint, textPaint)
        }
        return out
    }

    private fun renderProposalBitmap(source: Bitmap, p: CropProposal, maxEdge: Int): Bitmap? = runCatching {
        val base = scaleDownIfNeeded(source, maxOf(maxEdge * 2, 768))
        val working = if (abs(p.rotationDegrees) >= 0.05f) {
            ImageUtils.rotateScaleFill(base, p.rotationDegrees).also {
                if (base !== source) base.recycle()
            }
        } else {
            base
        }
        val r = p.normalizedRect
        val cropped = ImageUtils.cropBitmap(working, r.left, r.top, r.right, r.bottom)
        if (working !== source && working !== cropped) working.recycle()
        val resized = scaleDownIfNeeded(cropped, maxEdge)
        if (resized !== cropped) cropped.recycle()
        resized
    }.getOrNull()

    private fun drawFitted(canvas: Canvas, bmp: Bitmap, dst: Rect) {
        if (bmp.width <= 0 || bmp.height <= 0) return
        val scale = minOf(dst.width().toFloat() / bmp.width, dst.height().toFloat() / bmp.height)
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        val left = dst.left + (dst.width() - dw) / 2f
        val top = dst.top + (dst.height() - dh) / 2f
        canvas.drawBitmap(bmp, null, RectF(left, top, left + dw, top + dh), Paint(Paint.FILTER_BITMAP_FLAG))
    }

    private fun drawBadge(canvas: Canvas, cell: Rect, label: String, bg: Paint, fg: Paint) {
        val padH = 14f
        val padV = 8f
        val textW = fg.measureText(label)
        val fm = fg.fontMetrics
        val pillW = textW + padH * 2
        val pillH = (fm.descent - fm.ascent) + padV * 2
        val rx = cell.left + 10f
        val ry = cell.top + 10f
        canvas.drawRoundRect(RectF(rx, ry, rx + pillW, ry + pillH), 12f, 12f, bg)
        canvas.drawText(label, rx + padH, ry + padV - fm.ascent, fg)
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val current = maxOf(bitmap.width, bitmap.height)
        if (current <= maxEdge || current <= 0) return bitmap
        val f = maxEdge.toFloat() / current
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * f).toInt().coerceAtLeast(1),
            (bitmap.height * f).toInt().coerceAtLeast(1),
            true,
        )
    }
}
