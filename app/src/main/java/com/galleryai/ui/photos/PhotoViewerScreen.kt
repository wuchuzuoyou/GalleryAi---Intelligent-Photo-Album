package com.galleryai.ui.photos

import android.app.PendingIntent
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.shadow.Shadow
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.highlight.Highlight
import com.kyant.shapes.Capsule
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
// miuix IconButton: HyperOS 式按压反馈(squircle 压感,无 material 涟漪),顶/底栏观感与系统相册一致
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import com.galleryai.film.FilmEngineOrder
import com.galleryai.film.FilmEngineParams
import com.galleryai.film.FilmEngines
import com.galleryai.film.FilmTag
import com.galleryai.film.FilmWorkspace
import com.galleryai.film.FilmWorkspaceRequest
import com.galleryai.composition.ui.icons.MiBack
import com.galleryai.composition.ui.icons.MiDots
import com.galleryai.composition.ui.icons.MiEdit
import com.galleryai.composition.ui.icons.MiGrid
import com.galleryai.composition.ui.icons.MiHeart
import com.galleryai.composition.ui.icons.MiHeartFill
import com.galleryai.composition.ui.icons.MiInfo
import com.galleryai.composition.ui.icons.MiCheck
import com.galleryai.composition.ui.icons.MiDcp
import com.galleryai.composition.ui.icons.MiLut
import com.galleryai.composition.ui.icons.MiMagic
import com.galleryai.composition.ui.icons.MiTune
import com.galleryai.composition.ui.icons.MiShare
import com.galleryai.composition.ui.icons.MiTrash
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galleryai.data.MediaType
import com.galleryai.ui.components.FilmStripIcon
import com.galleryai.ui.components.RawBadgePill
import com.galleryai.ui.components.RawKind
import com.galleryai.ui.components.formatDuration
import com.galleryai.ui.components.rememberRawKind
import com.galleryai.data.MediaStoreScanner.MediaItem
import com.galleryai.ui.animation.LeicaMomentInterpolators
import com.galleryai.ui.animation.SharedKeys
import com.galleryai.ui.animation.gallerySharedElement
import com.galleryai.util.Dates
import androidx.compose.animation.togetherWith
import com.galleryai.viewmodel.DcpViewModel
import com.galleryai.viewmodel.HncsViewerViewModel
import com.galleryai.viewmodel.LibraryViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.withFrameNanos
import kotlin.math.abs

/** bucketId 语义:-1 全部媒体,-2 收藏,>=0 指定相册 */
object ViewerSource {
    const val ALL = -1L
    const val FAVORITES = -2L
}

private enum class ViewerMenu(val title: String) {
    EDIT("编辑"),
    MORE("更多操作"),
}

@Composable
fun PhotoViewerScreen(
    itemId: String,
    bucketId: Long,
    onClose: () -> Unit,
    onCompose: (Uri) -> Unit,
    hdrXdr: Boolean = true,
    animSpeed: Float = 1f,
    animEnabled: Boolean = true,
    dragCloseEnabled: Boolean = true,
    pageDepth: Boolean = true,
    viewModel: LibraryViewModel,
) {
    val context = LocalContext.current
    val media by viewModel.media.collectAsState()
    val favoriteIds by viewModel.favoriteIds.collectAsState()

    val items = remember(media, favoriteIds, bucketId) {
        when {
            bucketId == ViewerSource.ALL -> media
            bucketId == ViewerSource.FAVORITES -> media.filter { it.uri.toString() in favoriteIds }
            else -> viewModel.itemsInBucket(bucketId)
        }
    }

    val startIndex = remember(items, itemId) {
        items.indexOfFirst { it.uri.toString() == itemId }.coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(initialPage = startIndex) { items.size }
    // 锚定当前照片 uri:媒体库刷新(items 变化,如保存成片入库/删除/收藏)时按
    // uri 重定位 index——修复「保存成片插到列表前方 → index 漂移 → 查看器
    // 跳到别的照片」(2026-09-24 用户实测)。scrollToPage 无动画,内容不变
    // 用户无感;真实翻页才更新锚,修正触发的 currentPage 变化 uri 不变、
    // 锚稳定(下方 resetView 不误触发)。
    var anchoredUri by remember { mutableStateOf(itemId) }
    LaunchedEffect(items) {
        val idx = items.indexOfFirst { it.uri.toString() == anchoredUri }
        if (idx >= 0 && idx != pagerState.currentPage) {
            pagerState.scrollToPage(idx)
        }
        snapshotFlow { pagerState.currentPage }.collect { page ->
            items.getOrNull(page)?.uri?.toString()?.let { anchoredUri = it }
        }
    }
    val current = items.getOrNull(pagerState.currentPage)
    val zoomedPhotos = remember { mutableStateMapOf<Uri, Boolean>() }

    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    // 沉浸式:单击图片区域切换顶/底栏。初始隐藏——转场落定后再淡入
    // (OPPO p620/s620 前景淡化行为,避免飞行照片与 chrome 相互遮挡)
    var chromeVisible by remember { mutableStateOf(false) }
    LaunchedEffect(animEnabled) {
        if (animEnabled) delay((300 * animSpeed).toLong())
        chromeVisible = true
    }
    // 下拉关闭进度(0..1):ZoomableImage 逐帧上报。只在 graphicsLayer lambda 里读,
    // 拖动全程零重组,只触发 chrome 的重绘
    var dragCloseProgress by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    // 背景幕渐入(回到原设计):起跳帧全透 → 与飞行并行在 220ms 内罩上。
    // ⚠️ 三次实测教训(逐帧录屏定位,按时间顺序):
    //  ① 起始 0f + 底色 Color.White(硬编码) → 转场头 100ms 整屏白蒙蒙;
    //  ② 起始 0.85f/0.9f(想让背景"立刻实心") → 头 180ms 更纯的白屏(全屏 249/std 12):
    //     背景已铺满而飞行照片尚未起势,白得干干净净;
    //  ③ 起始 0f + 延迟 150ms 再渐入 → 延迟期间透出 NavHost 底层(实测全屏亮度 0.2 纯黑)= 真·黑框。
    //  结论:背景层自身怎么调都不对,根因在**下层**(NavHost/路由容器透出的是黑)。
    //  正确做法 = 下层给出主题色(见 AppNavHost 的 viewer 路由容器背景) + 本层维持原始渐入。
    val bgAlpha = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(animEnabled) {
        if (animEnabled) {
            // 幕布曲线(2026-11-01 容器转场改造):原 220ms smoothstep 比卡片飞行
            // (288ms)早收工,观感是"背景先到位、照片才落定",两段节奏;
            // 现改为与 sharedBounds 同一时长同一曲线(OPPO Open),背景与卡片
            // 由第一帧到最后一帧同步推进——这才读得成一个"容器在缩放"。
            // 幅度保持本设计的全罩(原版是 smoothstep(p)*0.42 的半透黑)
            bgAlpha.animateTo(
                1f,
                androidx.compose.animation.core.tween(
                    (288 * animSpeed).toInt(),
                    easing = com.galleryai.ui.animation.OppoInterpolators.Open,
                ),
            )
        } else {
            bgAlpha.snapTo(1f)
        }
    }

    // ===== 超动态显示(小米相册式 HDR/XDR) =====
    // LUT 影调面板的开关:提到 HDR 判定之前声明——面板打开时强制 SDR
    // (用户诉求:HDR 的亮度映射会干扰 LUT 效果与原图的色彩对照)
    var showLutSheet by remember { mutableStateOf(false) }
    var viewerMenu by remember(current?.uri) { mutableStateOf<ViewerMenu?>(null) }
    // 取景辅助 overlay(3D 构图候选卡片堆,传奇一瞬 Q4 动效移植;仅图片入口)
    var showComposition by remember { mutableStateOf(false) }
    // 取景工作位图缓存(查看器作用域):反复开关取景免 2048px 重解码;
    // 随查看器销毁统一 recycle(overlay 在缓存模式下不自行回收)
    val compositionBitmapCache = remember { LinkedHashMap<String, android.graphics.Bitmap>(2) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            compositionBitmapCache.values.forEach { runCatching { it.recycle() } }
            compositionBitmapCache.clear()
        }
    }
    // 徕卡一瞬 M3 处理页(2026-10-01:全屏 overlay)——声明于 HDR 判定之前,
    // 处理页打开时同 LUT 面板一样强制 SDR(HDR 硬件层会盖住 Compose 全屏层)
    var showM3Sheet by remember { mutableStateOf(false) }
    // DCP 相机外观面板(2026-11-25):底部面板,与 LUT 面板同机制——打开时强制 SDR,
    // 避免 HDR 亮度映射干扰 profile 效果与原图对照
    var showDcpSheet by remember { mutableStateOf(false) }
    // 胶片显影全屏叠层，同 M3 一样需要压住 HDR 硬件层。
    var filmRequest by remember { mutableStateOf<FilmWorkspaceRequest?>(null) }
    val showFilmSheet = filmRequest != null
    // uri → 是否带 gainmap(Ultra HDR);ZoomableImage 解码成功后回报
    val hdrPages = remember { mutableStateMapOf<String, Boolean>() }
    val pageIsHdr: (Int) -> Boolean = { index ->
        items.getOrNull(index)?.uri?.toString()?.let { hdrPages[it] } == true
    }
    // 状态级布尔:HDR 照片是否在屏。滑动中只在真假翻转时通知(derivedStateOf),
    // 避免逐帧重组;方向与小米一致——滑入 HDR 页即开,滑出将尽才关,
    // 期间系统 SDR dimming 形成"周围变暗/亮度回落"的过渡
    // closing 时强制 false:点击关闭瞬间就切回 SDR(用户反馈:转场后才关导致
    // 回到照片流时周围照片 HDR→SDR 全屏跳变闪烁)。跳变发生在"查看器全屏照片
    // 上"最不显眼,随后转场全程 SDR,回到照片流零模式差异零闪烁
    var closing by remember { mutableStateOf(false) }
    val hdrOnScreen by remember(items, hdrXdr) {
        derivedStateOf {
            // 影调面板打开时强制 SDR(用户诉求):HDR 亮度映射会干扰 LUT 与原图对照
            // M3 处理页同样强制 SDR(2026-10-01):HDR 硬件层完全盖住 Compose 全屏
            // overlay——真机实证 M3 页组合正常但不可见,整屏只剩 SDR dimming
            hdrXdr && !closing && !showLutSheet && !showM3Sheet &&
                !showDcpSheet && !showFilmSheet && viewerMenu == null &&
                hdrVisibleRatio(pagerState, pageIsHdr) > 0.01f
        }
    }
    val view = LocalView.current
    DisposableEffect(hdrOnScreen) {
        val window = HdrXdr.findWindow(view.context)
        // P2(转场"二次展开"假设的缓解):colorMode 切换是瞬时表面重建、无法渐变,
        // 唯一可控的是切换时机——打开延迟 350ms,等共享元素转场(260~300ms)落地
        // 后再切 HDR,把亮度突变挪出飞行动画期;关闭保持立即(退出/翻走不留残影)。
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        if (hdrOnScreen) {
            handler.postDelayed({ HdrXdr.setHdrMode(window, true) }, 350L)
        } else {
            HdrXdr.setHdrMode(window, false)
        }
        onDispose {
            handler.removeCallbacksAndMessages(null)
            HdrXdr.setHdrMode(window, false)
        }
    }

    // 统一关闭入口:先置 closing(SDR 立即恢复),等两帧让 colorMode 切换渲染
    // 生效,再触发转场——避免"转场在 HDR 下飞、落定后跳 SDR"的末端闪烁
    val closeScope = rememberCoroutineScope()
    fun closeViewer() {
        if (closing) return
        closing = true
        closeScope.launch {
            withFrameNanos { }
            withFrameNanos { }
            onClose()
        }
    }
    // 系统返回键走同一入口(否则绕过 closing,SDR 恢复退回页面销毁时机)
    BackHandler { closeViewer() }

    // ---- LUT 影调推荐(底部快速调色面板) ----
    val lutVm: com.galleryai.viewmodel.ViewerLutViewModel = hiltViewModel()
    // ---- HNCS 原子级处理(仅 RAW/UltraRAW DNG 显示入口) ----
    val hncsVm: HncsViewerViewModel = hiltViewModel()
    // ---- DCP 相机外观(2026-11-25:Adobe Standard profile 外观层) ----
    val dcpVm: DcpViewModel = hiltViewModel()
    // ---- 徕卡一瞬 M3 二次处理(2026-10-01,官方徕卡一瞬照片入口) ----
    val m3Vm: com.galleryai.leica.M3ViewerViewModel = hiltViewModel()
    // ---- 胶片显影（RAW 双 DCP + 引擎，2026-11-25）----
    val filmVm: com.galleryai.film.FilmViewModel = hiltViewModel()
    val currentRawKind = current?.let {
        rememberRawKind(it.uri, it.displayName, it.mediaType)
    } ?: RawKind.NONE
    val canOpenFilm = currentRawKind != RawKind.NONE && !hncsVm.processing
    val jtlAvailable = remember(context) { com.galleryai.jtl.JcamRuntime.available(context) }
    val canOpenJtl = jtlAvailable && !hncsVm.processing && current?.mediaType == MediaType.IMAGE &&
        com.galleryai.jtl.JcamRuntime.supports(current.displayName)
    val engineOrder = remember(context) { FilmEngineOrder(context) }
    fun openFilm(
        uri: Uri,
        name: String,
        native: Boolean,
        jtl: Boolean,
        restore: FilmEngineParams? = null,
        jtlRestore: FilmTag.Info? = null,
    ) {
        val engine = when {
            jtlRestore != null && jtl -> FilmEngines.JTL
            restore != null -> FilmEngines.byId(restore.engineId)
            else -> engineOrder.choices(native, jtl).firstOrNull() ?: return
        }
        if (engine is FilmEngines.FilmEngine) filmVm.open(uri, restore, initialEngineId = engine.id)
        filmRequest = FilmWorkspaceRequest(uri, name, engine.id, native, jtl, jtlRestore)
    }
    // RAW 相机风格面板(2026-09-28 多品牌扩容:17 套 look 选择+处理)
    var showHncsSheet by remember { mutableStateOf(false) }
    // (showLutSheet 已在 HDR 判定之前声明——面板打开要强制 SDR)
    // 面板打开时:系统返回/侧滑手势先关面板,不退出照片
    // (后注册且 enabled 的 BackHandler 优先于上方 closeViewer 拦截)
    BackHandler(enabled = showLutSheet) { showLutSheet = false }
    BackHandler(enabled = showHncsSheet) { showHncsSheet = false }
    BackHandler(enabled = showM3Sheet) { showM3Sheet = false }
    BackHandler(enabled = showDcpSheet) {
        showDcpSheet = false
        dcpVm.clearPreview()
    }
    BackHandler(enabled = showFilmSheet) { filmRequest = null }
    // 翻页即清选择与主图预览(分析结果按 uri 缓存在 VM,重开面板同图免重算)
    LaunchedEffect(current?.uri) {
        android.util.Log.i("M3Sheet", "LaunchedEffect(uri=${current?.uri}) -> reset+hide")
        lutVm.resetView()
        hncsVm.reset()
        m3Vm.reset()
        dcpVm.reset()
        filmVm.reset()
        showHncsSheet = false
        showM3Sheet = false
        showDcpSheet = false
        filmRequest = null
    }
    // 面板打开时照片自适应上移。影调面板:上移量 = min(面板高×0.30, 屏高×0.11)——
    // 机型自适应(按比例)。真机两轮回调:0.55/0.25 过多顶入顶栏,0.40/0.15 仍偏多;
    // 收敛到 0.30/0.11,配合 pager 0.94 轻缩放,顶部远离顶栏、底部不过分悬空。
    // HNCS 相机风格面板(2026-09-28 布局反馈×2):两段式(tab+卡片)实际约 0.2 屏高,
    // 固定 0.11 不够会压住照片 → 让位量跟随面板实测高度;0.85 时竖图顶端顶入状态栏
    // (真机截图 20:11)→ 收到 0.70,竖图顶端留在日期栏下方,0.30 屏高兜底。
    val screenHeightDp = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
    val lutPanelMaxH = (screenHeightDp * LUT_PANEL_MAX_FRACTION).dp
    val hncsPanelMaxH = (screenHeightDp * HNCS_PANEL_MAX_FRACTION).dp
    val dcpPanelMaxH = (screenHeightDp * DCP_PANEL_MAX_FRACTION).dp
    var hncsPanelHdp by androidx.compose.runtime.mutableFloatStateOf(0f)
    val lutLiftTargetDp = when {
        showDcpSheet -> minOf(dcpPanelMaxH.value * 0.30f, screenHeightDp * 0.10f).dp
        showHncsSheet && hncsPanelHdp > 0f ->
            (hncsPanelHdp * 0.70f).coerceAtMost(screenHeightDp * 0.30f).dp
        showLutSheet -> minOf(lutPanelMaxH.value * 0.30f, screenHeightDp * 0.11f).dp
        else -> 0.dp
    }
    val lutLift by androidx.compose.animation.core.animateDpAsState(
        targetValue = lutLiftTargetDp,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = 0.85f, stiffness = 380f,
        ),
        label = "lutLift",
    )

    // 系统回收站弹窗在途标志:重复发起会叠出第二个系统确认框
    var trashLaunching by remember { mutableStateOf(false) }
    val trashLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        trashLaunching = false
        if (result.resultCode == android.app.Activity.RESULT_OK) viewModel.refresh()
    }

    fun share(item: MediaItem) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = item.mimeType.ifEmpty { "image/*" }
            putExtra(Intent.EXTRA_STREAM, item.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "分享"))
    }

    fun trash(item: MediaItem) {
        if (trashLaunching) return
        val request: PendingIntent? = viewModel.createTrashRequest(item)
        if (request != null) {
            trashLaunching = true
            trashLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
        } else {
            viewModel.deleteDirect(item)
            viewModel.refresh()
        }
    }

    val editLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { viewModel.refresh() }

    /**
     * 交给系统编辑器处理(小米设备优先直起相册编辑器 com.miui.gallery)。
     * 编辑结果由编辑器自行存入 MediaStore,ContentObserver 会自动刷新进来。
     */
    fun edit(item: MediaItem) {
        val mime = item.mimeType.ifEmpty { "image/*" }
        // 查询用不带 data 的纯 type intent,匹配更稳
        val query = Intent(Intent.ACTION_EDIT).apply { setType(mime) }
        val candidates = context.packageManager.queryIntentActivities(query, 0)
        if (candidates.isEmpty()) {
            Toast.makeText(context, "未找到可用的编辑器", Toast.LENGTH_SHORT).show()
            return
        }
        val launch = Intent(Intent.ACTION_EDIT).apply {
            setDataAndType(item.uri, mime)
            // 只授予读权限:分区存储下我们不拥有该媒体文件,授予写权限会被
            // UriGrantsManagerService 直接拒绝(SecurityException 闪退)。
            // 编辑器保存新图走自己的 MediaStore insert 通道,不需要我们授写。
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri(item.displayName, item.uri)
        }
        val miui = candidates.firstOrNull { it.activityInfo.packageName == "com.miui.gallery" }
        val intent = if (miui != null) {
            launch.setClassName(miui.activityInfo.packageName, miui.activityInfo.name)
        } else {
            Intent.createChooser(launch, "编辑")
        }
        try {
            editLauncher.launch(intent)
        } catch (e: Exception) {
            // 个别 ROM 对定向组件仍可能拒绝授权,兜底不闪退
            Toast.makeText(context, "无法启动编辑器：${e.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
        }
    }

    // 局部采集层(2026-11-20):只包裹背景与 HorizontalPager,顶栏/底栏在外部安全采样模糊
    val viewerBackdrop = rememberLayerBackdrop()

    Box(
        modifier = Modifier
            .fillMaxSize()
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .layerBackdrop(viewerBackdrop),
        ) {
        // 背景层(照片之下):alpha 由 bgAlpha 驱动,随飞行并行渐入。
        // 用主题 background 色而非硬编码白——转场前期背景尚未不透明时,
        // 透出的是同色系下层而非突兀深浅反差(对照"照片四周黑框"的场景)
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = bgAlpha.value }
                .background(MaterialTheme.colorScheme.background)
        )
        if (items.isEmpty()) {
            Text(
                "没有可显示的内容",
                color = Color.Black.copy(alpha = 0.6f),
                modifier = Modifier.align(Alignment.Center),
            )
        } else {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxSize()
                    // 面板打开时照片整体上移+轻微收缩(绘制期变换,零重组),与新面板滑入同步;
                    // transformOrigin 默认 Center:中心不动、四周收缩,
                    // 顶部远离顶栏不遮挡、底部贴近面板不留大空白
                    .graphicsLayer {
                        translationY = -lutLift.toPx()
                        scaleX = 0.94f
                        scaleY = 0.94f
                    },
                pageSpacing = 8.dp,
                key = { items[it].uri },
                userScrollEnabled = current?.uri?.let { it !in zoomedPhotos } ?: true,
            ) { page ->
                val item = items[page]
                // 谷歌相册式翻页景深:非当前页轻微缩小+压暗,滑动时连续变化
                // (设置页「翻页景深」关闭时保持原位等亮度)
                // 【流畅度 2026-10-31】currentPageOffsetFraction 是逐帧变化的高频状态,
                // 原实现读在组合期 → 滑动时每帧重组所有已组合页(翻页最敏感时刻);
                // 现移入下方 graphicsLayer 绘制期读取,滑动全程零重组
                // (与 FastScroller「相位内化」同款纪律)。
                if (item.mediaType == MediaType.VIDEO) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val decay = abs(
                                    (pagerState.currentPage - page) +
                                        pagerState.currentPageOffsetFraction,
                                ).coerceIn(0f, 1f)
                                alpha = if (pageDepth) 1f - 0.35f * decay else 1f
                            }
                    ) {
                        VideoPlayer(
                            uri = item.uri,
                            isCurrentPage = page == pagerState.currentPage,
                        )
                    }
                } else {
                    val isCurrentPage = page == pagerState.currentPage
                    val pageRatio = if (item.width > 0 && item.height > 0) {
                        item.width.toFloat() / item.height
                    } else 0f
                    DisposableEffect(item.uri) {
                        onDispose { zoomedPhotos.remove(item.uri) }
                    }
                    Box(
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            val decay = abs(
                                (pagerState.currentPage - page) +
                                    pagerState.currentPageOffsetFraction,
                            ).coerceIn(0f, 1f)
                            val depthScale = if (pageDepth) 1f - 0.04f * decay else 1f
                            scaleX = depthScale
                            scaleY = depthScale
                            alpha = if (pageDepth) 1f - 0.35f * decay else 1f
                        },
                    ) {
                        ZoomableImage(
                            // model 恒定原图 uri;LUT 预览走覆盖层(previewBitmap),
                            // 消除「Uri↔Bitmap」model 交替触发 Coil 重载的闪烁。
                            // 对比态(按住「对比」)= 覆盖层置 null → 直接显示原图,零重载。
                            photoAspectRatio = pageRatio,
                            photoModifier = if (isCurrentPage) {
                                Modifier.gallerySharedElement(
                                    SharedKeys.forViewer(bucketId, item.uri.toString()),
                                )
                            } else Modifier,
                            onZoomChanged = { zoomed ->
                                if (zoomed) zoomedPhotos[item.uri] = true
                                else zoomedPhotos.remove(item.uri)
                            },
                            model = item.uri,
                            // HNCS 处理结果优先走覆盖层(与 LUT 预览同机制,零重载);
                            // 两者各自的「对比」都会把覆盖层置 null → 显示原图。
                            previewBitmap = when {
                                dcpVm.comparing -> null
                                dcpVm.preview != null -> dcpVm.preview
                                hncsVm.comparing -> null
                                hncsVm.preview != null -> hncsVm.preview
                                lutVm.comparing -> null
                                else -> lutVm.preview
                            },
                            // 高清显示层(合并小米方案):缩放 ≥1.1× 叠加原图分辨率
                            // 区域解码——媒体库尺寸未知(0)时关闭,避免坐标换算错误
                            hdSource = if (item.width > 0 && item.height > 0) {
                                HdSource(item.uri, item.width, item.height)
                            } else null,
                            contentDescription = item.displayName,
                            // 原始像素数驱动 OPPO 式最大缩放分级(1-50x,下限 3x)
                            sourceMegapixels =
                                if (item.width > 0 && item.height > 0) {
                                    item.width * item.height / 1_000_000f
                                } else 0f,
                            // 面板打开时点照片区(面板外)退出影调模式;否则单击切换顶/底栏
                            onTap = {
                                if (showDcpSheet) {
                                    showDcpSheet = false
                                    dcpVm.clearPreview()
                                } else if (showLutSheet) showLutSheet = false
                                else chromeVisible = !chromeVisible
                            },
                            onLoaded = { hasGainmap ->
                                hdrPages[item.uri.toString()] = hasGainmap
                            },
                            // 双击/回弹时长随设置页速度倍率缩放
                            speedScale = animSpeed,
                            // 下拉关闭(报告 2.6,设置页可关):进度驱动 chrome 淡出,
                            // 超阈值回调关闭(走 popExit fadeOut,照片保持下拉位收尾)
                            onDragCloseProgress = if (dragCloseEnabled) {
                                { dragCloseProgress = it }
                            } else null,
                            // 下拉关闭:面板打开时先关面板,再退出照片
                            onDragCloseConfirm = if (dragCloseEnabled) {
                                {
                                    if (showLutSheet) showLutSheet = false
                                    else closeViewer()
                                }
                            } else null,
                        )
                    }
                }
            }
        }
        }

        // 顶栏:毛玻璃半透栏(在 viewerBackdrop 之外采样下方照片)
        // chrome 揭示 = 传奇一瞬 a.s9 级联配方:打开曲线(M3 emphasized decelerate)
        // 快出慢入,顶栏先行、底栏错峰 BAR_STAGGER_FRACTION;退场用关闭曲线,顺序反转
        // (底栏先走、顶栏跟上)。时长随 animSpeed 缩放;总开关关闭时 1ms 即时完成。
        val chromeAnimScale = if (animEnabled) animSpeed else 0f
        val chromeInMs = (LeicaMomentInterpolators.OPEN_MS_COMPACT * chromeAnimScale).toInt().coerceAtLeast(1)
        val chromeOutMs = (LeicaMomentInterpolators.closeDurationMs(1f) * chromeAnimScale).toInt().coerceAtLeast(1)
        val chromeStaggerMs = (chromeInMs * LeicaMomentInterpolators.BAR_STAGGER_FRACTION).toInt()
        androidx.compose.animation.AnimatedVisibility(
            visible = chromeVisible,
            enter = androidx.compose.animation.fadeIn(
                androidx.compose.animation.core.tween(chromeInMs, easing = LeicaMomentInterpolators.Open),
            ) + androidx.compose.animation.slideInVertically(
                androidx.compose.animation.core.tween(chromeInMs, easing = LeicaMomentInterpolators.Open),
            ) { -it },
            exit = androidx.compose.animation.fadeOut(
                androidx.compose.animation.core.tween(chromeOutMs, delayMillis = chromeStaggerMs, easing = LeicaMomentInterpolators.Close),
            ) + androidx.compose.animation.slideOutVertically(
                androidx.compose.animation.core.tween(chromeOutMs, delayMillis = chromeStaggerMs, easing = LeicaMomentInterpolators.Close),
            ) { -it },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            val viewerSurface = MaterialTheme.colorScheme.surface
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    // 下拉关闭时随进度淡出(读 state 的绘制期 lambda,零重组)
                    .graphicsLayer { alpha = 1f - dragCloseProgress },
            ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    // 显式关闭 shadow/highlight/innerShadow:避免 HDR SDR-dimming 下
                    // Highlight.Default 变成刺眼白线、Shadow.Default 产生上方灰带
                    .drawBackdrop(
                        backdrop = viewerBackdrop,
                        shape = { RectangleShape },
                        effects = { blur(14.dp.toPx()) },
                        highlight = null,
                        shadow = null,
                        innerShadow = null,
                        onDrawSurface = { drawRect(viewerSurface.copy(alpha = 0.88f)) },
                    )
                    .statusBarsPadding()
                    .padding(vertical = 2.dp),
            ) {
                MiuixIconButton(onClick = ::closeViewer) {
                    Icon(
                        MiBack,
                        contentDescription = "返回",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Column(Modifier.weight(1f)) {
                    // 顶栏标题:翻页时日期标签按翻页方向滑出/滑入
                    // (传奇一瞬 smootherstep 家族:进入 Open 曲线、退出 Close 曲线)
                    val prevPage = remember { androidx.compose.runtime.mutableIntStateOf(pagerState.currentPage) }
                    val titleForward = pagerState.currentPage >= prevPage.intValue
                    LaunchedEffect(pagerState.currentPage) { prevPage.intValue = pagerState.currentPage }
                    androidx.compose.animation.AnimatedContent(
                        targetState = current?.uri,
                        transitionSpec = {
                            val enterFade = androidx.compose.animation.core.tween<Float>(
                                260, easing = LeicaMomentInterpolators.Open,
                            )
                            val enterSlide = androidx.compose.animation.core.tween<androidx.compose.ui.unit.IntOffset>(
                                260, easing = LeicaMomentInterpolators.Open,
                            )
                            val exitFade = androidx.compose.animation.core.tween<Float>(
                                180, easing = LeicaMomentInterpolators.Close,
                            )
                            val exitSlide = androidx.compose.animation.core.tween<androidx.compose.ui.unit.IntOffset>(
                                180, easing = LeicaMomentInterpolators.Close,
                            )
                            val dir = if (titleForward) 1 else -1
                            (
                                androidx.compose.animation.fadeIn(enterFade) +
                                    androidx.compose.animation.slideInVertically(enterSlide) { dir * it / 3 }
                                ) togetherWith (
                                androidx.compose.animation.fadeOut(exitFade) +
                                    androidx.compose.animation.slideOutVertically(exitSlide) { -dir * it / 3 }
                                )
                        },
                        label = "viewerTitle",
                    ) { titleUri ->
                        val titleItem = titleUri?.let { u -> items.firstOrNull { it.uri == u } }
                        Column {
                            if (titleItem != null) {
                                Text(
                                    text = Dates.viewerDateLabel(titleItem.sortTs),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    style = MaterialTheme.typography.titleLarge,
                                )
                                Text(
                                    text = Dates.viewerTimeLabel(titleItem.sortTs),
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                // RAW/UltraRAW 标识(2026-09-28,用户需求):时间下方,LEICA 一瞬式胶囊,
                                // 随顶栏 chrome 显隐;UltraRAW 框内两行 ULTRA/RAW、普通 RAW 框内一行。
                                val rawKind = rememberRawKind(titleItem.uri, titleItem.displayName, titleItem.mediaType)
                                if (rawKind != RawKind.NONE) {
                                    RawBadgePill(
                                        kind = rawKind,
                                        onSurface = true,
                                        large = true,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            // 用 12dp 柔和渐隐替代 0.5dp 硬线:HDR 模式下无白线与阶跃感
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(12.dp)
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            0f to viewerSurface.copy(alpha = 0.22f),
                            1f to Color.Transparent,
                        ),
                    ),
            )
            }
        }

        // 预览面板替代底部操作栏，退出面板后再显示常用操作。
        if (current != null) {
            // 底栏动作级联(传奇一瞬 a.s9.e「单进度派生」):一条 0..1 进度驱动全部
            // 动作钮,alpha = smoothstep(局部进度)、上浮 8dp×(1-α),级联步进 0.035;
            // 进度条自身仍走顶/底栏同款滑动,子钮在滑动之上再错峰,层次更灵动。
            val barReveal = remember { androidx.compose.animation.core.Animatable(0f) }
            val barShown = chromeVisible && !showLutSheet && !showDcpSheet && !showHncsSheet
            LaunchedEffect(barShown, chromeInMs, chromeOutMs) {
                if (barShown) {
                    barReveal.animateTo(
                        1f,
                        androidx.compose.animation.core.tween(chromeInMs, easing = LeicaMomentInterpolators.Open),
                    )
                } else {
                    barReveal.animateTo(
                        0f,
                        androidx.compose.animation.core.tween(chromeOutMs, easing = LeicaMomentInterpolators.Close),
                    )
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = barShown,
                // 底栏 = 级联第二拍:进场比顶栏晚 BAR_STAGGER_FRACTION,退场先行
                enter = androidx.compose.animation.fadeIn(
                    androidx.compose.animation.core.tween(chromeInMs, delayMillis = chromeStaggerMs, easing = LeicaMomentInterpolators.Open),
                ) + androidx.compose.animation.slideInVertically(
                    androidx.compose.animation.core.tween(chromeInMs, delayMillis = chromeStaggerMs, easing = LeicaMomentInterpolators.Open),
                ) { it },
                exit = androidx.compose.animation.fadeOut(
                    androidx.compose.animation.core.tween(chromeOutMs, easing = LeicaMomentInterpolators.Close),
                ) + androidx.compose.animation.slideOutVertically(
                    androidx.compose.animation.core.tween(chromeOutMs, easing = LeicaMomentInterpolators.Close),
                ) { it },
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                val barSurface = MaterialTheme.colorScheme.surface
                val barOnSurface = MaterialTheme.colorScheme.onSurface
                val barShape = Capsule()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        // 同顶栏:HDR 在屏时压暗底栏,突出照片本身(下限 0.7),再乘下拉关闭淡出因子
                        .graphicsLayer {
                            val ratio =
                                if (hdrXdr) hdrVisibleRatio(pagerState, pageIsHdr) else 0f
                            alpha = (1f - 0.3f * ratio) * (1f - dragCloseProgress)
                        }
                        .dropShadow(
                            shape = CircleShape,
                            shadow = Shadow(radius = 8.dp, color = Color.Black, alpha = 0.055f),
                        )
                        .drawBackdrop(
                            backdrop = viewerBackdrop,
                            shape = { barShape },
                            effects = {
                                blur(14.dp.toPx())
                            },
                            highlight = { Highlight.Default.copy(alpha = 0.16f) },
                            shadow = null,
                            innerShadow = null,
                            onDrawSurface = { drawRect(barSurface.copy(alpha = 0.94f)) },
                        )
                        .border(0.5.dp, barOnSurface.copy(alpha = 0.06f), CircleShape)
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceEvenly,
                ) {
                    val onBar = MaterialTheme.colorScheme.onSurface
                    if (current.mediaType == MediaType.IMAGE) {
                        ViewerAction(
                            MiMagic, "构图", MaterialTheme.colorScheme.primary,
                            reveal = { LeicaMomentInterpolators.childAlpha(barReveal.value, 0) },
                        ) { onCompose(current.uri) }
                        ViewerAction(
                            MiLut, "影调", onBar,
                            reveal = { LeicaMomentInterpolators.childAlpha(barReveal.value, 1) },
                        ) {
                            lutVm.start(current.uri)
                            dcpVm.clearPreview()
                            showLutSheet = true
                        }
                    } else {
                        val isFavorite = current.uri.toString() in favoriteIds
                        ViewerAction(
                            MiShare, "分享", onBar,
                            reveal = { LeicaMomentInterpolators.childAlpha(barReveal.value, 0) },
                        ) { share(current) }
                        ViewerAction(
                            icon = if (isFavorite) MiHeartFill else MiHeart,
                            label = if (isFavorite) "已收藏" else "收藏",
                            tint = if (isFavorite) MaterialTheme.colorScheme.primary else onBar,
                            reveal = { LeicaMomentInterpolators.childAlpha(barReveal.value, 1) },
                        ) { viewModel.toggleFavorite(current) }
                    }
                    ViewerAction(MiEdit, "编辑", onBar, reveal = { LeicaMomentInterpolators.childAlpha(barReveal.value, 2) }) {
                        if (current.mediaType == MediaType.IMAGE) viewerMenu = ViewerMenu.EDIT
                        else edit(current)
                    }
                    ViewerAction(MiDots, "更多", onBar, reveal = { LeicaMomentInterpolators.childAlpha(barReveal.value, 3) }) {
                        viewerMenu = ViewerMenu.MORE
                    }
                }
            }
        }

        if (current != null) viewerMenu?.let { menu ->
            ViewerMenuSheet(title = menu.title, onDismiss = { viewerMenu = null }) {
                when (menu) {
                    ViewerMenu.EDIT -> {
                        if (canOpenFilm || canOpenJtl) {
                            MenuRow("胶片显影", icon = { FilmStripIcon(tint = it, size = 20.dp) }) {
                                viewerMenu = null
                                openFilm(current.uri, current.displayName, canOpenFilm, canOpenJtl)
                            }
                        }
                        HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                        val canUseCameraStyle =
                            com.galleryai.hncs.HncsSource.isSupported(current.displayName) &&
                                com.galleryai.ui.settings.HncsPrefs.hncsEnabled(context)
                        MenuRow(MiDcp, "相机配置文件 · DCP") {
                            viewerMenu = null
                            dcpVm.start(current.uri)
                            showDcpSheet = true
                        }
                        if (canUseCameraStyle && !hncsVm.processing) {
                            if (hncsVm.active) {
                                MenuRow(MiCheck, "保存相机风格成片") {
                                    viewerMenu = null
                                    hncsVm.save { ok ->
                                        val message = if (ok) "成片已保存到 Pictures/GalleryAI" else "保存失败"
                                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                    }
                                }
                                MenuRow(MiTune, "恢复原图") {
                                    viewerMenu = null
                                    hncsVm.restore()
                                }
                            } else {
                                MenuRow(MiTune, "品牌色彩风格 · HNCS") {
                                    viewerMenu = null
                                    dcpVm.clearPreview()
                                    showHncsSheet = true
                                }
                            }
                        }
                        MenuRow(MiEdit, "用其他应用编辑") {
                            viewerMenu = null
                            edit(current)
                        }
                    }
                    ViewerMenu.MORE -> {
                        if (current.mediaType == MediaType.IMAGE) {
                            val isFavorite = current.uri.toString() in favoriteIds
                            MenuRow(MiShare, "分享") {
                                viewerMenu = null
                                share(current)
                            }
                            MenuRow(
                                icon = if (isFavorite) MiHeartFill else MiHeart,
                                text = if (isFavorite) "取消收藏" else "收藏",
                            ) {
                                viewerMenu = null
                                viewModel.toggleFavorite(current)
                            }
                        }
                        MenuRow(MiInfo, "详细信息") {
                            viewerMenu = null
                            showInfo = true
                        }
                        if (current.mediaType == MediaType.IMAGE) {
                            MenuRow(MiGrid, "取景辅助") {
                                viewerMenu = null
                                showComposition = true
                            }
                        }
                        MenuRow(MiTrash, "删除", tint = MaterialTheme.colorScheme.error) {
                            viewerMenu = null
                            showDeleteConfirm = true
                        }
                    }
                }
            }
        }

        // 取景辅助(3D 构图候选卡片堆,传奇一瞬 Q4 动效移植):
        // 置于 chrome 与各面板之上;打开期间覆盖全屏消费手势,点按/返回键退出
        if (showComposition && current != null && current.mediaType == MediaType.IMAGE) {
            CompositionAssistOverlay(
                photoUri = current.uri,
                animEnabled = animEnabled,
                animSpeed = animSpeed,
                onDismiss = { showComposition = false },
                bitmapCache = compositionBitmapCache,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // LUT 影调推荐面板(深色半透明,底部对齐;与照片上移同步滑入)
        Box(Modifier.align(Alignment.BottomCenter)) {
            ViewerLutPanel(
                vm = lutVm,
                show = showLutSheet,
                panelMaxHeight = lutPanelMaxH,
                onDismiss = { showLutSheet = false },
                onSaved = {
                    Toast.makeText(context, "已保存到 Pictures/GalleryAI", Toast.LENGTH_SHORT).show()
                },
            )
        }

        // DCP 相机外观面板(与影调面板同机制:底部对齐、限高、打开即预览)
        Box(Modifier.align(Alignment.BottomCenter)) {
            DcpProfilePanel(
                vm = dcpVm,
                show = showDcpSheet,
                panelMaxHeight = dcpPanelMaxH,
                onDismiss = {
                    showDcpSheet = false
                    dcpVm.clearPreview()
                },
                onSaved = {
                    Toast.makeText(
                        context,
                        "DCP 成片已保存到 Pictures/GalleryAI",
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            )
        }

        // RAW 相机风格面板(多品牌 look 选择+处理,与影调面板同机制)
        // 紧凑常驻:品牌 tab + look 卡片行,点选即处理不收起,连续预览连续切换(2026-09-28 连续预览反馈)
        // ⚠️ 必须包 BottomCenter Box:Box 子项默认 TopStart,漏包会整面板贴顶叠状态栏
        // (2026-09-28 两轮反馈真因,真机截图 20:17 取证)
        Box(Modifier.align(Alignment.BottomCenter)) {
            HncsBrandPanel(
                vm = hncsVm,
                show = showHncsSheet,
                panelMaxHeight = hncsPanelMaxH,
                currentUri = current?.uri,
                displayName = current?.displayName ?: "",
                onDismiss = { showHncsSheet = false },
                onSave = {
                    hncsVm.save { ok ->
                        Toast.makeText(
                            context,
                            if (ok) "HNCS 成片已保存到 Pictures/GalleryAI" else "保存失败",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                onPanelHeightChanged = { hncsPanelHdp = it.value },
            )
        }

        // 徕卡一瞬入口(2026-10-01):识别命中(XMP Legend.*)的照片,底栏上方
        // 悬浮胶囊(仿小米相册「⬡ 徕卡一瞬」),点击进入 M3 二次处理页。
        // 2026-11-08:bucketName 参与判定 → 旧版导出(Pictures/LeicaMoment)也能进。
        val currentIsLeica = current?.let {
            com.galleryai.leica.rememberLeicaMoment(
                it.uri, it.displayName, it.mediaType, it.bucketName,
            )
        } == true
        val filmTag = current?.let {
            com.galleryai.film.rememberFilmTag(it.uri, it.displayName, it.mediaType)
        }
        val showQuickActions = chromeVisible && !showLutSheet && !showDcpSheet &&
            !showHncsSheet && !showComposition && !showFilmSheet && !showM3Sheet
        val quickActionBottom = 100.dp
        val quickActionSurface = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)
        val quickActionInk = MaterialTheme.colorScheme.onSurface
        if (currentIsLeica && showQuickActions && current.mediaType == MediaType.IMAGE && !hncsVm.processing) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = quickActionBottom + if (canOpenFilm || filmTag != null) 46.dp else 0.dp)
                    .dropShadow(
                        shape = CircleShape,
                        shadow = Shadow(radius = 12.dp, color = Color.Black, alpha = 0.16f),
                    )
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.92f))
                    .border(0.7.dp, Color.Black.copy(alpha = 0.08f), CircleShape)
                    .clickable {
                        android.util.Log.i("M3Sheet", "pill clicked -> open(confirm page)")
                        m3Vm.open(current.uri, current.bucketName)
                        showM3Sheet = true
                    }
                    .padding(horizontal = 16.dp, vertical = 9.dp),
            ) {
                com.galleryai.leica.LeicaBadgeDark()
                Spacer(Modifier.width(7.dp))
                Text(
                    "徕卡一瞬",
                    color = Color.Black.copy(alpha = 0.85f),
                    fontSize = 14.sp,
                )
            }
        }

        // 胶片显影入口(2026-11-25):仅 RAW/UltraRAW。仿徕卡一瞬胶囊的体量与位置,
        // 内容为「源格式 + 引擎图标 + 显影」——先如实告诉用户"这是 RAW"，
        // 再给出渲染入口；非 RAW 不出现（JPEG 在这条链上没有合法输入）。
        if (canOpenFilm && filmTag?.isJtl != true && showQuickActions && current != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = quickActionBottom)
                    .dropShadow(
                        shape = CircleShape,
                        shadow = Shadow(radius = 12.dp, color = Color.Black, alpha = 0.16f),
                    )
                    .clip(CircleShape)
                    .background(quickActionSurface)
                    .border(0.7.dp, quickActionInk.copy(alpha = 0.10f), CircleShape)
                    .clickable(role = Role.Button, onClickLabel = "显影") {
                        openFilm(current.uri, current.displayName, canOpenFilm, canOpenJtl)
                    }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                RawBadgePill(kind = currentRawKind, onSurface = true)
                Spacer(Modifier.width(7.dp))
                Box(
                    Modifier
                        .width(0.7.dp)
                        .height(14.dp)
                        .background(quickActionInk.copy(alpha = 0.14f)),
                )
                Spacer(Modifier.width(7.dp))
                FilmStripIcon(tint = quickActionInk, size = 16.dp)
                Spacer(Modifier.width(5.dp))
                Text(
                    "显影",
                    color = quickActionInk,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
        }

        // 胶片成片识别胶囊(2026-11-26):导出时写了元数据标记,这里认出来——
        // **不是烧在像素上的角标**,和徕卡一瞬同一套机制。点击回到原 RAW 继续调参。
        if (filmTag != null && showQuickActions &&
            (currentRawKind == RawKind.NONE || filmTag.isJtl) && !hncsVm.processing
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = quickActionBottom)
                    .dropShadow(
                        shape = CircleShape,
                        shadow = Shadow(radius = 12.dp, color = Color.Black, alpha = 0.16f),
                    )
                    .clip(CircleShape)
                    .background(quickActionSurface)
                    .border(0.7.dp, quickActionInk.copy(alpha = 0.10f), CircleShape)
                    .clickable(role = Role.Button, onClickLabel = "继续显影") {
                        val src = filmTag.source?.let { runCatching { Uri.parse(it) }.getOrNull() }
                        val sourceName = src?.let { original ->
                            items.firstOrNull { it.uri == original }?.displayName
                                ?: filmTag.sourceName ?: original.lastPathSegment.orEmpty()
                        }.orEmpty()
                        val jtlSupported = jtlAvailable && com.galleryai.jtl.JcamRuntime.supports(sourceName)
                        if (src != null && (!filmTag.isJtl || (src.scheme == "content" && jtlSupported))) {
                            openFilm(
                                src, sourceName,
                                native = !filmTag.isJtl || sourceName.endsWith(".dng", ignoreCase = true),
                                jtl = jtlSupported,
                                restore = if (filmTag.isJtl) null else filmTag.toParams(),
                                jtlRestore = filmTag.takeIf { it.isJtl },
                            )
                        } else {
                            Toast.makeText(
                                context,
                                "无法打开这条成片的原片继续显影",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                FilmStripIcon(tint = filmTag.accent, size = 17.dp)
                Spacer(Modifier.width(7.dp))
                Text(
                    filmTag.engineTitle,
                    color = quickActionInk,
                    style = MaterialTheme.typography.labelLarge,
                )
                filmTag.lookLabel?.let { label ->
                    Spacer(Modifier.width(6.dp))
                    Text(
                        label,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }

        // 徕卡一瞬 M3 处理页(2026-10-01:全屏 overlay,后台等待/取消处理)
        if (showM3Sheet) {
            val m3State by m3Vm.state.collectAsState()
            android.util.Log.i("M3Sheet", "composing sheet phase=${m3State.phase}")
            com.galleryai.leica.M3ProcessingSheet(
                vm = m3Vm,
                state = m3State,
                onDismiss = {
                    android.util.Log.i("M3Sheet", "onDismiss -> hide")
                    showM3Sheet = false
                },
                onSave = { ok ->
                    Toast.makeText(
                        context,
                        if (ok) "M3 成片已保存到 Pictures/GalleryAI" else "保存失败",
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            )
        }

        filmRequest?.let { FilmWorkspace(filmVm, it, onClose = { filmRequest = null }) }

        // HNCS 处理中指示条(解码+管线 1-2 分钟级,居中提示避免"点了没反应")
        if (hncsVm.processing) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.align(Alignment.Center),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
                        .background(androidx.compose.ui.graphics.Color(0x66, 0x00, 0x00, 0x00))
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                ) {
                    androidx.compose.material3.CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        hncsVm.phase ?: "HNCS 处理中…",
                        fontSize = 13.sp,
                        color = androidx.compose.ui.graphics.Color.White,
                    )
                }
            }
        }
        // HNCS 错误提示(处理失败时一次性 Toast)
        LaunchedEffect(hncsVm.lastError) {
            hncsVm.lastError?.let {
                Toast.makeText(context, "HNCS 处理失败：$it", Toast.LENGTH_LONG).show()
                hncsVm.clearError()
            }
        }

        if (showDeleteConfirm && current != null) {
            // miuix OverlayDialog:HyperOS 式弹窗(取消/删除分列 + 中缝分隔线)
            top.yukonga.miuix.kmp.overlay.OverlayDialog(
                show = true,
                title = "移入回收站?",
                summary = "「${current.displayName}」将被移入系统回收站。",
                onDismissRequest = { showDeleteConfirm = false },
                renderInRootScaffold = false,
            ) {
                Row(Modifier.fillMaxWidth()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clickable { showDeleteConfirm = false }
                            .padding(vertical = 10.dp),
                    ) {
                        Text("取消", color = MaterialTheme.colorScheme.onSurface)
                    }
                    Box(
                        Modifier
                            .width(1.dp)
                            .height(20.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant)
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                showDeleteConfirm = false
                                trash(current)
                            }
                            .padding(vertical = 10.dp),
                    ) {
                        Text("删除", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }

        if (showInfo && current != null) {
            top.yukonga.miuix.kmp.overlay.OverlayDialog(
                show = true,
                title = "详细信息",
                onDismissRequest = { showInfo = false },
                renderInRootScaffold = false,
            ) {
                Column {
                    // 分组 + 键值两列(标签固定宽、值左对齐换行):层级清晰,
                    // 取代原先 1:1 平铺的六行文本
                    InfoGroup(title = "文件") {
                        InfoRow("名称", current.displayName)
                        InfoRow("类型", friendlyType(current.mimeType))
                        InfoRow("大小", formatSize(current.size))
                    }
                    InfoGroup(title = if (current.dateTakenMs > 0) "拍摄" else "添加") {
                        InfoRow("时间", Dates.fullLabel(current.sortTs))
                        InfoRow("相册", current.bucketName)
                    }
                    if ((current.width > 0 && current.height > 0) || current.mediaType == MediaType.VIDEO) {
                        InfoGroup(title = "媒体") {
                            if (current.width > 0 && current.height > 0) {
                                val mp = current.width.toLong() * current.height / 1_000_000.0
                                InfoRow(
                                    "分辨率",
                                    "${current.width} × ${current.height}" +
                                        if (mp >= 1.0) " · %.1fMP".format(mp) else "",
                                )
                            }
                            if (current.mediaType == MediaType.VIDEO) {
                                InfoRow("时长", formatDuration(current.durationMs))
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showInfo = false }
                            .padding(vertical = 10.dp),
                    ) {
                        Text("关闭", color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

/**
 * HDR 可见度(0..1):小米 onSlipping → updateHdrBrightRatio(1-progress) 的公开 API 近似。
 * 当前页与滑向页的 gainmap 权重按 Pager 偏移取大——从 HDR 页滑走时可见度 1→0 连续回落,
 * 滑入 HDR 页时 0→1 连续上升,给"亮度在照片间渐变"的观感。
 */
private fun hdrVisibleRatio(
    pagerState: androidx.compose.foundation.pager.PagerState,
    isHdr: (Int) -> Boolean,
): Float {
    val off = pagerState.currentPageOffsetFraction
    val cur = pagerState.currentPage
    val incoming = if (off >= 0f) cur - 1 else cur + 1
    val a = if (isHdr(cur)) (1f - abs(off)).coerceIn(0f, 1f) else 0f
    val b = if (isHdr(incoming)) abs(off).coerceIn(0f, 1f) else 0f
    return maxOf(a, b)
}

@Composable
private fun ViewerAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    /** 级联显现进度提供者(0..1,传奇一瞬 a.s9.e):绘制期读取,零重组。默认恒显。 */
    reveal: () -> Float = { 1f },
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .graphicsLayer {
                val a = reveal().coerceIn(0f, 1f)
                alpha = a
                translationY = 8.dp.toPx() * (1f - a)
            }
            .widthIn(min = 60.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        Spacer(Modifier.height(3.dp))
        Text(label, color = tint, style = MaterialTheme.typography.labelSmall)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ViewerMenuSheet(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
        )
        Column(
            Modifier.fillMaxWidth()
                .heightIn(max = 440.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp)
                .padding(bottom = 12.dp),
        ) { content() }
    }
}

@Composable
private fun MenuRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    MenuRow(text, tint, icon = {
        Icon(icon, contentDescription = null, tint = it, modifier = Modifier.size(20.dp))
    }, onClick = onClick)
}

@Composable
private fun MenuRow(
    text: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    icon: @Composable (Color) -> Unit,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        icon(tint)
        Spacer(Modifier.width(12.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = tint,
        )
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1 shl 20 -> "%.1f MB".format(bytes / 1048576.0)
    bytes >= 1 shl 10 -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}


/** 信息面板分组:小标题 + 内容。 */
@Composable
private fun InfoGroup(title: String, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp, bottom = 2.dp),
    )
    androidx.compose.foundation.layout.Column(
        modifier = Modifier.fillMaxWidth(),
        content = content,
    )
}

/** 信息行:标签固定宽(对齐成列)+ 值左对齐自动换行。 */
@Composable
private fun InfoRow(label: String, value: String) {
    androidx.compose.foundation.layout.Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(64.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

/** MIME → 友好类型名(信息面板展示用)。 */
private fun friendlyType(mime: String): String = when (mime.lowercase()) {
    "image/jpeg" -> "JPEG 图片"
    "image/png" -> "PNG 图片"
    "image/heic", "image/heif" -> "HEIF 图片"
    "image/webp" -> "WebP 图片"
    "image/gif" -> "GIF 图片"
    "video/mp4" -> "MP4 视频"
    "video/quicktime" -> "MOV 视频"
    "video/webm" -> "WebM 视频"
    else -> mime.ifBlank { "未知" }
}
