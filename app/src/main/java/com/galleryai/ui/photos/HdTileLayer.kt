package com.galleryai.ui.photos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor

private const val ENTER_SCALE = 1.1f
private const val EXIT_SCALE = 1.03f
private const val TILE_PADDING = 0.15f

data class HdSource(val uri: Uri, val displayWidth: Int, val displayHeight: Int)

internal fun fittedPhoto(size: Size, aspectRatio: Float): ComposeRect {
    val w = if (aspectRatio > 0f) minOf(size.width, size.height * aspectRatio) else size.width
    val h = if (aspectRatio > 0f) w / aspectRatio else size.height
    val x = (size.width - w) / 2f
    val y = (size.height - h) / 2f
    return ComposeRect(x, y, x + w, y + h)
}

internal fun photoPanBounds(viewport: IntSize, aspectRatio: Float, scale: Float): Offset {
    val size = Size(viewport.width.toFloat(), viewport.height.toFloat())
    val photo = fittedPhoto(size, aspectRatio)
    return Offset(
        ((photo.width * scale - size.width) / 2f).coerceAtLeast(0f),
        ((photo.height * scale - size.height) / 2f).coerceAtLeast(0f),
    )
}

internal fun visiblePhotoRegion(viewport: Size, photo: ComposeRect, scale: Float, pan: Offset): ComposeRect {
    val cx = viewport.width / 2f
    val cy = viewport.height / 2f
    fun x(screen: Float) = ((cx + (screen - cx - pan.x) / scale - photo.left) / photo.width)
        .coerceIn(0f, 1f)
    fun y(screen: Float) = ((cy + (screen - cy - pan.y) / scale - photo.top) / photo.height)
        .coerceIn(0f, 1f)
    return ComposeRect(x(0f), y(0f), x(viewport.width), y(viewport.height))
}

private fun ComposeRect.padded(): ComposeRect = ComposeRect(
    (left - width * TILE_PADDING).coerceAtLeast(0f),
    (top - height * TILE_PADDING).coerceAtLeast(0f),
    (right + width * TILE_PADDING).coerceAtMost(1f),
    (bottom + height * TILE_PADDING).coerceAtMost(1f),
)

private fun ComposeRect.covers(other: ComposeRect): Boolean =
    left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

private data class HdTile(val bitmap: Bitmap, val region: ComposeRect, val sample: Int)

@Composable
fun HdTileLayer(
    source: HdSource?,
    scaleProvider: () -> Float,
    offsetProvider: () -> Offset,
    viewport: IntSize,
    suppressed: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (source == null || suppressed || viewport.width <= 0 || viewport.height <= 0 ||
        source.displayWidth <= 0 || source.displayHeight <= 0
    ) return
    val context = LocalContext.current
    val aspectRatio = source.displayWidth.toFloat() / source.displayHeight
    var tile by remember(source, viewport) { mutableStateOf<HdTile?>(null) }
    LaunchedEffect(source, viewport) {
        val size = Size(viewport.width.toFloat(), viewport.height.toFloat())
        val photo = fittedPhoto(size, aspectRatio)
        val regionDecoder = PhotoRegionDecoder(context, source.uri)
        try {
            snapshotFlow { scaleProvider() to offsetProvider() }
                .conflate()
                .collect { (scale, pan) ->
                    if (scale < if (tile == null) ENTER_SCALE else EXIT_SCALE) {
                        tile = null
                        return@collect
                    }
                    val visible = visiblePhotoRegion(size, photo, scale, pan)
                    if (visible.isEmpty) return@collect
                    val decoded = withContext(Dispatchers.IO) {
                        regionDecoder.decode(visible, photo.size * scale, tile)
                    }
                    if (decoded != null && scaleProvider() >= EXIT_SCALE) tile = decoded
                }
        } finally {
            regionDecoder.close()
        }
    }
    Canvas(modifier) {
        val current = tile ?: return@Canvas
        val photo = fittedPhoto(size, aspectRatio)
        val region = current.region
        val image = current.bitmap.asImageBitmap()
        withTransform({
            translate(photo.left + region.left * photo.width, photo.top + region.top * photo.height)
            scale(
                scaleX = region.width * photo.width / image.width,
                scaleY = region.height * photo.height / image.height,
                pivot = Offset.Zero,
            )
        }) {
            drawImage(image)
        }
    }
}

private class PhotoRegionDecoder(private val context: Context, private val uri: Uri) {
    private var decoder: BitmapRegionDecoder? = null
    private var unavailable = false
    private val orientation by lazy {
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                android.media.ExifInterface(input).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION, 1,
                )
            }
        }.getOrNull() ?: 1
    }

    fun decode(visible: ComposeRect, screen: Size, previous: HdTile?): HdTile? {
        val source = decoder ?: open() ?: return null
        val transposed = orientation in 5..8
        val width = source.width
        val height = source.height
        val displayWidth = if (transposed) height else width
        val displayHeight = if (transposed) width else height
        var sample = 1
        while (displayWidth / (sample * 2) >= screen.width &&
            displayHeight / (sample * 2) >= screen.height
        ) {
            sample *= 2
        }
        if (previous != null && previous.sample <= sample && previous.region.covers(visible)) return null

        val raw = orient(visible.padded(), inverse = true)
        val region = Rect(
            floor(raw.left * width).toInt().coerceIn(0, width - 1),
            floor(raw.top * height).toInt().coerceIn(0, height - 1),
            ceil(raw.right * width).toInt().coerceIn(1, width),
            ceil(raw.bottom * height).toInt().coerceIn(1, height),
        )
        val bitmap = runCatching {
            source.decodeRegion(region, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull() ?: return null
        val aligned = orient(ComposeRect(
            region.left.toFloat() / width, region.top.toFloat() / height,
            region.right.toFloat() / width, region.bottom.toFloat() / height,
        ))
        val matrix = Matrix()
        when (orientation) {
            2, 5, 7 -> matrix.setScale(-1f, 1f)
            4 -> matrix.setScale(1f, -1f)
        }
        when (orientation) {
            3 -> matrix.postRotate(180f)
            5, 8 -> matrix.postRotate(-90f)
            6, 7 -> matrix.postRotate(90f)
        }
        val oriented = if (matrix.isIdentity) bitmap else {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, false)
                .also { if (it !== bitmap) bitmap.recycle() }
        }
        return HdTile(oriented, aligned, sample)
    }

    private fun open(): BitmapRegionDecoder? {
        if (unavailable) return null
        val opened = runCatching {
            context.contentResolver.openInputStream(uri)?.use(BitmapRegionDecoder::newInstance)
        }.getOrNull()
        decoder = opened
        unavailable = opened == null
        return opened
    }

    fun close() {
        decoder?.recycle()
    }

    private fun orient(r: ComposeRect, inverse: Boolean = false): ComposeRect {
        val mode = if (inverse && orientation == 6) 8 else if (inverse && orientation == 8) 6 else orientation
        val (l, t, right, b) = r
        return when (mode) {
            2 -> ComposeRect(1f - right, t, 1f - l, b)
            3 -> ComposeRect(1f - right, 1f - b, 1f - l, 1f - t)
            4 -> ComposeRect(l, 1f - b, right, 1f - t)
            5 -> ComposeRect(t, l, b, right)
            6 -> ComposeRect(1f - b, l, 1f - t, right)
            7 -> ComposeRect(1f - b, 1f - right, 1f - t, 1f - l)
            8 -> ComposeRect(t, 1f - right, b, 1f - l)
            else -> r
        }
    }
}
