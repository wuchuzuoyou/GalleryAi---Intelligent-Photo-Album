package com.galleryai.film

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class FilmPanel(val title: String) {
    TONE("影调"), COLOR("色彩"), CAMERA("校准"), OUTPUT("输出"),
}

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
    panelContent: @Composable () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().zIndex(100f).background(palette.surface)
            .semantics { testTagsAsResourceId = true },
    ) {
        TopAppBar(
            title = { Text("胶片显影") },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = palette.surface),
            navigationIcon = {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
            },
        )
        preview(Modifier.weight(1.8f))
        Surface(
            onClick = onChooseEngine ?: {},
            enabled = onChooseEngine != null,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)
                .semantics {
                    if (onChooseEngine != null) contentDescription = "切换渲染引擎，${engine.displayName}"
                }
                .testTag("anycam_camera_style"),
            shape = RoundedCornerShape(10.dp),
            color = palette.surfaceVariant.copy(alpha = 0.45f),
            contentColor = palette.onSurface,
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("渲染引擎", style = MaterialTheme.typography.labelMedium, color = palette.onSurfaceVariant)
                Text(
                    engine.displayName,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (onChooseEngine != null) Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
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
                        color = palette.onSurfaceVariant,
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

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.surfaceVariant.copy(alpha = 0.55f))
                .padding(3.dp)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilmPanel.entries.forEach { entry ->
                val selected = entry == panel
                Box(
                    Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(9.dp))
                        .background(
                            if (selected) palette.surface else Color.Transparent,
                        )
                        .selectable(selected, role = Role.Tab) { onPanelChange(entry) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        entry.title,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) palette.onSurface else palette.onSurfaceVariant,
                    )
                }
            }
        }
        key(panel) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 4.dp),
            ) {
                item {
                    Card {
                        panelContent()
                    }
                }
            }
        }
        footer()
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
    Box(
        Modifier
            .fillMaxWidth()
            .then(modifier)
            .padding(horizontal = 12.dp).clip(RoundedCornerShape(16.dp)).background(Color(0xFF161616)),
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
                    .pointerInput(baseline) {
                        detectTapGestures(
                            onPress = {
                                if (baseline != null) {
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
            if (baseline != null) {
                Text(
                    if (comparing) "原图" else "按住看原图",
                    color = Color.White,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0x99000000))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                )
            }
        } else {
            Text(
                placeholder,
                modifier = Modifier.padding(12.dp),
                color = Color.White.copy(alpha = 0.78f),
                fontSize = 13.sp,
            )
        }
    }
}

@Composable
internal fun FilmPreviewDetails(label: String, description: String?, status: String) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = color, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (description != null) {
                Text(description, color = color.copy(alpha = 0.62f), fontSize = 9.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (status.isNotBlank()) {
            Text(status, modifier = Modifier.weight(1f, fill = false), color = color, fontSize = 10.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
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
            modifier = Modifier.fillMaxWidth().height(36.dp)
                .semantics { contentDescription = title },
            thumb = {
                Box(
                    Modifier.size(14.dp).background(palette.surface, CircleShape)
                        .border(2.dp, palette.onSurface, CircleShape),
                )
            },
            track = {
                Row(
                    Modifier.fillMaxWidth().height(3.dp).clip(CircleShape)
                        .background(palette.onSurface.copy(alpha = 0.18f)),
                ) {
                    Spacer(Modifier.fillMaxWidth(left))
                    Spacer(Modifier.fillMaxWidth(if (left < 1f) (right - left) / (1f - left) else 0f)
                        .height(3.dp).background(palette.onSurface.copy(alpha = 0.72f)))
                }
            },
        )
    }
}

/** miuix 风格分段选择行：左标签 + 右侧分段按钮，下面可带一行说明。 */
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
    val palette = MaterialTheme.colorScheme
    val segments: @Composable () -> Unit = {
        options.forEachIndexed { i, opt ->
            val selected = i == selectedIndex
            Text(
                opt,
                color = if (selected) palette.onPrimary else MiuixTheme.colorScheme.onSurface,
                fontSize = 12.sp,
                maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(7.dp))
                    .background(if (selected) palette.primary else Color.Transparent)
                    .selectable(selected, enabled = enabled, role = Role.RadioButton) { onSelect(i) }
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
    }
    val segmentBackground = Modifier.clip(RoundedCornerShape(9.dp))
        .background(palette.surfaceVariant.copy(alpha = 0.55f))
        .padding(2.dp)
        .selectableGroup()
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        if (stacked) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label, color = MiuixTheme.colorScheme.onSurface, fontSize = 14.sp)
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
                Text(label, color = MiuixTheme.colorScheme.onSurface, fontSize = 14.sp)
                Spacer(Modifier.weight(1f))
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
    val palette = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(palette.surface).navigationBarsPadding()) {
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

