package com.galleryai.ui

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.luminance
import androidx.core.view.WindowCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.galleryai.composition.navigation.CompositionRoutes
import com.galleryai.composition.navigation.compositionGraph
import com.galleryai.ui.albums.AlbumDetailScreen
import com.galleryai.ui.albums.FavoritesScreen
import com.galleryai.ui.animation.LocalNavAnimatedVisibilityScope
import com.galleryai.ui.animation.LocalSharedTransitionScope
import com.galleryai.ui.photos.PhotoViewerScreen
import com.galleryai.ui.settings.ReferencesScreen
import com.galleryai.ui.settings.SettingsScreen
import com.galleryai.ui.settings.SupportScreen
import com.galleryai.ui.theme.GalleryAiTheme
import com.galleryai.viewmodel.LibraryViewModel
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun AppNavHost() {
    val navController = rememberNavController()
    // miuix 主题控制器:跟随系统深浅色;设置页切模式时替换实例触发主题重组
    var themeMode by remember { mutableStateOf(top.yukonga.miuix.kmp.theme.ColorSchemeMode.System) }
    val themeController = remember(themeMode) { top.yukonga.miuix.kmp.theme.ThemeController(themeMode) }

    // 底栏样式:悬浮玻璃 / HyperOS 标准(设置页开关,提升到此处让主界面即时生效)
    val context = LocalContext.current
    // 先完成旧版设置迁移，再读取当前导航样式。
    remember { com.galleryai.ui.settings.BottomBarPrefs.restoreOriginalGlassOnce(context) }
    var glassNav by remember {
        mutableStateOf(com.galleryai.ui.settings.BottomBarPrefs.isGlass(context))
    }
    // 悬浮底栏自由设置:风格(模糊/液态玻璃)、参数、自适应握持
    var barStyle by remember {
        mutableStateOf(com.galleryai.ui.settings.BottomBarPrefs.style(context))
    }
    var barTweaks by remember {
        mutableStateOf(com.galleryai.ui.settings.BottomBarPrefs.tweaks(context))
    }
    var adaptiveGrip by remember {
        mutableStateOf(com.galleryai.ui.settings.BottomBarPrefs.adaptiveGrip(context))
    }
    // 照片页底部渐进模糊(独立开关;自适应握持开启时强制不可用)
    var bottomFade by remember {
        mutableStateOf(com.galleryai.ui.settings.BottomBarPrefs.bottomFade(context))
    }
    // 超动态显示(小米相册式 HDR/XDR):查看 Ultra HDR 照片时的窗口 HDR 模式开关
    var hdrXdr by remember {
        mutableStateOf(com.galleryai.ui.settings.BottomBarPrefs.hdrXdr(context))
    }
    // 相册页封面预览:关闭后相册卡片为简洁模式(纯色底 + 首字,不加载封面)
    var albumCovers by remember {
        mutableStateOf(com.galleryai.ui.settings.BottomBarPrefs.albumCovers(context))
    }
    // 照片主页默认布局挡位:0=拼贴 1=3列 2=4列(v4.7.0 起整体放大一档;
    // 列数真源 = com.galleryai.data.PHOTO_LAYOUT_COLUMNS,设置页可改)
    var defaultLayout by remember {
        mutableStateOf(com.galleryai.ui.settings.BottomBarPrefs.defaultLayout(context))
    }
    // 角标样式(vc181):RAW / U·RAW / LEICA 三级的框线、暗舱、色点。
    // 在这里读一次并存成 Compose 状态,网格里绝不能再读 prefs(每帧读盘会卡)。
    var badgeStyle by remember {
        mutableStateOf(com.galleryai.ui.settings.BadgePrefs.style(context))
    }
    // 动画偏好(设置页「动画」分组):总开关/速度倍率/下拉关闭/翻页景深/网格补位
    var animEnabled by remember {
        mutableStateOf(com.galleryai.ui.settings.AnimationPrefs.enabled(context))
    }
    var animSpeed by remember {
        mutableStateOf(com.galleryai.ui.settings.AnimationPrefs.speedScale(context))
    }
    var dragCloseEnabled by remember {
        mutableStateOf(com.galleryai.ui.settings.AnimationPrefs.dragClose(context))
    }
    var pageDepthEnabled by remember {
        mutableStateOf(com.galleryai.ui.settings.AnimationPrefs.pageDepth(context))
    }
    var gridPlacementEnabled by remember {
        mutableStateOf(com.galleryai.ui.settings.AnimationPrefs.gridPlacement(context))
    }
    var titleBlurEnabled by remember {
        mutableStateOf(com.galleryai.ui.settings.AnimationPrefs.titleBlur(context))
    }
    // 滚动入场交错(Spring Cascade),默认关:见 AnimationPrefs.springCascade
    var springCascadeEnabled by remember {
        mutableStateOf(com.galleryai.ui.settings.AnimationPrefs.springCascade(context))
    }

    // 共享元素动画容器:网格缩略图 ↔ 查看器大图(谷歌相册式开合)
    SharedTransitionLayout {
        CompositionLocalProvider(LocalSharedTransitionScope provides this) {
            MiuixTheme(controller = themeController) {
                GalleryAiTheme {
                    val view = LocalView.current
                    val window = (context as? ComponentActivity)?.window
                    val lightBars = MaterialTheme.colorScheme.background.luminance() >= 0.5f
                    LaunchedEffect(view, window, lightBars) {
                        window?.let {
                            WindowCompat.getInsetsController(it, view).apply {
                                isAppearanceLightStatusBars = lightBars
                                isAppearanceLightNavigationBars = lightBars
                            }
                        }
                    }
                    androidx.compose.foundation.layout.Box(
                        Modifier.fillMaxSize()
                    ) {
                        // 角标样式(vc181):网格与查看器都从这里读,不经参数下传 ——
                        // MediaThumbnail 已有 15 个入参,再加一个要一路改到 PhotosScreen。
                        CompositionLocalProvider(
                            com.galleryai.ui.settings.LocalBadgeStyle provides badgeStyle
                        ) {
                        NavHost(navController = navController, startDestination = "main") {
                        composable(
                            route = "main",
                            // 打开查看器时保持原地(共享元素飞行不重影);进入相册/收藏/设置时轻微左推+微缩营造景深感
                            exitTransition = {
                                val target = targetState.destination.route ?: ""
                                if (target.startsWith("viewer/")) {
                                    ExitTransition.None
                                } else if (animEnabled) {
                                    slideOutHorizontally(com.galleryai.ui.theme.MotionSpec.page(animSpeed)) { -(it * 0.22f).toInt() } +
                                        scaleOut(com.galleryai.ui.theme.MotionSpec.page(animSpeed), targetScale = 0.96f)
                                } else {
                                    ExitTransition.None
                                }
                            },
                            popEnterTransition = {
                                val from = initialState.destination.route ?: ""
                                if (from.startsWith("viewer/")) {
                                    EnterTransition.None
                                } else if (animEnabled) {
                                    slideInHorizontally(com.galleryai.ui.theme.MotionSpec.page(animSpeed)) { -(it * 0.22f).toInt() } +
                                        scaleIn(com.galleryai.ui.theme.MotionSpec.page(animSpeed), initialScale = 0.96f) +
                                        fadeIn(com.galleryai.ui.theme.MotionSpec.content())
                                } else {
                                    EnterTransition.None
                                }
                            },
                        ) {
                            CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) {
                                MainScreen(
                                    onOpenViewer = { uri, bucketId ->
                                        navController.navigate("viewer/${Uri.encode(uri)}/$bucketId")
                                    },
                                    onOpenAlbum = { bucketId, name ->
                                        navController.navigate("album/$bucketId/${Uri.encode(name)}")
                                    },
                                    onOpenFavorites = {
                                        navController.navigate("favorites")
                                    },
                                    onOpenSettings = {
                                        navController.navigate("settings")
                                    },
                                    glassNav = glassNav,
                                    barStyle = barStyle,
                                    tweaks = barTweaks,
                                    adaptiveGrip = adaptiveGrip,
                                    bottomFadeBlur = bottomFade,
                                    showAlbumCovers = albumCovers,
                                    defaultLayout = defaultLayout,
                                    gridPlacement = gridPlacementEnabled,
                                    onLadderChanged = { idx ->
                                        // 照片页双指切挡持久化:与设置页 onDefaultLayoutChanged 同源
                                        com.galleryai.ui.settings.BottomBarPrefs.setDefaultLayout(context, idx)
                                        defaultLayout = idx
                                    },
                                    titleBlur = titleBlurEnabled,
                                    springCascade = springCascadeEnabled,
                                    animSpeed = animSpeed,
                                    animEnabled = animEnabled,
                                )
                            }
                        }

                        composable(
                            route = "viewer/{itemUri}/{bucketId}",
                            arguments = listOf(
                                navArgument("itemUri") { type = NavType.StringType },
                                navArgument("bucketId") { type = NavType.LongType },
                            ),
                            // enter 必须为 None:打开时白幕渐入/chrome 延迟淡入由
                            // PhotoViewerScreen 内部 Animatable 驱动,整页 fadeIn 会在
                            // 非 overlay 路径牵连飞行元素半透明(重影)。
                            // popExit = fadeOut(与关闭飞行 210ms 对齐):白幕与 chrome
                            // 随页面渐隐、下层照片流渐显(不再瞬现),与照片飞回同步;
                            // 飞行照片画在 SharedTransitionOverlay 最高层,不受页面
                            // alpha 牵连(overlay 只在 v3.7.3 恢复后成立)。
                            enterTransition = { EnterTransition.None },
                            popExitTransition = {
                                if (animEnabled) fadeOut(tween((210 * animSpeed).toInt()))
                                else ExitTransition.None
                            },
                        ) { entry ->
                            val uriStr = entry.arguments?.getString("itemUri") ?: ""
                            if (uriStr.isEmpty()) return@composable
                            CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) {
                                // main 路由 exitTransition 已置为 None，下层画面全程维持可见，
                                // 交由 PhotoViewerScreen 内部 bgAlpha 与 sharedBounds 同步渐变揭示，
                                // 避免第 0 帧直接压上不透明白底造成白屏闪烁。
                                androidx.compose.foundation.layout.Box(
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                PhotoViewerScreen(
                                    itemId = Uri.decode(uriStr),
                                    bucketId = entry.arguments!!.getLong("bucketId", -1L),
                                    onClose = { navController.popBackStack() },
                                    onCompose = { uri ->
                                        navController.navigate(CompositionRoutes.analyze(uri.toString()))
                                    },
                                    hdrXdr = hdrXdr,
                                    animSpeed = animSpeed,
                                    animEnabled = animEnabled,
                                    dragCloseEnabled = dragCloseEnabled,
                                    pageDepth = pageDepthEnabled,
                                    viewModel = hiltMainActivityViewModel(),
                                )
                                }
                            }
                        }

                        composable(
                            route = "album/{bucketId}/{albumName}",
                            arguments = listOf(
                                navArgument("bucketId") { type = NavType.LongType },
                                navArgument("albumName") { type = NavType.StringType },
                            ),
                            // 向内打开照片查看器保持 None，确保网格缩略图共享元素无缝飞出
                            exitTransition = { ExitTransition.None },
                            popEnterTransition = { EnterTransition.None },
                            // Apple / HyperOS 空间右推转场：无文本拉伸畸变、无半途淡出断层，网格/列表入口一致顺滑
                            enterTransition = {
                                if (animEnabled) {
                                    slideInHorizontally(com.galleryai.ui.theme.MotionSpec.page(animSpeed)) { it }
                                } else EnterTransition.None
                            },
                            popExitTransition = {
                                if (animEnabled) {
                                    slideOutHorizontally(com.galleryai.ui.theme.MotionSpec.page(animSpeed)) { it }
                                } else ExitTransition.None
                            },
                        ) { entry ->
                            val args = entry.arguments!!
                            CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) {
                                AlbumDetailScreen(
                                    bucketId = args.getLong("bucketId"),
                                    albumName = Uri.decode(args.getString("albumName") ?: "相册"),
                                    onBack = { navController.popBackStack() },
                                    onOpenViewer = { uri, bucketId ->
                                        navController.navigate("viewer/${Uri.encode(uri)}/$bucketId")
                                    },
                                    animSpeed = animSpeed,
                                    gridPlacement = gridPlacementEnabled,
                                    viewModel = hiltMainActivityViewModel(),
                                )
                            }
                        }

                        composable(
                            route = "favorites",
                            exitTransition = { ExitTransition.None },
                            popEnterTransition = { EnterTransition.None },
                            enterTransition = {
                                if (animEnabled) {
                                    slideInHorizontally(com.galleryai.ui.theme.MotionSpec.page(animSpeed)) { it }
                                } else EnterTransition.None
                            },
                            popExitTransition = {
                                if (animEnabled) {
                                    slideOutHorizontally(com.galleryai.ui.theme.MotionSpec.page(animSpeed)) { it }
                                } else ExitTransition.None
                            },
                        ) {
                            CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) {
                                FavoritesScreen(
                                    onBack = { navController.popBackStack() },
                                    onOpenViewer = { uri, bucketId ->
                                        navController.navigate("viewer/${Uri.encode(uri)}/$bucketId")
                                    },
                                    animSpeed = animSpeed,
                                    gridPlacement = gridPlacementEnabled,
                                    viewModel = hiltMainActivityViewModel(),
                                )
                            }
                        }

                        composable(
                            route = "settings",
                            // MIUI 式页面推进:从右滑入,与内容同步(避免"文字先出背景后到")
                            enterTransition = {
                                androidx.compose.animation.slideInHorizontally(tween(280)) { it } + fadeIn(tween(280))
                            },
                            popExitTransition = {
                                androidx.compose.animation.slideOutHorizontally(tween(280)) { it } + fadeOut(tween(280))
                            },
                        ) {
                            val libraryVm = hiltMainActivityViewModel()
                            SettingsScreen(
                                currentMode = themeMode,
                                onModeChanged = { themeMode = it },
                                onRescan = { libraryVm.refresh() },
                                glassNav = glassNav,
                                onGlassNavChanged = {
                                    com.galleryai.ui.settings.BottomBarPrefs.setGlass(context, it)
                                    glassNav = it
                                },
                                barStyle = barStyle,
                                onBarStyleChanged = {
                                    com.galleryai.ui.settings.BottomBarPrefs.setStyle(context, it)
                                    barStyle = it
                                },
                                adaptiveGrip = adaptiveGrip,
                                onAdaptiveGripChanged = {
                                    com.galleryai.ui.settings.BottomBarPrefs.setAdaptiveGrip(context, it)
                                    adaptiveGrip = it
                                },
                                bottomFade = bottomFade,
                                onBottomFadeChanged = {
                                    com.galleryai.ui.settings.BottomBarPrefs.setBottomFade(context, it)
                                    bottomFade = it
                                },
                                hdrXdr = hdrXdr,
                                onHdrXdrChanged = {
                                    com.galleryai.ui.settings.BottomBarPrefs.setHdrXdr(context, it)
                                    hdrXdr = it
                                },
                                albumCovers = albumCovers,
                                onAlbumCoversChanged = {
                                    com.galleryai.ui.settings.BottomBarPrefs.setAlbumCovers(context, it)
                                    albumCovers = it
                                },
                                defaultLayout = defaultLayout,
                                onDefaultLayoutChanged = {
                                    com.galleryai.ui.settings.BottomBarPrefs.setDefaultLayout(context, it)
                                    defaultLayout = it
                                },
                                onOpenAnimationSettings = {
                                    navController.navigate("settings/animation")
                                },
                                onOpenLutLibrary = {
                                    navController.navigate("settings/luts")
                                },
                                onOpenDcpLibrary = { navController.navigate("settings/dcp") },
                                onOpenGlassSettings = {
                                    navController.navigate("settings/glass")
                                },
                                onOpenBadgeSettings = {
                                    navController.navigate("settings/badge")
                                },
                                onOpenSupport = { navController.navigate("settings/support") },
                                onOpenReferences = { navController.navigate("settings/references") },
                                onBack = { navController.popBackStack() },
                            )
                        }

                        composable("settings/support") {
                            SupportScreen(onBack = { navController.popBackStack() })
                        }

                        composable("settings/references") {
                            ReferencesScreen(onBack = { navController.popBackStack() })
                        }

                        composable(
                            route = "settings/glass",
                            // 与设置页同款推进转场(随速度倍率)
                            enterTransition = {
                                if (animEnabled) {
                                    androidx.compose.animation.slideInHorizontally(
                                        com.galleryai.ui.theme.MotionSpec.page(animSpeed)
                                    ) { it } + fadeIn(com.galleryai.ui.theme.MotionSpec.page(animSpeed))
                                } else EnterTransition.None
                            },
                            popExitTransition = {
                                if (animEnabled) {
                                    androidx.compose.animation.slideOutHorizontally(
                                        com.galleryai.ui.theme.MotionSpec.page(animSpeed)
                                    ) { it } + fadeOut(com.galleryai.ui.theme.MotionSpec.page(animSpeed))
                                } else ExitTransition.None
                            },
                        ) {
                            com.galleryai.ui.settings.GlassSettingsScreen(
                                barStyle = barStyle,
                                barTweaks = barTweaks,
                                onBarTweaksChanged = {
                                    com.galleryai.ui.settings.BottomBarPrefs.setTweaks(context, it)
                                    barTweaks = it
                                },
                                onBack = { navController.popBackStack() },
                            )
                        }

                        composable(
                            route = "settings/animation",
                            // 与设置页同款推进转场(随速度倍率)
                            enterTransition = {
                                if (animEnabled) {
                                    androidx.compose.animation.slideInHorizontally(
                                        com.galleryai.ui.theme.MotionSpec.page(animSpeed)
                                    ) { it } + fadeIn(com.galleryai.ui.theme.MotionSpec.page(animSpeed))
                                } else EnterTransition.None
                            },
                            popExitTransition = {
                                if (animEnabled) {
                                    androidx.compose.animation.slideOutHorizontally(
                                        com.galleryai.ui.theme.MotionSpec.page(animSpeed)
                                    ) { it } + fadeOut(com.galleryai.ui.theme.MotionSpec.page(animSpeed))
                                } else ExitTransition.None
                            },
                        ) {
                            com.galleryai.ui.settings.AnimationSettingsScreen(
                                animEnabled = animEnabled,
                                onAnimEnabledChanged = {
                                    com.galleryai.ui.settings.AnimationPrefs.setEnabled(context, it)
                                    animEnabled = it
                                },
                                animSpeed = animSpeed,
                                onAnimSpeedChanged = {
                                    com.galleryai.ui.settings.AnimationPrefs.setSpeedScale(context, it)
                                    animSpeed = it
                                },
                                dragCloseEnabled = dragCloseEnabled,
                                onDragCloseChanged = {
                                    com.galleryai.ui.settings.AnimationPrefs.setDragClose(context, it)
                                    dragCloseEnabled = it
                                },
                                pageDepthEnabled = pageDepthEnabled,
                                onPageDepthChanged = {
                                    com.galleryai.ui.settings.AnimationPrefs.setPageDepth(context, it)
                                    pageDepthEnabled = it
                                },
                                titleBlurEnabled = titleBlurEnabled,
                                onTitleBlurChanged = {
                                    com.galleryai.ui.settings.AnimationPrefs.setTitleBlur(context, it)
                                    titleBlurEnabled = it
                                },
                                gridPlacementEnabled = gridPlacementEnabled,
                                onGridPlacementChanged = {
                                    com.galleryai.ui.settings.AnimationPrefs.setGridPlacement(context, it)
                                    gridPlacementEnabled = it
                                },
                                springCascadeEnabled = springCascadeEnabled,
                                onSpringCascadeChanged = {
                                    com.galleryai.ui.settings.AnimationPrefs.setSpringCascade(context, it)
                                    springCascadeEnabled = it
                                },
                                onBack = { navController.popBackStack() },
                            )
                        }

                        composable(
                            route = "settings/luts",
                            // 与设置页同款推进转场(随速度倍率)
                            enterTransition = {
                                if (animEnabled) {
                                    androidx.compose.animation.slideInHorizontally(
                                        com.galleryai.ui.theme.MotionSpec.page(animSpeed)
                                    ) { it } + fadeIn(com.galleryai.ui.theme.MotionSpec.page(animSpeed))
                                } else EnterTransition.None
                            },
                            popExitTransition = {
                                if (animEnabled) {
                                    androidx.compose.animation.slideOutHorizontally(
                                        com.galleryai.ui.theme.MotionSpec.page(animSpeed)
                                    ) { it } + fadeOut(com.galleryai.ui.theme.MotionSpec.page(animSpeed))
                                } else ExitTransition.None
                            },
                        ) {
                            com.galleryai.ui.settings.LutLibraryScreen(
                                onBack = { navController.popBackStack() },
                            )
                        }

                        composable("settings/dcp") {
                            com.galleryai.film.FilmDcpLibraryScreen(
                                onBack = { navController.popBackStack() },
                            )
                        }

                        // 角标样式(2026-11-08 vc181):二级页,实时生效
                        composable(
                            route = "settings/badge",
                            enterTransition = {
                                if (animEnabled) {
                                    androidx.compose.animation.slideInHorizontally(
                                        com.galleryai.ui.theme.MotionSpec.page(animSpeed)
                                    ) { it } + fadeIn(com.galleryai.ui.theme.MotionSpec.page(animSpeed))
                                } else EnterTransition.None
                            },
                            popExitTransition = {
                                if (animEnabled) {
                                    androidx.compose.animation.slideOutHorizontally(
                                        com.galleryai.ui.theme.MotionSpec.page(animSpeed)
                                    ) { it } + fadeOut(com.galleryai.ui.theme.MotionSpec.page(animSpeed))
                                } else ExitTransition.None
                            },
                        ) {
                            com.galleryai.ui.settings.BadgeSettingsScreen(
                                style = badgeStyle,
                                onStyleChanged = {
                                    com.galleryai.ui.settings.BadgePrefs.save(context, it)
                                    badgeStyle = it
                                },
                                onBack = { navController.popBackStack() },
                            )
                        }

                        compositionGraph(
                            navController,
                            // 构图保存完成后自动跳到新图的查看器(bucketId -1 = 全部媒体)
                            buildSavedRoute = { savedUri ->
                                "viewer/${Uri.encode(savedUri.toString())}/-1"
                            },
                        )
                    }
                    // miuix 弹窗宿主(必须手动挂载):OverlayDialog/Popup 是"注册制"
                    // ——DialogLayout 把状态加进 LocalDialogStates,真正渲染它们的是
                    // MiuixPopupHost(官方默认托管在 miuix Scaffold 内)。玻璃底栏
                    // 改造移除 miuix Scaffold 后弹窗注册了却无人渲染,删除确认/
                    // 详细信息/批量确认全部静默失效(用户反馈"删除键没有作用")。
                    top.yukonga.miuix.kmp.utils.MiuixPopupUtils.MiuixPopupHost()
                        } // CompositionLocalProvider(LocalBadgeStyle)
                    }
                }
            }
        }
    }
}

/** activity 作用域的 LibraryViewModel:照片流/相册/查看器共享同一个实例。 */
@Composable
private fun hiltMainActivityViewModel(): LibraryViewModel {
    val activity = LocalContext.current as ComponentActivity
    return hiltViewModel(activity)
}
