package com.galleryai.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import kotlin.math.abs
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.galleryai.composition.ui.icons.MiHeart
import com.galleryai.composition.ui.icons.MiShare
import com.galleryai.composition.ui.icons.MiTrash
import com.galleryai.composition.ui.icons.miAlbums
import com.galleryai.composition.ui.icons.miPhotos
import com.galleryai.composition.ui.icons.miSearch
import com.galleryai.ui.albums.CollectionsScreen
import com.galleryai.ui.components.AdaptiveBottomBar
import com.galleryai.ui.components.BarGrip
import com.galleryai.ui.components.NavigationGlass
import com.galleryai.ui.components.GlassTab
import com.galleryai.ui.components.SelectionActionsRow
import com.galleryai.ui.components.shareUris
import com.galleryai.ui.photos.PhotosScreen
import com.galleryai.ui.photos.ScrollTopControl
import com.galleryai.ui.search.SearchScreen
import com.galleryai.ui.settings.BottomBarPrefs
import com.galleryai.viewmodel.LibraryViewModel
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import top.yukonga.miuix.kmp.basic.NavigationBarItem

private data class Tab(
    val route: String,
    val label: String,
    val icon: (selected: Boolean) -> ImageVector,
)

private val TAB_ROUTES = listOf("tab/albums", "tab/photos", "tab/search")

private val TABS = listOf(
    Tab("tab/albums", "相册") { miAlbums(it) },
    Tab("tab/photos", "照片") { miPhotos(it) },
    Tab("tab/search", "搜索") { miSearch(it) },
)

/**
 * 主界面:Scaffold + 底部三 Tab(照片/相册/搜索)。
 * Tab 用独立 NavHost,切换时保存/恢复各自状态。
 * [glassNav] = false 时用 HyperOS 标准底栏;true 时用悬浮底栏(自由定位 overlay):
 * - [barStyle] = 模糊(Haze 实时模糊)或 液态玻璃(AGSL 折射);
 * - [adaptiveGrip] = 开启时,手指在哪半边滑动,底栏动画移到哪半边(Flowmix 式握持)。
 */
@Composable
fun MainScreen(
    onOpenViewer: (uri: String, bucketId: Long) -> Unit,
    onOpenAlbum: (bucketId: Long, name: String) -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenSettings: () -> Unit = {},
    glassNav: Boolean = false,
    barStyle: String = BottomBarPrefs.STYLE_BLUR,
    tweaks: BottomBarPrefs.Tweaks = BottomBarPrefs.Tweaks(),
    adaptiveGrip: Boolean = true,
    /** 照片页双指切挡上报:写 prefs + 同步设置页与 AppNavHost 的 defaultLayout。 */
    onLadderChanged: (Int) -> Unit = {},
    showAlbumCovers: Boolean = true,
    defaultLayout: Int = 1,
    gridPlacement: Boolean = true,
    titleBlur: Boolean = true,
    springCascade: Boolean = false,
    animSpeed: Float = 1f,
) {
    val activity = LocalContext.current as ComponentActivity
    val viewModel: LibraryViewModel = hiltViewModel(activity)
    val tabNavController = rememberNavController()
    val backStackEntry by tabNavController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    // 照片页网格滚动中(P5):底栏液态胶囊据此跳过 lens,停稳恢复
    var photoGridScrolling by remember { mutableStateOf(false) }

    // 多选模式:底栏(标准/玻璃)切换为批量操作(分享/收藏/删除)
    val media by viewModel.media.collectAsState()
    val selectionMode = viewModel.selectionMode
    val selectedItems = remember(media, viewModel.selection) {
        media.filter { it.uri.toString() in viewModel.selection }
    }
    val context = activity
    // 系统回收站弹窗在途标志:重复发起会叠出第二个系统确认框(用户须手动关)
    var trashLaunching by remember { mutableStateOf(false) }
    val batchTrashLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        trashLaunching = false
        // 仅系统确认(允许)后清选并刷新;拒绝/取消保留选择
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            viewModel.clearSelection()
            viewModel.refresh()
        }
    }

    fun shareSelection() {
        shareUris(context, selectedItems, "分享 ${selectedItems.size} 项")
    }

    fun favoriteSelection() {
        viewModel.addFavorites(selectedItems)
        Toast.makeText(context, "已收藏 ${selectedItems.size} 项", Toast.LENGTH_SHORT).show()
    }

    fun deleteSelection() {
        if (trashLaunching) return
        val request = viewModel.createTrashRequest(selectedItems)
        if (request != null) {
            trashLaunching = true
            batchTrashLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
        } else {
            val n = selectedItems.size
            viewModel.deleteDirect(selectedItems)
            viewModel.clearSelection()
            Toast.makeText(context, "已删除 $n 项", Toast.LENGTH_SHORT).show()
        }
    }

    fun runSelectionAction(route: String) {
        when (route) {
            "act/share" -> shareSelection()
            "act/favorite" -> favoriteSelection()
            "act/delete" -> deleteSelection()
        }
    }

    fun navigate(tab: Tab) {
        tabNavController.navigate(tab.route) {
            popUpTo(tabNavController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    // 采集层:Kyant0 Backdrop 统一管线——内容经 layerBackdrop 记录一次,
    // 模糊与液态玻璃两种风格都从同一层采样(替代原先 HazeState + GraphicsLayer 双轨)
    val backdrop = rememberLayerBackdrop()
    // 握姿:吸附侧(CENTER = 底部居中)。开启自适应握持后随首次滑动方向移动。
    // 用 rememberSaveable 存序号而不是枚举:进入多选时 MainScreen 会被重建,
    // 普通 remember 会被销毁 —— 真机上表现为「多选一下竖栏就没了」,退出也不回来。
    var gripOrdinal by rememberSaveable { mutableIntStateOf(BarGrip.CENTER.ordinal) }
    val grip = BarGrip.values().getOrElse(gripOrdinal) { BarGrip.CENTER }
    // 关掉自适应握持时把已经摆在侧边的底栏收回中间,
    // 否则会出现「开关关了却还是竖栏」的半生效状态(vc187)
    LaunchedEffect(adaptiveGrip) {
        if (!adaptiveGrip) gripOrdinal = BarGrip.CENTER.ordinal
    }
    // 「回到顶部」按钮挂在采集层之外,状态从这里下发给照片页(vc185)
    val scrollTop = remember { ScrollTopControl() }
    // 玻璃模式下内容下沉到栏下,网格额外留出底栏高度,末行能滚出遮挡区
    val extraBottom = if (glassNav) 92.dp else 0.dp

    // 悬浮底栏沿用三栏顺序，统一使用线型图标和选中态。
    val primary = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val errorColor = MaterialTheme.colorScheme.error
    val activeTabInk = if (barStyle == BottomBarPrefs.STYLE_LIQUID) onSurface else primary
    val glassTabs = remember(activeTabInk, onSurface) {
        listOf(
            GlassTab("tab/albums", "相册") { selected ->
                Icon(
                    miAlbums(selected),
                    contentDescription = "相册",
                    modifier = Modifier.size(22.dp),
                    tint = if (selected) activeTabInk else onSurface.copy(alpha = 0.87f),
                )
            },
            GlassTab("tab/photos", "照片") { selected ->
                Icon(
                    miPhotos(selected),
                    contentDescription = "照片",
                    modifier = Modifier.size(22.dp),
                    tint = if (selected) activeTabInk else onSurface.copy(alpha = 0.87f),
                )
            },
            GlassTab("tab/search", "搜索") { selected ->
                Icon(
                    miSearch(selected),
                    contentDescription = "搜索",
                    modifier = Modifier.size(22.dp),
                    tint = if (selected) activeTabInk else onSurface.copy(alpha = 0.87f),
                )
            },
        )
    }
    // 多选模式的玻璃底栏条目:三个批量操作覆盖原本三个 tab
    val glassSelectionTabs = remember(primary, onSurface, errorColor) {
        listOf(
            GlassTab("act/share", "分享") { _ ->
                Icon(
                    MiShare,
                    contentDescription = "分享",
                    modifier = Modifier.size(22.dp),
                    tint = onSurface,
                )
            },
            GlassTab("act/favorite", "收藏") { _ ->
                Icon(
                    MiHeart,
                    contentDescription = "收藏",
                    modifier = Modifier.size(22.dp),
                    tint = onSurface,
                )
            },
            GlassTab("act/delete", "删除") { _ ->
                Icon(
                    MiTrash,
                    contentDescription = "删除",
                    modifier = Modifier.size(22.dp),
                    tint = errorColor,
                )
            },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        // 悬浮底栏不占 Scaffold 槽位:作为全屏 overlay 自由定位(握姿可移到侧边)
        bottomBar = {
            if (!glassNav) {
                AnimatedContent(
                    targetState = selectionMode,
                    transitionSpec = {
                        // 多选操作与导航 tab 交叉淡化 + 轻微上滑/回落
                        (fadeIn(tween(200)) + slideInVertically(tween(220)) { it / 3 })
                            .togetherWith(
                                fadeOut(tween(150)) + slideOutVertically(tween(150)) { it / 3 }
                            )
                    },
                    label = "bottomBarMode",
                ) { selecting ->
                    if (selecting) {
                        Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                            SelectionActionsRow(
                                onShare = ::shareSelection,
                                onFavorite = ::favoriteSelection,
                                onDelete = ::deleteSelection,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding()
                                    .padding(vertical = 4.dp),
                            )
                        }
                    } else {
                        // miuix NavigationBar:HyperOS 同款底栏(选中加粗、系统配色、自带 insets)
                        top.yukonga.miuix.kmp.basic.NavigationBar {
                            TABS.forEach { tab ->
                                val selected = currentRoute == tab.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigate(tab) },
                                    icon = tab.icon(selected),
                                    label = tab.label,
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        val pageGestures = Modifier
            .then(
                if (glassNav && adaptiveGrip && !selectionMode) {
                        // 观察手势(不消费):首次滑动超过 touchSlop 后,按起始触点所在半边设置握持侧。
                        // 多选模式下禁用:滑选拖动会误触发握持,把多选操作底栏挪成侧边竖排
                        Modifier.pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val slop = viewConfiguration.touchSlop
                                var moved = 0f
                                var triggered = false
                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (!triggered) {
                                        moved += event.changes
                                            .filter { it.pressed }
                                            .sumOf {
                                                // 忽略消费标记:LazyGrid 滚动会先消费位移(子先于父),
                                                // positionChange() 对已消费事件返回 0 导致永不触发
                                                it.positionChangeIgnoreConsumed()
                                                    .getDistance().toDouble()
                                            }.toFloat()
                                        if (moved > slop) {
                                            gripOrdinal = if (down.position.x < size.width / 2f) {
                                                BarGrip.LEFT.ordinal
                                            } else {
                                                BarGrip.RIGHT.ordinal
                                            }
                                            triggered = true
                                        }
                                    }
                                    if (event.changes.none { it.pressed }) break
                                }
                            }
                        }
                } else {
                        Modifier
                }
            )
            // 左右滑切 tab(v3.9.0):照片页向右滑→相册、向左滑→搜索;
            // 并增强为"相邻 tab 互滑"(相册页左滑回照片、搜索页右滑回照片,
            // 页签直觉一致)。只判定水平方向(与网格垂直滚动、双指捏合不冲突);
            // 命中后消费事件;多选模式禁用(滑选拖动会被误判)。
            // 切页时转场动画与底栏药丸弹簧同步联动。
            .then(
                if (!selectionMode && currentRoute in TAB_ROUTES) {
                        Modifier.pointerInput(currentRoute) {
                            val threshold = 150.dp.toPx()
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                var dx = 0f
                                var dy = 0f
                                var decided = false
                                var horizontal = false
                                val slop = viewConfiguration.touchSlop
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.pressed } ?: break
                                    val d = ch.positionChange()
                                    dx += d.x
                                    dy += d.y
                                    if (!decided && (abs(dx) > slop * 2 || abs(dy) > slop)) {
                                        decided = true
                                        horizontal = abs(dx) > abs(dy) * 1.3f
                                    }
                                    if (decided && horizontal) ch.consume()
                                }
                                if (decided && horizontal && abs(dx) > threshold) {
                                    val toRight = dx > 0
                                    val target = when (currentRoute) {
                                        "tab/photos" -> if (toRight) "tab/albums" else "tab/search"
                                        "tab/albums" -> if (toRight) null else "tab/photos"
                                        "tab/search" -> if (toRight) "tab/photos" else null
                                        else -> null
                                    }
                                    target?.let { navigate(TABS.first { t -> t.route == it }) }
                                }
                            }
                        }
                } else {
                        Modifier
                }
            )
        Box(Modifier.fillMaxSize()) {
            NavHost(
                navController = tabNavController,
                startDestination = "tab/photos",
                // tab 间转场(v3.9.0):按相册→照片→搜索的顺序做水平推拉,
                // 与左右滑手势方向一致(向右滑=回到左侧的相册,向左滑=进入右侧的搜索)。
                // 时长随 animSpeed 缩放;底栏药丸由 selectedRoute 变化驱动弹簧联动。
                enterTransition = {
                    val d = tabDir(initialState.destination.route, targetState.destination.route)
                    slideInHorizontally(com.galleryai.ui.theme.MotionSpec.page(animSpeed)) { w -> d * w / 2 } +
                        fadeIn(com.galleryai.ui.theme.MotionSpec.content())
                },
                exitTransition = {
                    val d = tabDir(initialState.destination.route, targetState.destination.route)
                    slideOutHorizontally(com.galleryai.ui.theme.MotionSpec.page(animSpeed)) { w -> -d * w / 4 } +
                        fadeOut(com.galleryai.ui.theme.MotionSpec.content())
                },
                popEnterTransition = {
                    val d = tabDir(initialState.destination.route, targetState.destination.route)
                    slideInHorizontally(com.galleryai.ui.theme.MotionSpec.page(animSpeed)) { w -> -d * w / 2 } +
                        fadeIn(com.galleryai.ui.theme.MotionSpec.content())
                },
                popExitTransition = {
                    val d = tabDir(initialState.destination.route, targetState.destination.route)
                    slideOutHorizontally(com.galleryai.ui.theme.MotionSpec.page(animSpeed)) { w -> d * w / 2 } +
                        fadeOut(com.galleryai.ui.theme.MotionSpec.content())
                },
                // 采集层只包页面内容(不含底栏 overlay):否则底栏图标/标签会被
                // 采进采样层,玻璃药丸的透镜折射会把自家图标折出重影
                modifier = pageGestures
                    .then(
                        if (glassNav) Modifier.layerBackdrop(backdrop) else Modifier
                    )
                    // 主题底色垫在 NavHost 之下:转场期间(特别是打开查看器、目标页首帧
                    // 尚未组合的 ~390ms)NavHost 会露空,默认透出系统黑底——这正是用户
                    // 反馈的"打开照片不明黑框"(逐帧实测全屏亮度 0.2/std 4.7)。
                    // 垫上主题色后,露空阶段呈现与网格同色系的底色,观感连续。
                    .background(MaterialTheme.colorScheme.background)
                    .padding(
                    // 顶栏各自处理 statusBarsPadding:各 Tab 的毛玻璃顶栏延伸到屏幕最顶端,
                    // 消除状态栏纯白与顶栏毛玻璃之间的色彩断层
                    top = 0.dp,
                    // 玻璃模式:内容延伸到栏底之下,底部留白交给各页 contentPadding
                    bottom = if (glassNav) 0.dp else padding.calculateBottomPadding(),
                ),
            ) {
                composable("tab/photos") {
                    PhotosScreen(
                        onOpenViewer = onOpenViewer,
                        onOpenSettings = onOpenSettings,
                        viewModel = viewModel,
                        extraBottomPadding = extraBottom,
                        defaultLayout = defaultLayout,
                        gridPlacement = gridPlacement,
                        onLadderChanged = onLadderChanged,
                        backdrop = backdrop,
                        titleBlur = titleBlur,
                        springCascade = springCascade,
                        // 滚动上报 → 底栏滚动降级(跳过 lens,P5)
                        onScrollingChange = { photoGridScrolling = it },
                        scrollTop = scrollTop,
                    )
                }
                composable("tab/albums") {
                    CollectionsScreen(
                        onOpenAlbum = onOpenAlbum,
                        onOpenFavorites = onOpenFavorites,
                        viewModel = viewModel,
                        extraBottomPadding = extraBottom,
                        showCovers = showAlbumCovers,
                        animSpeed = animSpeed,
                    )
                }
                composable("tab/search") {
                    SearchScreen(
                        onOpenViewer = onOpenViewer,
                        extraBottomPadding = extraBottom,
                    )
                }
            }
        }

        if (glassNav) {
            // 底栏复刻(Lyrico/Ella 参考实现):悬浮胶囊 + 跟手拖拽指示器 +
            // 图标折射(combined backdrop)。多选操作行 = 无选中态(指示器隐藏),
            // 点击直接触发动作;旧方案(握姿吸附 morph)整体下线,组件保留可回滚。
            val barTabs = if (selectionMode) glassSelectionTabs else glassTabs
            val selectedIndex = if (selectionMode) {
                null
            } else {
                barTabs.indexOfFirst { it.route == (currentRoute ?: "tab/photos") }.takeIf { it >= 0 }
            }
            AdaptiveBottomBar(
                tabs = barTabs,
                selectedIndex = selectedIndex,
                onSelect = { index ->
                    val route = barTabs.getOrNull(index)?.route ?: return@AdaptiveBottomBar
                    if (route.startsWith("act/")) {
                        runSelectionAction(route)
                    } else {
                        navigate(TABS.firstOrNull { it.route == route } ?: return@AdaptiveBottomBar)
                    }
                },
                grip = if (selectionMode) BarGrip.CENTER else grip,
                backdrop = backdrop,
                glass = NavigationGlass(
                    MaterialTheme.colorScheme,
                    liquid = barStyle == BottomBarPrefs.STYLE_LIQUID,
                    tweaks = tweaks,
                ),
                scrolling = photoGridScrolling,
                showScrollTop = scrollTop.visible,
                onScrollTop = { scrollTop.scrollToTop() },
            )
        }
    }
}

/** tab 顺序索引方向:相册(0) → 照片(1) → 搜索(2)。
 *  返回 +1 = 向左推进(显示右侧 tab),-1 = 向右退回;用于转场方向判定。 */
private fun tabDir(initialRoute: String?, targetRoute: String?): Int {
    val order = listOf("tab/albums", "tab/photos", "tab/search")
    val i = order.indexOf(initialRoute)
    val t = order.indexOf(targetRoute)
    if (i < 0 || t < 0) return 1
    return if (t > i) 1 else -1
}
