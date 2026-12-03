package com.galleryai.ui.photos

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galleryai.composition.ui.lut.CompareIcon
import com.galleryai.viewmodel.HncsViewerViewModel

/**
 * RAW HNCS「相机风格」底部面板（2026-09-28 多品牌扩容）。
 *
 * 与 [ViewerLutPanel] 同款视觉语言（浅色磨砂 + 圆角顶 + 滑入/滑出）。
 * **紧凑两段式**（两轮用户反馈收敛：完整面板挡照片、选中即收起又无法连续
 * 对比）——品牌 tab 行 + 横向 look 卡片行，面板常驻约 0.26 屏高，照片上移后
 * 主区域完整可见，**连续点选连续预览**：
 * - 点击卡片 = 选中该风格并按当前模式（faithful/adaptive·hifi）处理预览，面板不收起；
 * - adaptive 适配层仅哈苏 HNCS 校准过——选其他 look 时自动回退静态 JSON（日志注明）；
 * - hifi 浮点画质开关（设置）对全部 look 生效。
 * 配色为固定纯白不透明背景(2026-09-28 用户指定:白底,不随主题翻转)。
 */
private val PanelBg = Color(0xFF, 0xFF, 0xFF, 0xFF)
private val OnPanel = Color(0x1A, 0x1C, 0x20, 0xE6)
private val OnPanelSub = Color(0x5F, 0x66, 0x73, 0x99)
private val PanelStroke = Color(0x00, 0x00, 0x00, 0x14)
private val CardBg = Color(0x00, 0x00, 0x00, 0x0A)
private val CardBgSelected = Color(0x10, 0x66, 0xF0, 0x1E)
private val CardStrokeSelected = Color(0x10, 0x66, 0xF0, 0x88)
private val Accent = Color(0xFF, 0x10, 0x66, 0xF0)
private val TabBg = Color(0x00, 0x00, 0x00, 0x08)
private val TabBgSelected = Color(0x10, 0x66, 0xF0, 0x1A)

private data class LookItem(val id: String, val label: String, val note: String, val brand: String)

/** 20 套 look（与 assets/hncs_pipeline 的 JSON 一一对应），brand 供 tab 过滤。
 *
 *  2026-10-04 变更两处：
 *  1. 删 `fuji_nostalgic_neg_v3` —— 与 `classic_chrome_v2` 管线逐位相同（上游网格搜索同收敛到
 *     toe=0/shoulder=0.82/wp=1.0/clip=1.25），装机已裁重，面板不再重复展示。
 *  2. 增 Canon/Sony 4 套（v3 扩容包，report_v3_canon_sony.md 位级自验 100%）。
 *
 *  ⚠ 清单与 assets 必须同步：真出图靠 [HncsPipeline.loadSpecs]，本清单只管展示文案。
 *  下方 [rememberAvailableLooks] 会按实际资产过滤，杜绝「清单有、资产无」点了就崩。 */
private val ALL_LOOKS = listOf(
    LookItem("hasselblad_hncs", "哈苏 HNCS", "实测校准 · 唯一 L2 自适应", "哈苏"),
    LookItem("hasselblad_hncs_learned", "哈苏 · 学习版", "实测 LUT 学习", "哈苏"),
    LookItem("hasselblad_hncs_video", "哈苏 · 视频", "无 CLAHE 时序稳定", "哈苏"),
    LookItem("fuji_classic_chrome", "Classic Chrome", "raw+jpeg 实测 n=39", "富士"),
    LookItem("fuji_classic_chrome_v2", "Classic Chrome v2", "修正配对 n=42 全收敛", "富士"),
    LookItem("fuji_provia", "Provia · 标准", "raw+jpeg 实测 GFX100RF", "富士"),
    LookItem("fuji_pro_neg_hi", "PRO Neg. Hi · 人像", "实测网格搜索 + 饱和补偿", "富士"),
    LookItem("fuji_pro_neg_std", "PRO Neg. Std · 影棚", "实测 · 输入域去饱和", "富士"),
    LookItem("leica_look", "Leica Look", "population 统计校准", "徕卡"),
    LookItem("nikon_look", "Nikon Look", "population 统计校准", "尼康"),
    LookItem("olympus_look", "OM / Olympus", "population n=122", "奥林巴斯"),
    LookItem("panasonic_look", "Panasonic", "population 统计", "松下"),
    LookItem("pentax_look", "Pentax", "population 统计", "宾得"),
    LookItem("phaseone_look", "Phase One", "population 统计", "飞思"),
    LookItem("ricoh_gr_look", "Ricoh GR", "population 统计", "理光"),
    LookItem("sigma_look", "Sigma", "population 统计", "适马"),
    LookItem("canon_look", "Canon Look", "population 统计（色相矩阵版超契约未收）", "佳能"),
    LookItem("sony_look", "Sony Look", "population 统计校准", "索尼"),
    LookItem("sony_a7v_learned_v2", "Sony a7V · 学得", "raw+jpeg 学得 + PAVA 单调修正", "索尼"),
    LookItem("sony_a7rvi_learned_v2", "Sony a7R VI · 学得", "raw+jpeg 学得 + PAVA 单调修正", "索尼"),
)

/** 只展示 assets 里真有管线 JSON 的 look（清单漂移防线，2026-10-04）。 */
@Composable
private fun rememberAvailableLooks(): List<LookItem> {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val keys = remember(ctx) { com.galleryai.hncs.HncsPipeline.loadSpecs(ctx).keys }
    return remember(ctx, keys) { ALL_LOOKS.filter { it.id in keys } }
}

@Composable
fun HncsBrandPanel(
    vm: HncsViewerViewModel,
    show: Boolean,
    panelMaxHeight: Dp,
    currentUri: android.net.Uri?,
    /** 源文件显示名:格式判定(RAW 家族/常规照片)必需,与 currentUri 同生命周期。 */
    displayName: String,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    onPanelHeightChanged: (Dp) -> Unit = {},
) {
    val density = LocalDensity.current
    AnimatedVisibility(
        visible = show,
        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = panelMaxHeight)
                // 上报面板实测高度:照片让位量据此精确跟随(2026-09-28 布局反馈)
                .onSizeChanged { with(density) { onPanelHeightChanged(it.height.toDp()) } }
                .background(PanelBg, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .border(0.5.dp, PanelStroke, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .padding(vertical = 8.dp),
        ) {
            // 标题行:标题 + 完成
            // 2026-11-06:原这里只有一个不起眼的「保存」小字链接(还要 active 才出现),
            // 用户反馈「点击 HNCS 后的页面没有保存成片/对比按钮,只能退出页面再保存」。
            // 保存与对比已下沉到卡片行下方的常驻操作行(见文件尾部)。
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 16.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "相机风格",
                        style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = OnPanel,
                    )
                    Text(
                        "解码级 HNCS · RAW/照片通用 · 点卡片连续预览",
                        fontSize = 10.sp,
                        color = OnPanelSub,
                    )
                }
                Text(
                    "完成",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = Accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onDismiss() }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }

            // 品牌过滤 tab 行（tab 列表按实际资产派生，见 rememberAvailableLooks）
            val availableLooks = rememberAvailableLooks()
            val brandTabs = remember(availableLooks) {
                listOf("全部") + availableLooks.map { it.brand }.distinct()
            }
            var tab by remember { mutableIntStateOf(0) }
            val safeTab = tab.coerceIn(0, brandTabs.lastIndex.coerceAtLeast(0))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                items(brandTabs.size) { i ->
                    val selected = safeTab == i
                    Text(
                        brandTabs[i],
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) Accent else OnPanelSub,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (selected) TabBgSelected else TabBg)
                            .clickable { tab = i }
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }

            // look 卡片横滚行(当前 tab 过滤);点卡片处理预览,面板不收起
            val looks = if (safeTab == 0) availableLooks
            else availableLooks.filter { it.brand == brandTabs[safeTab] }
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp),
            ) {
                items(looks, key = { it.id }) { look ->
                    val selected = vm.selectedLook == look.id
                    Column(
                        modifier = Modifier
                            .width(148.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) CardBgSelected else CardBg)
                            .border(
                                0.5.dp,
                                if (selected) CardStrokeSelected else Color.Transparent,
                                RoundedCornerShape(10.dp),
                            )
                            .clickable(enabled = !vm.processing && currentUri != null) {
                                vm.processWith(currentUri!!, look.id, displayName)
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (selected) {
                                Box(
                                    Modifier
                                        .size(6.dp)
                                        .background(Accent, RoundedCornerShape(3.dp)),
                                )
                                Spacer(Modifier.width(5.dp))
                            }
                            Text(
                                look.label,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = OnPanel,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (vm.processing && selected) {
                                Spacer(Modifier.width(5.dp))
                                CircularProgressIndicator(
                                    modifier = Modifier.size(10.dp),
                                    strokeWidth = 1.5.dp,
                                    color = Accent,
                                )
                            }
                        }
                        Text(
                            look.note,
                            fontSize = 9.sp,
                            color = OnPanelSub,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // ---- 操作行(2026-11-06 用户反馈新增)----
            // 常驻在卡片行下方,与影调面板同款交互:左边「按住对比」看原貌、右边主色
            // 「保存成片」。不再依赖标题行那行小字,也不用先退出页面再找保存。
            // 对比走 vm.updateComparing → 主图覆盖层置 null,松手恢复,零重载。
            val canSave = vm.active && !vm.processing && !vm.saving
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (vm.comparing) TabBgSelected else CardBg)
                        .pointerInput(vm.active) {
                            detectTapGestures(
                                onPress = {
                                    if (vm.active) {
                                        vm.updateComparing(true)
                                        tryAwaitRelease()
                                        vm.updateComparing(false)
                                    }
                                },
                            )
                        }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                ) {
                    CompareIcon(color = Accent, size = 13.dp)
                    Spacer(Modifier.width(5.dp))
                    Text(
                        if (vm.comparing) "原图" else "按住对比",
                        fontSize = 12.sp,
                        color = if (vm.active) OnPanel else OnPanelSub,
                    )
                }
                Spacer(Modifier.weight(1f))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .width(150.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (canSave) Accent else CardBg)
                        .clickable(enabled = canSave) { onSave() }
                        .padding(vertical = 9.dp),
                ) {
                    Text(
                        if (vm.saving) "保存中…" else "保存成片",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (canSave) Color.White else OnPanelSub,
                    )
                }
            }
        }
    }
}
