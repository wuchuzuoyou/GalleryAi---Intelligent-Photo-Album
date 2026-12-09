package com.galleryai.film

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import com.galleryai.ui.settings.BottomBarPrefs
import com.galleryai.ui.theme.AppleTheme
import com.galleryai.ui.theme.DarkApplePalette
import com.galleryai.ui.theme.LightApplePalette
import com.galleryai.ui.theme.LocalAppleColors

/**
 * 显影工作台明/暗画布状态：支持 Apple 浅白模式（Light）与暗房模式（Dark）一键切换。
 */
internal object FilmCanvasTheme {
    private var overrideDark by mutableStateOf<Boolean?>(null)

    @Composable
    fun isDark(): Boolean {
        val context = LocalContext.current
        val systemDark = AppleTheme.colors.isDark
        return overrideDark ?: when (BottomBarPrefs.filmCanvasMode(context)) {
            BottomBarPrefs.FILM_CANVAS_WHITE -> false
            BottomBarPrefs.FILM_CANVAS_DARK -> true
            else -> systemDark
        }
    }

    fun toggle(context: android.content.Context, currentDark: Boolean) {
        val nextDark = !currentDark
        overrideDark = nextDark
        BottomBarPrefs.setFilmCanvasMode(
            context,
            if (nextDark) BottomBarPrefs.FILM_CANVAS_DARK else BottomBarPrefs.FILM_CANVAS_WHITE,
        )
    }

    @Composable
    fun studioScheme(isDark: Boolean) = if (isDark) {
        darkColorScheme(
            background = Color(0xFF000000),
            surface = Color(0xFF000000),
            surfaceVariant = Color(0xFF1C1C1E),
            surfaceContainer = Color(0xFF1C1C1E),
            surfaceContainerLow = Color(0xFF1C1C1E),
            surfaceContainerHigh = Color(0xFF2C2C2E),
            onBackground = Color(0xFFFFFFFF),
            onSurface = Color(0xFFFFFFFF),
            onSurfaceVariant = Color(0x99EBEBF5),
            primary = Color(0xFFFF9F0A),
            onPrimary = Color.Black,
            outlineVariant = Color(0x47545458),
        )
    } else {
        lightColorScheme(
            background = Color(0xFFF2F2F7),
            surface = Color(0xFFFFFFFF),
            surfaceVariant = Color(0xFFE5E5EA),
            surfaceContainer = Color(0xFFF2F2F7),
            surfaceContainerLow = Color(0xFFFFFFFF),
            surfaceContainerHigh = Color(0xFFE5E5EA),
            onBackground = Color(0xFF000000),
            onSurface = Color(0xFF000000),
            onSurfaceVariant = Color(0x993C3C43),
            primary = Color(0xFF007AFF),
            onPrimary = Color.White,
            outlineVariant = Color(0x2E3C3C43),
        )
    }
}

internal enum class FilmPanel(val title: String) {
    TONE("影调"), COLOR("色彩"), CAMERA("校准"), OUTPUT("输出"),
}

internal data class EditorTab(
    val id: String,
    val title: String,
    val modified: Boolean = false,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
internal fun FilmEditorLayout(
    engine: FilmEngines.Choice,
    panel: FilmPanel,
    onPanelChange: (FilmPanel) -> Unit,
    onClose: () -> Unit,
    onChooseEngine: (() -> Unit)?,
    hint: String = "",
    preview: @Composable (Modifier) -> Unit,
    looks: @Composable () -> Unit,
    /** 提示行右侧的附加内容（如「全部风格」入口）。 */
    styleEntry: (@Composable () -> Unit)? = null,
    footer: @Composable () -> Unit,
    tabs: List<EditorTab>? = null,
    selectedTabId: String? = null,
    onSelectTabId: ((String) -> Unit)? = null,
    headerActions: (@Composable () -> Unit)? = null,
    panelContent: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val outerDark = AppleTheme.colors.isDark
    val isDark = FilmCanvasTheme.isDark()
    val view = LocalView.current
    DisposableEffect(view, isDark, outerDark) {
        val window = (view.context as? ComponentActivity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.isAppearanceLightStatusBars = !isDark
        onDispose {
            controller?.isAppearanceLightStatusBars = !outerDark
        }
    }

    val canvasBg = if (isDark) Color(0xFF000000) else Color(0xFFF2F2F7)
    val cardBg = if (isDark) Color(0xFF1C1C1E) else Color(0xFFFFFFFF)
    val trackBg = if (isDark) Color(0xFF2C2C2E) else Color(0xFFE5E5EA)
    val activeTabBg = if (isDark) Color(0xFF3A3A3C) else Color(0xFFFFFFFF)
    val ink = if (isDark) Color(0xFFFFFFFF) else Color(0xFF000000)
    val mutedInk = if (isDark) Color(0x99EBEBF5) else Color(0x993C3C43)
    val studioAccent = if (isDark) Color(0xFFFF9F0A) else Color(0xFF007AFF)
    val cardBorder = if (isDark) Color(0x33545458) else Color(0x1F3C3C43)
    val studioScheme = FilmCanvasTheme.studioScheme(isDark)
    val applePalette = if (isDark) DarkApplePalette else LightApplePalette

    CompositionLocalProvider(LocalAppleColors provides applePalette) {
    MaterialTheme(colorScheme = studioScheme) {
    Column(
        Modifier.fillMaxSize().zIndex(100f).background(canvasBg)
            .semantics { testTagsAsResourceId = true },
    ) {
        // Apple 工作台顶部导航栏（适配白底亮室 / 纯黑暗房，支持一键切换）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(canvasBg)
                .statusBarsPadding()
                .padding(top = 6.dp, start = 12.dp, end = 12.dp, bottom = 6.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(cardBg)
                    .border(0.5.dp, cardBorder, CircleShape)
                    .clickable(onClick = onClose),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = ink,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = "胶片显影",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = ink,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
            )
            headerActions?.invoke()
            // 一键切换：白色背景模式 ↔ 纯黑暗房模式
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(cardBg)
                    .border(0.5.dp, cardBorder, RoundedCornerShape(50))
                    .clickable { FilmCanvasTheme.toggle(context, isDark) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Icon(
                    imageVector = if (isDark) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                    contentDescription = if (isDark) "切到白色背景" else "切到暗房背景",
                    tint = ink,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = if (isDark) "白底" else "暗房",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = ink,
                )
            }
        }
        preview(Modifier.weight(1.8f))
        Surface(
            onClick = onChooseEngine ?: {},
            enabled = onChooseEngine != null,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
                .semantics {
                    if (onChooseEngine != null) contentDescription = "切换渲染引擎，${engine.displayName}"
                }
                .testTag("anycam_camera_style")
                .border(0.5.dp, cardBorder, RoundedCornerShape(12.dp)),
            shape = RoundedCornerShape(12.dp),
            color = cardBg,
            contentColor = ink,
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("渲染引擎", fontSize = 12.sp, color = mutedInk)
                Text(
                    engine.displayName,
                    modifier = Modifier.weight(1f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = studioAccent,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (onChooseEngine != null) {
                    Icon(
                        Icons.Filled.ArrowDropDown,
                        contentDescription = null,
                        tint = studioAccent,
                    )
                }
            }
        }
        looks()
        if (hint.isNotBlank() || styleEntry != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hint.isNotBlank()) {
                    Text(
                        hint,
                        color = mutedInk,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                styleEntry?.invoke()
            }
        }

        val resolvedTabs = tabs ?: FilmPanel.entries.map { EditorTab(it.name, it.title) }
        val activeTabId = selectedTabId ?: panel.name
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(13.dp))
                .background(trackBg)
                .padding(3.dp)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            resolvedTabs.forEach { entry ->
                val selected = entry.id == activeTabId
                Box(
                    Modifier.weight(1f).height(36.dp)
                        .then(
                            if (selected && !isDark) {
                                Modifier.dropShadow(
                                    shape = RoundedCornerShape(10.dp),
                                    shadow = Shadow(radius = 4.dp, color = Color.Black, alpha = 0.08f),
                                )
                            } else Modifier
                        )
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (selected) activeTabBg else Color.Transparent,
                        )
                        .selectable(selected, role = Role.Tab) {
                            if (onSelectTabId != null) onSelectTabId(entry.id)
                            else FilmPanel.entries.firstOrNull { it.name == entry.id }?.let(onPanelChange)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        entry.title,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) ink else mutedInk,
                        maxLines = 1,
                    )
                    if (entry.modified) {
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 6.dp, end = 6.dp)
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(studioAccent),
                        )
                    }
                }
            }
        }
        key(activeTabId) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 6.dp),
            ) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = cardBg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(0.5.dp, cardBorder, RoundedCornerShape(16.dp)),
                    ) {
                        Column(Modifier.padding(vertical = 4.dp)) {
                            panelContent()
                        }
                    }
                }
            }
        }
        footer()
    }
    }
    }
}

@Composable
internal fun FilmPreviewFrame(
    preview: Bitmap?,
    baseline: Bitmap?,
    comparing: Boolean,
    onCompareChange: (Boolean) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val apple = AppleTheme.colors
    val stageBg = if (apple.isDark) Color(0xFF161616) else Color(0xFFFFFFFF)
    val stageBorder = if (apple.isDark) Color(0x26FFFFFF) else Color(0x14000000)

    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var boxW by remember { mutableFloatStateOf(1f) }
    var boxH by remember { mutableFloatStateOf(1f) }

    fun clampPan(target: Offset, s: Float): Offset {
        if (s <= 1.01f) return Offset.Zero
        val maxX = ((s - 1f) * boxW * 0.5f).coerceAtLeast(0f)
        val maxY = ((s - 1f) * boxH * 0.5f).coerceAtLeast(0f)
        return Offset(target.x.coerceIn(-maxX, maxX), target.y.coerceIn(-maxY, maxY))
    }

    Box(
        Modifier
            .fillMaxWidth()
            .then(modifier)
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(stageBg)
            .border(0.5.dp, stageBorder, RoundedCornerShape(16.dp))
            .onSizeChanged {
                boxW = it.width.toFloat().coerceAtLeast(1f)
                boxH = it.height.toFloat().coerceAtLeast(1f)
            },
        contentAlignment = Alignment.Center,
    ) {
        val shown = if (comparing) baseline ?: preview else preview
        if (shown != null) {
            Image(
                bitmap = shown.asImageBitmap(),
                contentDescription = "胶片预览",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        translationX = pan.x
                        translationY = pan.y
                    }
                    // 双指缩放 + 放大态拖动平移（仅在多指或已放大并滑动时消费，不影响单指长按对比原图）
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val ev = awaitPointerEvent()
                                if (ev.changes.size >= 2) {
                                    val z = ev.calculateZoom()
                                    val p = ev.calculatePan()
                                    if (z != 1f || p != Offset.Zero) {
                                        onCompareChange(false)
                                        val nextZoom = (zoom * z).coerceIn(1f, 4f)
                                        zoom = nextZoom
                                        pan = clampPan(pan + p, nextZoom)
                                        ev.changes.forEach { it.consume() }
                                    }
                                } else if (zoom > 1.02f) {
                                    val p = ev.calculatePan()
                                    if (p != Offset.Zero) {
                                        pan = clampPan(pan + p, zoom)
                                        ev.changes.forEach { it.consume() }
                                    }
                                }
                            } while (ev.changes.any { it.pressed })
                        }
                    }
                    .pointerInput(baseline) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (zoom > 1.2f) {
                                    zoom = 1f
                                    pan = Offset.Zero
                                } else {
                                    zoom = 2.4f
                                }
                            },
                            onPress = {
                                if (baseline != null && zoom <= 1.05f) {
                                    onCompareChange(true)
                                    try {
                                        tryAwaitRelease()
                                    } finally {
                                        onCompareChange(false)
                                    }
                                }
                            },
                        )
                    },
            )
            if (zoom > 1.05f) {
                Text(
                    text = String.format(java.util.Locale.ROOT, "%.1f× · 双击复原", zoom),
                    color = Color.White,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xA6000000))
                        .clickable {
                            zoom = 1f
                            pan = Offset.Zero
                        }
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
            if (baseline != null) {
                Text(
                    if (comparing) "原图" else "按住看原图 · 双击放大",
                    color = Color.White,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0x99000000))
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
        } else {
            Text(
                placeholder,
                modifier = Modifier.padding(12.dp),
                color = apple.secondaryLabel,
                fontSize = 13.sp,
            )
        }
    }
}

@Composable
internal fun AppleStudioPillChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val apple = AppleTheme.colors
    val palette = MaterialTheme.colorScheme
    val bg = if (selected) palette.primary else if (apple.isDark) Color(0xFF2C2C2E) else Color(0xFFE5E5EA)
    val fg = if (selected) palette.onPrimary else apple.label
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
        )
    }
}

@Composable
internal fun FilmPreviewDetails(label: String, description: String?, status: String) {
    val apple = AppleTheme.colors
    val palette = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                color = apple.label,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (description != null) {
                Text(
                    description,
                    color = apple.secondaryLabel,
                    fontSize = 11.sp,
                    style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (status.isNotBlank()) {
            Text(
                status,
                color = palette.primary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(palette.primary.copy(alpha = 0.12f))
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            )
        }
    }
}

internal data class FilmLookOption(val id: String, val label: String)

@Composable
internal fun FilmLookCards(
    looks: List<FilmLookOption>,
    selectedId: String,
    thumbnails: Map<String, Bitmap>,
    onSelect: (String) -> Unit,
    enabled: Boolean = true,
) {
    val palette = MaterialTheme.colorScheme
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = looks.indexOfFirst { it.id == selectedId }.coerceAtLeast(0),
    )
    LazyRow(
        state = listState,
        modifier = Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
    ) {
        items(looks, key = { it.id }) { look ->
            val selected = look.id == selectedId
            val shape = RoundedCornerShape(9.dp)
            Column(
                modifier = Modifier
                    .width(104.dp)
                    .clip(shape)
                    .border(1.dp, if (selected) palette.primary else palette.outlineVariant, shape)
                    .selectable(selected, enabled = enabled, role = Role.Button) { onSelect(look.id) }
                    .padding(3.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.fillMaxWidth().height(49.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(palette.surfaceVariant),
                ) {
                    thumbnails[look.id]?.let { bitmap ->
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Text(
                    look.label,
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                    color = if (selected) palette.primary else palette.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilmSlider(
    title: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueText: String,
    resetValue: Float? = null,
    steps: Int = 0,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
    onValueChange: (Float) -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val displayedValue = value.coerceIn(valueRange)
    val anchor = (resetValue ?: valueRange.start).coerceIn(valueRange)
    val span = valueRange.endInclusive - valueRange.start
    val left = (minOf(anchor, displayedValue) - valueRange.start) / span
    val right = (maxOf(anchor, displayedValue) - valueRange.start) / span
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 36.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(
                valueText,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = palette.onSurfaceVariant,
            )
            if (resetValue != null) {
                Box(Modifier.width(48.dp), contentAlignment = Alignment.CenterEnd) {
                    if (value != resetValue) {
                        Text(
                            "重置",
                            modifier = Modifier.clip(RoundedCornerShape(6.dp))
                                .clickable(enabled = enabled, role = Role.Button, onClickLabel = "重置$title") {
                                    onValueChange(resetValue)
                                    onValueChangeFinished?.invoke()
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.onSurface,
                        )
                    }
                }
            }
        }
        Slider(
            value = displayedValue,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            onValueChangeFinished = onValueChangeFinished,
            modifier = Modifier.fillMaxWidth().height(34.dp)
                .semantics { contentDescription = title },
            thumb = {
                Box(
                    Modifier
                        .size(20.dp)
                        .dropShadow(
                            shape = CircleShape,
                            shadow = Shadow(radius = 4.dp, color = Color.Black, alpha = 0.22f),
                        )
                        .background(Color.White, CircleShape)
                        .border(0.6.dp, Color.Black.copy(alpha = 0.14f), CircleShape),
                )
            },
            track = {
                val trackColor = if (AppleTheme.colors.isDark) Color.White.copy(alpha = 0.18f) else Color(0xFFE5E5EA)
                Row(
                    Modifier.fillMaxWidth().height(4.dp).clip(CircleShape)
                        .background(trackColor),
                ) {
                    Spacer(Modifier.fillMaxWidth(left))
                    Spacer(Modifier.fillMaxWidth(if (left < 1f) (right - left) / (1f - left) else 0f)
                        .height(4.dp).background(palette.primary))
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SegmentedRow(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    summary: String? = null,
    enabled: Boolean = true,
    stacked: Boolean = false,
) {
    val apple = AppleTheme.colors
    val palette = MaterialTheme.colorScheme
    val trackBg = if (apple.isDark) Color(0xFF2C2C2E) else Color(0xFFE5E5EA)
    val segments: @Composable () -> Unit = {
        options.forEachIndexed { i, opt ->
            val selected = i == selectedIndex
            Text(
                opt,
                color = if (selected) palette.onPrimary else apple.label,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .background(if (selected) palette.primary else Color.Transparent)
                    .selectable(selected, enabled = enabled, role = Role.RadioButton) { onSelect(i) }
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
    }
    val segmentBackground = Modifier.clip(RoundedCornerShape(10.dp))
        .background(trackBg)
        .padding(3.dp)
        .selectableGroup()
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        if (stacked) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label, color = apple.label, fontSize = 14.sp)
                FlowRow(
                    modifier = segmentBackground,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) { segments() }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    label,
                    color = apple.label,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                Row(
                    modifier = segmentBackground,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) { segments() }
            }
        }
        summary?.takeIf { it.isNotBlank() }?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                fontSize = 10.sp,
                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 6.dp),
            )
        }
    }
}

@Composable
internal fun FilmProjectLink(project: FilmProject) {
    val links = LocalUriHandler.current
    TextButton(
        modifier = Modifier.padding(horizontal = 8.dp),
        onClick = { links.openUri(project.repositoryUrl) },
    ) { Text("${project.title} 项目") }
}

@Composable
internal fun FilmSaveFooter(
    enabled: Boolean,
    exporting: Boolean,
    exportText: String?,
    progress: Float?,
    onSave: () -> Unit,
) {
    val bg = MaterialTheme.colorScheme.background
    Column(Modifier.fillMaxWidth().background(bg).navigationBarsPadding()) {
        if (exporting) {
            val indicator = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            if (progress == null) LinearProgressIndicator(modifier = indicator)
            else LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = indicator)
        }
        FilmSaveButton(enabled, exporting, exportText, onSave)
    }
}

@Composable
private fun FilmSaveButton(
    enabled: Boolean,
    exporting: Boolean,
    exportText: String?,
    onSave: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (enabled) palette.primary else palette.primary.copy(alpha = 0.28f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onSave)
            .padding(vertical = 13.dp),
    ) {
        Text(
            when {
                exporting -> exportText ?: "后台显影"
                else -> "保存成片"
            },
            color = if (enabled) palette.onPrimary else palette.onSurface,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}

