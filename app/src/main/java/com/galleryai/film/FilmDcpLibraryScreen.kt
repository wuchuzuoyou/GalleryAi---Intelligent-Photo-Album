package com.galleryai.film

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.galleryai.dcp.DcpLens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilmDcpLibraryScreen(
    onBack: () -> Unit,
    photoCamera: String = "",
    vm: FilmDcpLibraryViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsState()
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), vm::import)
    val colors = MaterialTheme.colorScheme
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
                        "支持多选。显影时按机型和镜头自动应用，优先使用同组首选。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (state.items.isEmpty() && !state.busy) {
                    item(key = "empty") { Text("还没有导入的 DCP", color = colors.onSurfaceVariant) }
                }
                items(state.items.sortedByDescending { it.importedAt }, key = { it.id }) { item ->
                    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp)) {
                            Text(
                                item.label,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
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
                                if (item.camera.isBlank()) "待绑定机型"
                                else "${item.camera} · ${bindingLensLabel(item.lens)}",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = { editingId = item.id }, enabled = !state.busy) {
                                    Text("编辑绑定")
                                }
                                if (item.camera.isNotBlank()) {
                                    TextButton(
                                        onClick = { vm.prefer(item.id) },
                                        enabled = !state.busy && !item.preferred,
                                    ) {
                                        Text(if (item.preferred) "当前首选" else "设为首选")
                                    }
                                }
                                TextButton(onClick = { deletingId = item.id }, enabled = !state.busy) {
                                    Text("移除", color = colors.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    state.items.firstOrNull { it.id == editingId }?.let { item ->
        BindingDialog(item, photoCamera, onDismiss = { editingId = null }) { camera, lens ->
            vm.assign(item.id, camera, lens)
            editingId = null
        }
    }
    state.items.firstOrNull { it.id == deletingId }?.let { item ->
        AlertDialog(
            onDismissRequest = { deletingId = null },
            title = { Text("从配置库移除 DCP？") },
            text = { Text(item.fileName.ifBlank { item.label }) },
            confirmButton = {
                TextButton(onClick = { vm.delete(item.id); deletingId = null }) { Text("移除") }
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
private fun BindingDialog(
    item: FilmDcpStore.Imported,
    photoCamera: String,
    onDismiss: () -> Unit,
    onSave: (String, DcpLens) -> Unit,
) {
    var camera by rememberSaveable(item.id) { mutableStateOf(item.camera) }
    var lens by rememberSaveable(item.id) { mutableStateOf(item.lens) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑机型与镜头") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedTextField(
                    value = camera,
                    onValueChange = { camera = it.take(160) },
                    label = { Text("照片 EXIF 中的机型") },
                    supportingText = { Text("机型留空时暂不参与自动匹配") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (photoCamera.isNotBlank()) {
                    TextButton(onClick = { camera = photoCamera }) { Text("用当前照片的机型") }
                }
                if (item.ucm.isNotBlank() && item.ucm != item.camera) {
                    Text("DCP 标注机型 · ${item.ucm}", style = MaterialTheme.typography.bodySmall)
                }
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
            }
        },
        confirmButton = { TextButton(onClick = { onSave(camera, lens) }) { Text("保存绑定") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun bindingLensLabel(lens: DcpLens) = if (lens == DcpLens.UNKNOWN) "整机通用" else lens.label
