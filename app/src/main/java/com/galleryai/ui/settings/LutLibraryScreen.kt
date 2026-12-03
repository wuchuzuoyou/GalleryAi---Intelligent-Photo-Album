package com.galleryai.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.galleryai.composition.engine.lut.LutLibraryManager
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * LUT 影调库管理页(miuix preference 风格):
 * - 内置目录(LutCatalog,当前 80 条)与导入项统一呈现;每行可展开「参与推荐」开关 + 权重倍率滑杆;
 * - 内置行:隐藏/恢复(可恢复默认);导入行:额外有删除,失败项显示原因;
 * - 顶部「导入 .cube」:SAF 选文件 → 自动流水线(解析→重采样 33³→画像→判域)。
 */
@Composable
fun LutLibraryScreen(
    onBack: () -> Unit,
    vm: LutLibraryViewModel = hiltViewModel(),
) {
    LaunchedEffect(Unit) { vm.refresh() }
    ToastHost(vm)

    val cubePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        res.data?.data?.let { vm.import(it) }
    }
    // SAF 直落 Download(EXTRA_INITIAL_URI):导入 .cube 的典型来源目录,
    // 避开部分 ROM 安全访问视图无目录树的导航难题
    val cubePickerIntent = remember {
        android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                android.provider.DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents", "primary:Download"
                ),
            )
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        TopAppBar(
            title = "LUT 影调库",
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = MiuixTheme.colorScheme.onSurface,
                    )
                }
            },
        )

        LazyColumn(
            // 边缘到边后导航栏 insets 不会自动消费:固定 24dp 会让最后一项
            // 压在手势条/三键导航下方,滚到底也露不出来
            modifier = Modifier.navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "import") {
                SmallTitle(text = "导入影调(.cube，自动分析)")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    PreferenceRow(
                        title = if (vm.importingCount > 0) "导入中…(${vm.importingCount})"
                        else "导入 .cube 文件",
                        summary = "自动生成画像与强度上限；" +
                            "对数域(V-Log 等)LUT 会被拒收；" +
                            "已导入 ${vm.imported.count { it.status == "ready" }} / 32 条",
                        onClick = { cubePicker.launch(cubePickerIntent) },
                    )
                }
            }

            item(key = "builtin_title") { SmallTitle(text = "内置影调(${vm.builtin.size} 条)") }
            item(key = "builtin") {
                Card(Modifier.padding(horizontal = 16.dp)) {
                    vm.builtin.forEachIndexed { i, m ->
                        ManagedLutRow(m = m, vm = vm)
                    }
                }
            }

            if (vm.imported.isNotEmpty()) {
                item(key = "user_title") { SmallTitle(text = "导入的影调(${vm.imported.size} 条)") }
                item(key = "user") {
                    Card(Modifier.padding(horizontal = 16.dp)) {
                        vm.imported.forEach { m ->
                            ManagedLutRow(m = m, vm = vm)
                        }
                    }
                }
            }
        }
    }
}

/** 单个管理行:标题行(名称+状态)点击展开操作区(开关/滑杆/删除)。 */
@Composable
private fun ManagedLutRow(m: LutLibraryManager.ManagedLut, vm: LutLibraryViewModel) {
    var expanded by remember { mutableStateOf(false) }
    val p = m.profile
    val rowId = m.userId ?: p?.id ?: ""

    Column(Modifier.fillMaxWidth()) {
        // 标题行
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = p?.displayName ?: "未知影调",
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (m.hidden) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSurface,
                    )
                    // P3-1:区分"我的设置"(用户滑杆值)与"当前生效"(×算法反馈)。
                    // 两者不一致时同时展示,用户能看到系统微调了多少——
                    // 管理页显示 = 实际参与打分的值(验收项)。
                    if (m.weight != 1f || m.effectiveWeight != m.weight) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (m.effectiveWeight != m.weight) {
                                "×%.1f · 生效 %.2f".format(m.weight, m.effectiveWeight)
                            } else {
                                "×%.1f".format(m.weight)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                val summary = when {
                    m.status == "processing" -> "分析中…"
                    m.status == "failed" -> "不可推荐：${m.statusReason}"
                    m.hidden -> "已从推荐中隐藏"
                    p != null -> p.intent
                    else -> ""
                }
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (m.status == "failed") {
                Box(
                    Modifier
                        .size(8.dp)
                        .background(MaterialTheme.colorScheme.error, CircleShape),
                )
            }
        }

        // 展开操作区
        if (expanded) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                if (m.status == "processing") {
                    Text(
                        "正在分析画像…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // 参与推荐开关(ready 项)
                if (p != null && m.status != "processing") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "参与推荐",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = !m.hidden,
                            onCheckedChange = { vm.setHidden(rowId, !it) },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    // 权重滑杆:本地草稿值驱动拖动,松手(onValueChangeFinished)才提交
                    // ——直写 DB+refresh 会在拖动中触发列表重组,滑杆被打断归位。
                    // remember key 带 m.weight:外部变更(恢复默认/刷新)时草稿同步。
                    var weightDraft by remember(rowId, m.weight) { mutableStateOf(m.weight) }
                    Text(
                        "推荐权重 ×${"%.1f".format(weightDraft)}(0.5~3.0，越高越优先)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    androidx.compose.material3.Slider(
                        value = weightDraft,
                        onValueChange = { weightDraft = it },
                        onValueChangeFinished = { vm.setWeight(rowId, weightDraft) },
                        valueRange = 0.5f..3f,
                    )
                    // P3-1:生效值 = 我的设置 × 算法反馈(采纳率/最近采纳)。
                    // 一致时不显示,避免"为什么和滑杆一样还要解释"的噪音。
                    if (m.effectiveWeight != m.weight) {
                        Text(
                            "系统微调后生效 ×${"%.2f".format(m.effectiveWeight)}" +
                                "(按你的使用反馈自动调整)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButtonRow("恢复默认") { vm.resetOverride(rowId) }
                }
                // 失败项:重试分析不可行(.cube 已留存,提供删除重导)
                if (m.status == "failed") {
                    Text(
                        "原因：${m.statusReason}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                // 删除(仅导入项)
                if (m.isUser) {
                    TextButtonRow("删除此影调", danger = true) { vm.deleteUserLut(rowId) }
                }
            }
        }
    }
}

@Composable
private fun TextButtonRow(text: String, danger: Boolean = false, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
    )
}

/** 设置项行(与 miuix preference 观感一致的简化版)。 */
@Composable
private fun PreferenceRow(title: String, summary: String, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            summary,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 单条 toast(导入结果/删除结果)。 */
@Composable
private fun ToastHost(vm: LutLibraryViewModel) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(vm.toast) {
        vm.toast?.let {
            android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_LONG).show()
            vm.consumeToast()
        }
    }
}
