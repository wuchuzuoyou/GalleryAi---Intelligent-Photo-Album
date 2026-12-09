package com.galleryai.ui.photos

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.galleryai.composition.engine.lut.LutProfile
import com.galleryai.composition.ui.icons.MiClose
import com.galleryai.composition.ui.lut.AI_ACCENT
import com.galleryai.composition.ui.lut.AiSparkIcon
import com.galleryai.composition.ui.lut.CompareIcon
import com.galleryai.composition.ui.lut.LocalMatchIcon
import com.galleryai.composition.ui.lut.LutAllStylesSheet
import com.galleryai.composition.ui.lut.LutExpandCapsuleButton
import com.galleryai.composition.ui.lut.lutProbeColor
import com.galleryai.composition.ui.lut.MiuiAiIcon
import com.galleryai.viewmodel.ViewerLutViewModel
import kotlin.math.roundToInt

/** 在查看器内呈现影调推荐和实时预览控件。 */
private val PanelStroke: Color
    @Composable get() = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
private val ChipBg: Color
    @Composable get() = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
private val ChipBgSelected: Color
    @Composable get() = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)

/** 面板最高占屏幕高的比例;照片上移量在宿主按此联动(≈55%)。 */
const val LUT_PANEL_MAX_FRACTION = 0.44f

@Composable
fun ViewerLutPanel(
    vm: ViewerLutViewModel,
    show: Boolean,
    panelMaxHeight: Dp,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    AnimatedVisibility(
        visible = show,
        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = panelMaxHeight)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.98f), RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .border(0.5.dp, PanelStroke, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                Text(
                    "LUT 影调推荐",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clickable(onClick = onDismiss),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(30.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .background(ChipBg),
                    ) {
                        Icon(
                            MiClose,
                            contentDescription = "关闭",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))

            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                when {
                    vm.loading -> LoadingRow()
                    vm.error != null -> Text(
                        "影调分析失败：${vm.error}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 14.dp),
                    )
                    else -> PanelBody(vm)
                }
                Spacer(Modifier.height(12.dp))
            }
            val selected = vm.selectedProfile
            if (selected != null && !vm.loading && vm.error == null) {
                LutAdjustmentRow(vm, selected.maxStrength)
                LutSaveAction(vm) {
                    onDismiss()
                    onSaved()
                }
            }
        }
    }
}

@Composable
private fun LoadingRow() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(10.dp))
        Text("正在分析影调…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PanelBody(vm: ViewerLutViewModel) {
    var tab by remember { mutableIntStateOf(0) }   // 0=推荐 1=全部
    val recs = vm.recommendations
    /** AI 分析详情展开态:分析完成后点按钮切换(动画见下方 AnimatedVisibility) */
    var showAiDetail by remember { mutableStateOf(false) }
    var showAllLutsSheet by remember { mutableStateOf(false) }

    // AI 可用性(开关 + 配置)与引导提示态:声明在函数体作用域——按钮与提示块都要读
    val aiReady = vm.aiAvailable
    var aiHint by remember { mutableStateOf(false) }
    LaunchedEffect(aiHint) {
        if (aiHint) {
            kotlinx.coroutines.delay(6000)
            aiHint = false
        }
    }

    // 页签行
    Row(Modifier.selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
        PanelTab("推荐", tab == 0, enabled = recs.isNotEmpty()) { tab = 0 }
        Spacer(Modifier.width(8.dp))
        PanelTab("全部影调", tab == 1) { tab = 1 }
        Spacer(Modifier.weight(1f))
    }
    Spacer(Modifier.height(10.dp))

    if (tab == 0 && recs.isEmpty()) {
        Text(
            "这张照片暂无匹配的推荐。可以在「全部影调」中试用其他风格。",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            lineHeight = 19.sp,
            modifier = Modifier.padding(vertical = 6.dp),
        )
        Spacer(Modifier.height(8.dp))
    }

    // 图例 + AI 分析按钮(用户诉求:AI 需手动触发,默认纯本地推荐不受缓存影响)。
    // 图例解释两种来源图标;右端按钮点了才请求模型(命中缓存即时出)。
    Row(verticalAlignment = Alignment.CenterVertically) {
        LocalMatchIcon(
            color = MaterialTheme.colorScheme.primary,
            size = 11.dp,
        )
        Spacer(Modifier.width(4.dp))
        Text("本地匹配", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (vm.aiWhy.isNotEmpty()) {
            Spacer(Modifier.width(12.dp))
            AiSparkIcon(size = 11.dp)
            Spacer(Modifier.width(4.dp))
            Text("AI 视角", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.weight(1f))
        // AI 分析按钮(三态,用户诉求:手动触发 / 完成后可再次点击查看分析内容)
        //  ① 初始「AI 分析」→ 点击请求模型(命中缓存即时)
        //  ② 分析中「AI 分析中…」+ 转圈(禁用)
        //  ③ 完成「查看 AI 分析 / 收起 AI 分析」→ 切换下方详情区
        // 不可用(开关未开/AI 未配置)时置灰并给引导提示——修复"点了没反应":
        // 此前静默 return,用户判定为按钮失效,实际是设备上开关未开。
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(ChipBg)
                .clickable(enabled = !vm.aiLoading) {
                    android.util.Log.i(
                        "ViewerLut",
                        "ai button clicked: ready=$aiReady analyzed=${vm.aiAnalyzed} " +
                            "loading=${vm.aiLoading} reviewConfigured=${vm.aiReviewConfigured}",
                    )
                    when {
                        !aiReady -> aiHint = true
                        vm.aiAnalyzed -> showAiDetail = !showAiDetail
                        else -> vm.requestAiAdvice()
                    }
                }
                .padding(horizontal = 9.dp, vertical = 5.dp),
        ) {
            if (vm.aiLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 1.8.dp,
                    color = AI_ACCENT,
                )
            } else {
                MiuiAiIcon(size = 15.dp, color = if (aiReady) AI_ACCENT else AI_ACCENT.copy(alpha = 0.35f))
            }
            Spacer(Modifier.width(5.dp))
            Text(
                when {
                    vm.aiLoading -> "AI 分析中…"
                    vm.aiAnalyzed && showAiDetail -> "收起 AI 分析"
                    vm.aiAnalyzed -> "查看 AI 分析"
                    else -> "AI 分析"
                },
                fontSize = 12.sp,
                color = if (aiReady || vm.aiLoading || vm.aiAnalyzed) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (vm.aiAnalyzed && !vm.aiLoading) {
                Spacer(Modifier.width(3.dp))
                Text(
                    if (showAiDetail) "▴" else "▾",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    Spacer(Modifier.height(8.dp))

    // AI 不可用时的引导提示(6s 自动隐藏):把"按钮失效"变成"知道下一步做什么"。
    // 文案按真实失败原因分流:评审已配置而按钮灰 = 影调建议开关没开;
    // 评审未配置 = 总开关或 Key 的问题(Key 缺失时提示里明确指向 API 配置)。
    if (aiHint) {
        Text(
            if (vm.aiReviewConfigured) {
                "影调建议未开启：去「设置 → AI 增强」打开后重试"
            } else {
                "AI 不可用：检查「设置 → AI 增强」的评审开关与 Key"
            },
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            lineHeight = 17.sp,
            modifier = Modifier.padding(vertical = 2.dp),
        )
        Spacer(Modifier.height(8.dp))
    }
    // AI 分析失败/降级反馈:超时、网络、异常都落到 vm.aiError——
    // 旧实现静默回退,用户看到"转完圈没结果"会判定 AI 失效。
    vm.aiError?.let { err ->
        Text(
            err,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            lineHeight = 17.sp,
            modifier = Modifier.padding(vertical = 2.dp),
        )
        Spacer(Modifier.height(4.dp))
    }

    // AI 分析详情(动画展开):氛围 + AI 命中影调及其理由。
    // 分析完成不自动展开——按钮文案变化 + chips 上的星芒标记即完成反馈,
    // 用户想看细节再点「查看 AI 分析」(与用户诉求一致)。
    AnimatedVisibility(
        visible = showAiDetail,
        enter = expandVertically(tween(220)) + fadeIn(tween(180)),
        exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(ChipBg)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AiSparkIcon(size = 12.dp)
                Spacer(Modifier.width(6.dp))
                Text("AI 视角分析", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            }
            vm.aiMood?.let { mood ->
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // 「氛围」标签:6~16 字氛围词(如"自然宁静")极易被误读为影调名——
                    // 必须显式与下方 AI 命中影调条目区分开
                    Text(
                        "氛围",
                        fontSize = 11.sp,
                        color = AI_ACCENT,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .background(AI_ACCENT.copy(alpha = 0.12f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        mood,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 18.sp,
                    )
                }
            }
            if (vm.aiWhy.isEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "与现有影调无明显关联，建议保留原色；下方仍为本地推荐",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 17.sp,
                )
            } else {
                Spacer(Modifier.height(8.dp))
                vm.aiWhy.forEach { (id, why) ->
                    val name = vm.recommendationPool.firstOrNull { it.id == id }?.displayName ?: id
                    Row(
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.padding(vertical = 3.dp),
                    ) {
                        AiSparkIcon(size = 10.dp, modifier = Modifier.padding(top = 3.dp))
                        Spacer(Modifier.width(6.dp))
                        Column(Modifier.weight(1f)) {
                            Text(name, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
                            Spacer(Modifier.height(1.dp))
                            Text(why, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 16.sp)
                        }
                    }
                }
            }
        }
    }
    if (showAiDetail) Spacer(Modifier.height(8.dp))

    val recsById = recs.associateBy { it.profile.id }
    val candidates = when (tab) {
        0 -> recs.map { it.profile }
        else -> vm.recommendationPool.sortedByDescending { recsById[it.id]?.localMatched == true }
    }
    key(tab) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val cardWidth = ((maxWidth - 8.dp) / 2).coerceIn(136.dp, 200.dp)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(candidates, key = { it.id }) { profile ->
                    val recommendation = recsById[profile.id]
                    val startStrength = recommendation?.strength ?: profile.defaultStrength
                    val thumbnail by produceState<Bitmap?>(null, profile, startStrength) {
                        value = vm.loadLookThumbnail(profile, startStrength)
                    }
                    val selected = vm.selectedProfile?.id == profile.id
                    LutLookCard(
                        profile = profile,
                        thumbnail = thumbnail,
                        width = cardWidth,
                        isRecommended = recommendation?.localMatched == true,
                        aiPicked = vm.aiWhy.containsKey(profile.id),
                        selected = selected,
                        enabled = !vm.saving,
                        onClick = { vm.selectLut(if (selected) null else profile, startStrength) },
                    )
                }
            }
        }
    }

    if (tab == 1 && vm.recommendationPool.isNotEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            LutExpandCapsuleButton(
                count = vm.recommendationPool.size,
                onOpen = { showAllLutsSheet = true },
            )
        }
    }

    if (showAllLutsSheet) {
        val recommendedIds = remember(recs) {
            recs.filter { it.localMatched }.map { it.profile.id }.toSet()
        }
        LutAllStylesSheet(
            pool = vm.recommendationPool,
            selectedId = vm.selectedProfile?.id,
            recommendedIds = recommendedIds,
            aiPickedIds = vm.aiWhy.keys,
            strengthFor = { p -> recsById[p.id]?.strength ?: p.defaultStrength },
            loadThumbnail = vm::loadLookThumbnail,
            onSelect = { profile, s -> vm.selectLut(profile, s) },
            onDismiss = { showAllLutsSheet = false },
        )
    }

    vm.selectedProfile?.let { selected ->
        val aiReason = vm.aiWhy[selected.id]
        val localReason = recsById[selected.id]?.reason
        (aiReason ?: localReason)?.takeIf { it.isNotBlank() }?.let { reason ->
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.Top) {
                if (aiReason != null) AiSparkIcon(size = 12.dp, modifier = Modifier.padding(top = 3.dp))
                else LocalMatchIcon(color = MaterialTheme.colorScheme.primary, size = 12.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LutAdjustmentRow(vm: ViewerLutViewModel, maxStrength: Float) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        HorizontalDivider(color = PanelStroke)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("强度", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                Text(
                    "${(vm.strength * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = colors.onSurface,
                )
            }
            val rangeEnd = maxStrength.coerceAtLeast(0.01f)
            val proportion = (vm.strength / rangeEnd).coerceIn(0f, 1f)
            Slider(
                value = vm.strength,
                onValueChange = vm::updateStrength,
                valueRange = 0f..rangeEnd,
                enabled = !vm.saving && maxStrength > 0f,
                modifier = Modifier.weight(1f).height(40.dp).semantics { contentDescription = "影调强度" },
                thumb = {
                    Box(Modifier.size(14.dp).background(colors.surface, CircleShape)
                        .border(2.dp, colors.onSurface.copy(alpha = if (vm.saving) 0.38f else 1f), CircleShape))
                },
                track = {
                    Box(Modifier.fillMaxWidth().height(3.dp).clip(CircleShape)
                        .background(colors.onSurface.copy(alpha = 0.18f))) {
                        Spacer(
                            Modifier.fillMaxWidth(proportion).height(3.dp)
                                .background(colors.onSurface.copy(alpha = 0.72f)),
                        )
                    }
                },
            )
            val canCompare = !vm.saving
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (vm.comparing) ChipBgSelected else ChipBg)
                    .semantics {
                        role = Role.Button
                        stateDescription = if (vm.comparing) "正在查看原图" else "正在查看影调预览"
                        if (canCompare) onClick(label = "切换原图对比") {
                            vm.updateComparing(!vm.comparing)
                            true
                        }
                    }
                    .pointerInput(canCompare) {
                        if (!canCompare) return@pointerInput
                        detectTapGestures(onPress = {
                            vm.updateComparing(true)
                            try {
                                tryAwaitRelease()
                            } finally {
                                vm.updateComparing(false)
                            }
                        })
                    }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompareIcon(color = colors.onSurface, size = 13.dp)
                Spacer(Modifier.width(5.dp))
                Text(
                    if (vm.comparing) "显示原图" else "按住对比",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurface,
                )
            }
        }
    }
}

@Composable
private fun LutSaveAction(vm: ViewerLutViewModel, onSaved: () -> Unit) {
    val canSave = !vm.saving && vm.strength > 0f
    val palette = MaterialTheme.colorScheme
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (canSave) palette.primary else ChipBg)
            .clickable(enabled = canSave) { vm.save { if (it) onSaved() } }
            .heightIn(min = 48.dp)
            .padding(vertical = 12.dp),
    ) {
        Text(
            if (vm.saving) "保存中…" else "保存成片",
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (canSave) palette.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PanelTab(text: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) ChipBgSelected else Color.Transparent)
            .selectable(selected, enabled = enabled, role = Role.Tab, onClick = onClick)
            .heightIn(min = 40.dp)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontSize = 13.sp,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LutLookCard(
    profile: LutProfile,
    thumbnail: Bitmap?,
    width: Dp,
    isRecommended: Boolean,
    aiPicked: Boolean,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier.width(width).clip(shape)
            .background(if (selected) ChipBgSelected else ChipBg)
            .border(if (selected) 1.5.dp else 0.5.dp, if (selected) colors.primary else PanelStroke, shape)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(4.dp),
    ) {
        val previewModifier = Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(8.dp))
        if (thumbnail != null) {
            Image(
                bitmap = thumbnail.asImageBitmap(),
                contentDescription = null,
                modifier = previewModifier,
                contentScale = ContentScale.Crop,
            )
        } else {
            Row(previewModifier) {
                repeat(4) { i ->
                    Box(Modifier.weight(1f).height(72.dp).background(lutProbeColor(profile, i, 4)))
                }
            }
        }
        Column(Modifier.padding(horizontal = 5.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    profile.displayName,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (aiPicked) {
                    Spacer(Modifier.width(4.dp))
                    AiSparkIcon(size = 11.dp)
                }
                if (isRecommended) {
                    Spacer(Modifier.width(4.dp))
                    LocalMatchIcon(color = colors.primary, size = 11.dp)
                }
            }
            Text(
                profile.intent,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
