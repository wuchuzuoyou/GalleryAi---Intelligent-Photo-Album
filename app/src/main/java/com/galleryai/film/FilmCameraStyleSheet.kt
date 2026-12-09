package com.galleryai.film

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import com.galleryai.composition.ui.lut.rememberSheetUpwardOverscrollBlocker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
internal fun FilmCameraStyleSheet(
    engine: FilmEngines.Choice,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    includeJtl: Boolean = false,
) {
    val context = LocalContext.current
    val preference = remember(context) { FilmEngineOrder(context) }
    var saved by remember(preference, includeJtl) { mutableStateOf(preference.choices(includeJtl = includeJtl)) }
    var draft by remember { mutableStateOf<List<FilmEngines.Choice>?>(null) }
    val sorting = draft != null
    val choices = draft ?: saved
    var dragged by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val rowHeight = 68.dp
    val rowHeightPx = with(LocalDensity.current) { rowHeight.toPx() }

    fun move(from: Int, to: Int) {
        if (from == to) return
        draft = draft?.toMutableList()?.apply { add(to, removeAt(from)) }
    }

    fun drag(id: String, delta: Float) {
        val order = draft ?: return
        val index = order.indexOfFirst { it.id == id }
        if (index < 0) return
        val distance = dragOffset + delta
        val shift = if (distance >= 0f) 0.5f else -0.5f
        val target = (index + (distance / rowHeightPx + shift).toInt()).coerceIn(order.indices)
        move(index, target)
        dragOffset = (distance - (target - index) * rowHeightPx).coerceIn(
            if (target == 0) 0f else -rowHeightPx / 2f,
            if (target == order.lastIndex) 0f else rowHeightPx / 2f,
        )
    }

    fun endDrag() {
        dragged = null
        dragOffset = 0f
    }

    val isDark = FilmCanvasTheme.isDark()
    val sheetBg = if (isDark) Color(0xFF1C1C1E) else Color(0xFFF2F2F7)
    val cardBg = if (isDark) Color(0xFF2C2C2E) else Color(0xFFFFFFFF)
    val labelInk = if (isDark) Color.White else Color.Black
    val mutedInk = if (isDark) Color(0x99EBEBF5) else Color(0x993C3C43)
    val badgeBg = if (isDark) Color(0xFF3A3A3C) else Color(0xFFE5E5EA)
    val badgeInk = if (isDark) Color(0xFFEBEBF5) else Color(0xFF3C3C43)
    val divColor = if (isDark) Color(0x47545458) else Color(0x2E3C3C43)
    val studioAccent = if (isDark) Color(0xFFFF9F0A) else Color(0xFF007AFF)
    val blockUpwardSheetBounce = rememberSheetUpwardOverscrollBlocker()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetGesturesEnabled = !sorting,
        containerColor = sheetBg,
        contentColor = labelInk,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }
                .nestedScroll(blockUpwardSheetBounce)
                .verticalScroll(rememberScrollState(), enabled = dragged == null)
                .padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        if (sorting) "调整顺序" else "渲染引擎",
                        fontSize = 20.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        color = labelInk,
                    )
                    Text(
                        if (sorting) "拖动手柄排序，首位优先使用" else "打开显影时优先使用首位引擎",
                        fontSize = 13.sp,
                        color = mutedInk,
                    )
                }
                if (sorting) {
                    TextButton(onClick = { endDrag(); draft = null }) { Text("取消", color = mutedInk) }
                    TextButton(onClick = {
                        val order = draft ?: return@TextButton
                        preference.saveVisibleOrder(order.map { it.id })
                        saved = order
                        endDrag()
                        draft = null
                    }) { Text("完成", color = studioAccent) }
                } else {
                    TextButton(onClick = { draft = saved }) { Text("排序", color = studioAccent) }
                }
            }

            Surface(shape = RoundedCornerShape(16.dp), color = cardBg) {
                Column(Modifier.fillMaxWidth().selectableGroup()) {
                    choices.forEachIndexed { index, choice ->
                        key(choice.id) {
                            val lifted = dragged == choice.id
                            val current = choice.id == engine.id
                            val rowModifier = if (sorting) {
                                Modifier.semantics {
                                    customActions = buildList {
                                        if (index > 0) {
                                            add(CustomAccessibilityAction("上移") { move(index, index - 1); true })
                                        }
                                        if (index < choices.lastIndex) {
                                            add(CustomAccessibilityAction("下移") { move(index, index + 1); true })
                                        }
                                    }
                                }
                            } else {
                                Modifier.selectable(current, role = Role.RadioButton) { onSelect(choice.id) }
                            }
                            Box(
                                Modifier.fillMaxWidth().height(rowHeight)
                                    .zIndex(if (lifted) 1f else 0f)
                                    .graphicsLayer { if (lifted) translationY = dragOffset }
                                    .background(
                                        if (lifted || current) studioAccent.copy(alpha = if (lifted) 0.22f else 0.12f)
                                        else cardBg,
                                    )
                                    .testTag("anycam_style_${choice.id}")
                                    .then(rowModifier),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().align(Alignment.Center)
                                        .padding(start = 14.dp, end = if (sorting) 4.dp else 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(
                                            choice.displayName,
                                            fontSize = 15.sp,
                                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                            color = labelInk,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            choice.tagline,
                                            fontSize = 12.sp,
                                            color = mutedInk,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (index == 0) {
                                        Text(
                                            "默认",
                                            modifier = Modifier.background(badgeBg, RoundedCornerShape(7.dp))
                                                .padding(horizontal = 7.dp, vertical = 3.dp),
                                            fontSize = 11.sp,
                                            color = badgeInk,
                                        )
                                    }
                                    if (sorting) {
                                        Box(
                                            Modifier.size(48.dp).testTag("film_engine_drag_${choice.id}")
                                                .pointerInput(choice.id, rowHeightPx) {
                                                    detectVerticalDragGestures(
                                                        onDragStart = { dragged = choice.id; dragOffset = 0f },
                                                        onDragCancel = { endDrag() },
                                                        onDragEnd = { endDrag() },
                                                        onVerticalDrag = { change, delta ->
                                                            change.consume()
                                                            drag(choice.id, delta)
                                                        },
                                                    )
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                Icons.Filled.DragHandle,
                                                contentDescription = "拖动排序，${choice.displayName}",
                                                tint = mutedInk,
                                            )
                                        }
                                    } else if (current) {
                                        Icon(Icons.Filled.Check, contentDescription = "当前", tint = studioAccent)
                                    }
                                }
                                if (index < choices.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 14.dp),
                                        color = divColor,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
