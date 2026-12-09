package com.galleryai.ui

import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.galleryai.composition.ui.icons.MiHeart
import com.galleryai.composition.ui.icons.MiShare
import com.galleryai.composition.ui.icons.MiTrash
import com.galleryai.composition.ui.icons.miAlbums
import com.galleryai.composition.ui.icons.miPhotos
import com.galleryai.composition.ui.icons.miSearch
import com.galleryai.ui.albums.CollectionsScreen
import com.galleryai.ui.components.AdaptiveBottomBar
import com.galleryai.ui.components.BarGrip
import com.galleryai.ui.components.GlassTab
import com.galleryai.ui.components.NavigationGlass
import com.galleryai.ui.components.SelectionActionsRow
import com.galleryai.ui.components.shareUris
import com.galleryai.ui.photos.PhotosScreen
import com.galleryai.ui.photos.ScrollTopControl
import com.galleryai.ui.search.SearchScreen
import com.galleryai.ui.settings.BottomBarPrefs
import com.galleryai.ui.theme.MotionSpec
import com.galleryai.viewmodel.LibraryViewModel
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.NavigationBarItem

private data class Tab(
    val route: String,
    val label: String,
    val icon: (selected: Boolean) -> ImageVector,
)

private val TABS = listOf(
    Tab("tab/albums", "相册") { miAlbums(it) },
    Tab("tab/photos", "照片") { miPhotos(it) },
    Tab("tab/search", "搜索") { miSearch(it) },
)

/**
 * 主界面：Scaffold + 横向跟手三页签（0=相册 / 1=照片 / 2=搜索）。
 *
 * 使用 [HorizontalPager]（beyondViewportPageCount = 1）替代原先手动 150dp 阈值 +
 * NavHost popUpTo 切换：
 * - 手指横向划动时页面 1:1 实时跟手移动，25% 位置阈值 + 速度自动吸附，方向永不反转；
 * - 三栏常驻组合树，切页与滑回零重建闪烁；
 * - 与底部双岛悬浮玻璃底栏实时同步，离开搜索页自动收起键盘。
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
    adaptiveGrip: Boolean = false,
    bottomFadeBlur: Boolean = true,
    onLadderChanged: (Int) -> Unit = {},
    showAlbumCovers: Boolean = true,
    defaultLayout: Int = 1,
    gridPlacement: Boolean = true,
    titleBlur: Boolean = true,
    springCascade: Boolean = false,
    animSpeed: Float = 1f,
    animEnabled: Boolean = true,
) {
    val activity = LocalContext.current as ComponentActivity
    val viewModel: LibraryViewModel = hiltViewModel(activity)
    val pagerState = rememberPagerState(initialPage = 1) { TABS.size }
    val currentRoute = TABS[pagerState.currentPage].route
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    var photoGridScrolling by remember { mutableStateOf(false) }

    val media by viewModel.media.collectAsState()
    val selectionMode = viewModel.selectionMode
    val selectedItems = remember(media, viewModel.selection) {
        media.filter { it.uri.toString() in viewModel.selection }
    }
    val context = activity
    var trashLaunching by remember { mutableStateOf(false) }
    val batchTrashLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        trashLaunching = false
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
        val targetIndex = TABS.indexOfFirst { it.route == tab.route }
        if (targetIndex < 0 || targetIndex == pagerState.currentPage) return
        scope.launch {
            if (animEnabled) {
                pagerState.animateScrollToPage(
                    page = targetIndex,
                    animationSpec = MotionSpec.page(animSpeed),
                )
            } else {
                pagerState.scrollToPage(targetIndex)
            }
        }
    }

    val scrollTop = remember { ScrollTopControl() }

    // 页签切换联动：离开照片页重置滚动降级/回顶状态；离开搜索页自动收起输入法键盘
    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage != 1) {
            photoGridScrolling = false
            scrollTop.visible = false
        }
        if (pagerState.currentPage != 2) {
            focusManager.clearFocus()
        }
    }

    // 在相册页或搜索页按系统返回键，平滑回到「照片」主页
    BackHandler(enabled = !selectionMode && pagerState.currentPage != 1) {
        navigate(TABS[1])
    }

    val backdrop = rememberLayerBackdrop()
    var gripOrdinal by rememberSaveable { mutableIntStateOf(BarGrip.CENTER.ordinal) }
    val grip = BarGrip.values().getOrElse(gripOrdinal) { BarGrip.CENTER }
    LaunchedEffect(adaptiveGrip) {
        if (!adaptiveGrip) gripOrdinal = BarGrip.CENTER.ordinal
    }
    val extraBottom = if (glassNav) 80.dp else 0.dp

    val primary = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val errorColor = MaterialTheme.colorScheme.error
    val glassMainTabs = remember(primary, onSurface) {
        listOf(
            GlassTab("tab/albums", "相册") { selected ->
                Icon(
                    miAlbums(selected),
                    contentDescription = "相册",
                    modifier = Modifier.size(20.dp),
                    tint = if (selected) onSurface else onSurface.copy(alpha = 0.60f),
                )
            },
            GlassTab("tab/photos", "照片") { selected ->
                Icon(
                    miPhotos(selected),
                    contentDescription = "照片",
                    modifier = Modifier.size(20.dp),
                    tint = if (selected) onSurface else onSurface.copy(alpha = 0.60f),
                )
            },
        )
    }
    val glassSearchTab = remember(primary, onSurface) {
        GlassTab("tab/search", "搜索") { selected ->
            Icon(
                miSearch(selected),
                contentDescription = "搜索",
                modifier = Modifier.size(22.dp),
                tint = if (selected) onSurface else onSurface.copy(alpha = 0.68f),
            )
        }
    }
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
        bottomBar = {
            if (!glassNav) {
                AnimatedContent(
                    targetState = selectionMode,
                    transitionSpec = {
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
        val gripObserver = Modifier.then(
            if (glassNav && adaptiveGrip && !selectionMode) {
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
                                        it.positionChangeIgnoreConsumed().getDistance().toDouble()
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
            } else Modifier
        )

        Box(Modifier.fillMaxSize()) {
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                userScrollEnabled = !selectionMode,
                flingBehavior = PagerDefaults.flingBehavior(
                    state = pagerState,
                    pagerSnapDistance = PagerSnapDistance.atMost(1),
                    snapPositionalThreshold = 0.25f,
                    snapAnimationSpec = spring(dampingRatio = 0.90f, stiffness = 480f),
                ),
                key = { TABS[it].route },
                modifier = Modifier
                    .fillMaxSize()
                    .then(gripObserver)
                    .then(if (glassNav) Modifier.layerBackdrop(backdrop) else Modifier)
                    .background(MaterialTheme.colorScheme.background)
                    .padding(
                        top = 0.dp,
                        bottom = if (glassNav) 0.dp else padding.calculateBottomPadding(),
                    ),
            ) { page ->
                when (page) {
                    0 -> CollectionsScreen(
                        onOpenAlbum = onOpenAlbum,
                        onOpenFavorites = onOpenFavorites,
                        viewModel = viewModel,
                        extraBottomPadding = extraBottom,
                        showCovers = showAlbumCovers,
                        animSpeed = animSpeed,
                    )

                    1 -> PhotosScreen(
                        onOpenViewer = onOpenViewer,
                        onOpenSettings = onOpenSettings,
                        viewModel = viewModel,
                        extraBottomPadding = extraBottom,
                        defaultLayout = defaultLayout,
                        gridPlacement = gridPlacement,
                        onLadderChanged = onLadderChanged,
                        backdrop = backdrop,
                        titleBlur = titleBlur,
                        adaptiveGrip = adaptiveGrip,
                        bottomFade = bottomFadeBlur,
                        springCascade = springCascade,
                        onScrollingChange = { photoGridScrolling = it },
                        scrollTop = scrollTop,
                    )

                    else -> SearchScreen(
                        onOpenViewer = onOpenViewer,
                        extraBottomPadding = extraBottom,
                    )
                }
            }
        }

        if (glassNav) {
            val barTabs = if (selectionMode) glassSelectionTabs else glassMainTabs
            val selectedIndex = if (selectionMode) {
                null
            } else {
                barTabs.indexOfFirst { it.route == currentRoute }.takeIf { it >= 0 }
            }
            val detachedTab = if (selectionMode) null else glassSearchTab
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
                detachedTab = detachedTab,
                detachedSelected = !selectionMode && currentRoute == "tab/search",
                onSelectDetached = {
                    navigate(TABS.first { it.route == "tab/search" })
                },
                grip = if (selectionMode) BarGrip.CENTER else grip,
                backdrop = backdrop,
                glass = NavigationGlass(
                    MaterialTheme.colorScheme,
                    liquid = barStyle == BottomBarPrefs.STYLE_LIQUID,
                    tweaks = tweaks,
                ),
                scrolling = photoGridScrolling || pagerState.isScrollInProgress,
                showScrollTop = scrollTop.visible && currentRoute == "tab/photos",
                onScrollTop = { scrollTop.scrollToTop() },
            )
        }
    }
}
