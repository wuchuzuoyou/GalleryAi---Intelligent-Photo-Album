package com.galleryai.film

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.galleryai.dcp.DcpLens
import java.text.SimpleDateFormat
import kotlinx.coroutines.delay
import java.util.Date
import java.util.Locale

/**
 * DCP 配置库。
 *
 * 这一页解决三个问题（vc264 打磨）：
 *  1. **看得懂**：每份配置写清"绑到哪台机、哪支镜头、多大、什么时候导入"，并标出
 *     "当前照片正在用哪一份"——以前只有显影页的「已导入」徽标，进库后对不上号。
 *  2. **找得到**：配置超过 6 份时出现搜索框（机型 / 文件名 / 展示名都能搜）。
 *  3. **改得对**：编辑绑定时给出机型候选（库内已有 + 当前照片 + DCP 自带机型），
 *     镜头选项旁写清"整机通用"的含义。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilmDcpLibraryScreen(
    onBack: () -> Unit,
    photoCamera: String = "",
    currentDcpId: String? = null,
    vm: FilmDcpLibraryViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsState()
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var justSaved by remember { mutableStateOf(false) }
    LaunchedEffect(justSaved) {
        if (justSaved) {
            delay(2600)
            justSaved = false
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), vm::import)
    val colors = MaterialTheme.colorScheme

    val filtered = remember(state.items, query) {
        val q = query.trim()
        if (q.isEmpty()) state.items
        else state.items.filter {
            it.label.contains(q, true) || it.fileName.contains(q, true) || it.camera.contains(q, true)
        }
    }
    val boundCount = state.items.count { it.camera.isNotBlank() }
    val current = state.items.firstOrNull { it.id == currentDcpId }

    Surface(modifier = Modifier.fillMaxSize(), color = colors.surface) {
        Column(Modifier.navigationBarsPadding()) {
            TopAppBar(
                title = { Text("DCP 配置库") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "import") {
                    Button(
                        onClick = { picker.launch(arrayOf("*/*")) },
                        enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (state.busy) "正在处理…" else "导入 DCP 文件")
                    }
                    Text(
                        "支持多选 · 单份 ≤ 8 MB · 只接受 .dcp。显影时按「机型 + 镜头」自动应用，同组内首选优先。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Text(
                        "找不到文件？先把 .dcp 放到「下载」目录，或在文件管理器里长按 → 打开方式 → GalleryAI。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant.copy(alpha = 0.75f),
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }

                item(key = "summary") {
                    Column {
                        Text(
                            "共 ${state.items.size} 份 · 已绑定 $boundCount 份",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            if (current != null) "当前照片使用：${current.label}（${current.fileName.ifBlank { "本地配置" }}）"
                            else "当前照片使用：内置配置",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (current != null) colors.primary else colors.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                        when {
                            justSaved -> Text(
                                "已保存 · 返回显影页会自动重新显影",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.primary,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                            photoCamera.isBlank() -> Text(
                                "在照片显影页打开本页时，导入会自动绑定当前机型。",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                }

                if (state.items.size > 5) {
                    item(key = "search") {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it.take(40) },
                            singleLine = true,
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                            placeholder = { Text("搜索机型、文件名") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                if (state.items.isEmpty() && !state.busy) {
                    item(key = "empty") {
                        Column(Modifier.fillMaxWidth().padding(top = 24.dp)) {
                            Text("还没有导入的 DCP", color = colors.onSurface, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "在 Lightroom / Adobe DNG Converter 的 CameraProfiles 目录里找到 .dcp，" +
                                    "传到手机后用上面的按钮导入。导入后按机型自动参与显影。",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }

                if (state.items.isNotEmpty() && filtered.isEmpty()) {
                    item(key = "nomatch") {
                        Text("没有匹配「$query」的配置", color = colors.onSurfaceVariant)
                    }
                }

                items(filtered, key = { it.id }) { item ->
                    DcpCard(
                        item = item,
                        isCurrent = item.id == currentDcpId,
                        busy = state.busy,
                        canBindCurrent = photoCamera.isNotBlank() && item.camera != photoCamera,
                        onEdit = { editingId = item.id },
                        onBindCurrent = {
                            vm.assign(item.id, photoCamera, item.lens)
                            justSaved = true
                        },
                        onPrefer = { vm.prefer(item.id); justSaved = true },
                        onDelete = { deletingId = item.id },
                    )
                }
            }
        }
    }

    state.items.firstOrNull { it.id == editingId }?.let { item ->
        BindingDialog(
            item = item,
            photoCamera = photoCamera,
            knownCameras = state.items.map { it.camera } + photoCamera + item.ucm,
            onDismiss = { editingId = null },
        ) { camera, lens ->
            vm.assign(item.id, camera, lens)
            justSaved = true
            editingId = null
        }
    }
    state.items.firstOrNull { it.id == deletingId }?.let { item ->
        AlertDialog(
            onDismissRequest = { deletingId = null },
            title = { Text("从配置库移除 DCP？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(item.fileName.ifBlank { item.label })
                    Text(
                        "移除后，${item.camera.ifBlank { "该机型" }} 会回落到内置配置。原文件不会被删除。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { vm.delete(item.id); deletingId = null }) {
                    Text("移除", color = colors.error)
                }
            },
            dismissButton = { TextButton(onClick = { deletingId = null }) { Text("取消") } },
        )
    }
    val report = state.report
    if (report != null || state.error != null) {
        AlertDialog(
            onDismissRequest = vm::dismissMessage,
            title = { Text(if (report != null) "导入结果" else "DCP 配置库") },
            text = {
                Column(
                    Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (report != null) {
                        Text("新增 ${report.added} 份 · 重复 ${report.duplicates} 份 · 失败 ${report.failures.size} 份")
                        if (report.added > 0) {
                            Text(
                                "新增项已按 DCP 自带机型自动绑定，可在列表里改成「当前照片的机型」。",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        report.failures.forEach { Text(it, color = colors.onSurfaceVariant) }
                    }
                    state.error?.let { Text(it) }
                }
            },
            confirmButton = { TextButton(onClick = vm::dismissMessage) { Text("完成") } },
        )
    }
}

@Composable
private fun DcpCard(
    item: FilmDcpStore.Imported,
    isCurrent: Boolean,
    busy: Boolean,
    canBindCurrent: Boolean,
    onEdit: () -> Unit,
    onBindCurrent: () -> Unit,
    onPrefer: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.label,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isCurrent) Tag("当前使用", colors.primary)
                else if (item.preferred) Tag("首选", colors.secondary)
            }
            if (item.fileName.isNotBlank()) {
                Text(
                    item.fileName,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                if (item.camera.isBlank()) "待绑定机型（暂不参与自动匹配）"
                else "${item.camera} · ${bindingLensLabel(item.lens)}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 8.dp),
            )
            Text(
                "${formatBytes(item.bytes)} · ${formatDate(item.importedAt)} 导入",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = onEdit, enabled = !busy) { Text("编辑绑定") }
                if (canBindCurrent) {
                    TextButton(onClick = onBindCurrent, enabled = !busy) { Text("绑到当前照片") }
                }
                if (item.camera.isNotBlank()) {
                    TextButton(onClick = onPrefer, enabled = !busy && !item.preferred) {
                        Text(if (item.preferred) "当前首选" else "设为首选")
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDelete, enabled = !busy) {
                    Text("移除", color = colors.error)
                }
            }
        }
    }
}

@Composable
private fun Tag(text: String, color: androidx.compose.ui.graphics.Color) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier = Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun BindingDialog(
    item: FilmDcpStore.Imported,
    photoCamera: String,
    knownCameras: List<String>,
    onDismiss: () -> Unit,
    onSave: (String, DcpLens) -> Unit,
) {
    var camera by rememberSaveable(item.id) { mutableStateOf(item.camera) }
    var lens by rememberSaveable(item.id) { mutableStateOf(item.lens) }
    val suggestions = remember(knownCameras) {
        knownCameras.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(6)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑机型与镜头") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedTextField(
                    value = camera,
                    onValueChange = { camera = it.take(160) },
                    label = { Text("照片 EXIF 中的机型") },
                    supportingText = { Text("留空 = 暂不参与自动匹配") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (suggestions.isNotEmpty()) {
                    Text("快速填入", style = MaterialTheme.typography.labelMedium)
                    suggestions.chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { name ->
                                FilterChip(
                                    selected = camera == name,
                                    onClick = { camera = name },
                                    label = {
                                        Text(
                                            if (name == photoCamera) "当前照片" else name,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
                if (item.ucm.isNotBlank() && item.ucm != item.camera) {
                    Text(
                        "DCP 标注机型 · ${item.ucm}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text("镜头", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
                DcpLens.entries.sortedBy { it.order }.chunked(2).forEach { choices ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        choices.forEach { choice ->
                            FilterChip(
                                selected = lens == choice,
                                onClick = { lens = choice },
                                label = { Text(bindingLensLabel(choice)) },
                            )
                        }
                    }
                }
                Text(
                    "「整机通用」= 该机型所有镜头共用这一份；指定镜头优先于通用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(camera, lens) }) { Text("保存绑定") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun bindingLensLabel(lens: DcpLens) = if (lens == DcpLens.UNKNOWN) "整机通用" else lens.label

private fun formatBytes(bytes: Long): String = when {
    bytes <= 0 -> "大小未知"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format(Locale.US, "%.1f MB", bytes / 1024f / 1024f)
}

private fun formatDate(ms: Long): String =
    if (ms <= 0) "未知时间" else SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
