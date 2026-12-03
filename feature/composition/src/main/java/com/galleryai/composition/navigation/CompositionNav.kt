package com.galleryai.composition.navigation

import android.net.Uri
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.galleryai.composition.ui.analyze.AnalyzeScreen
import com.galleryai.composition.ui.crop.CropScreen
import com.galleryai.composition.ui.result.ResultScreen

/**
 * 构图模块对宿主暴露的路由。
 * 宿主只需要 navigate 到 [analyze] 对应的路由,模块内部的
 * 分析 → 裁剪 → 结果跳转全部由本图自治管理。
 */
object CompositionRoutes {
    const val ANALYZE_PATTERN = "composition/analyze/{imageUri}"
    const val CROP_PATTERN =
        "composition/crop/{imageUri}/{cropLeft}/{cropTop}/{cropRight}/{cropBottom}/{subjectX}/{subjectY}/{rotation}?lut={lutId}"
    const val RESULT_PATTERN = "composition/result/{originalUri}/{croppedUri}"

    /** 宿主跳转构图分析页。 */
    fun analyze(imageUri: String) = "composition/analyze/${Uri.encode(imageUri)}"
}

/**
 * 把构图模块的三条路由挂到宿主导航图上。
 *
 * [buildSavedRoute]:可选。保存成功后宿主可用它把"裁剪结果"换成交付新图的
 * 任意目的地(如查看器路由),模块负责在跳转时清掉 analyze/result 两级栈;
 * 不传则保存后简单返回上一页。
 */
fun NavGraphBuilder.compositionGraph(
    navController: NavController,
    buildSavedRoute: ((Uri) -> String)? = null,
) {
    composable(
        route = CompositionRoutes.ANALYZE_PATTERN,
        arguments = listOf(navArgument("imageUri") { type = NavType.StringType })
    ) { entry ->
        val uriStr = entry.arguments?.getString("imageUri") ?: return@composable
        val uri = Uri.parse(Uri.decode(uriStr))
        AnalyzeScreen(
            imageUri = uri,
            onNavigateBack = { navController.popBackStack() },
            onCropSelected = { l, t, r, b, sx, sy, rot, lutId ->
                navController.navigate(cropRoute(uriStr, l, t, r, b, sx, sy, rot, lutId))
            },
            onManualCrop = {
                navController.navigate(cropRoute(uriStr, 0f, 0f, 1f, 1f))
            }
        )
    }

    composable(
        route = CompositionRoutes.CROP_PATTERN,
        arguments = listOf(
            navArgument("imageUri") { type = NavType.StringType },
            navArgument("cropLeft") { type = NavType.FloatType },
            navArgument("cropTop") { type = NavType.FloatType },
            navArgument("cropRight") { type = NavType.FloatType },
            navArgument("cropBottom") { type = NavType.FloatType },
            navArgument("subjectX") { type = NavType.FloatType },
            navArgument("subjectY") { type = NavType.FloatType },
            navArgument("rotation") { type = NavType.FloatType },
            navArgument("lutId") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
        )
    ) { entry ->
        val args = entry.arguments!!
        val uriStr = args.getString("imageUri") ?: return@composable
        val uri = Uri.parse(Uri.decode(uriStr))
        val initRect = floatArrayOf(
            args.getFloat("cropLeft"),
            args.getFloat("cropTop"),
            args.getFloat("cropRight"),
            args.getFloat("cropBottom"),
        )
        CropScreen(
            imageUri = uri,
            initialCrop = initRect,
            subjectX = args.getFloat("subjectX", 0.5f),
            subjectY = args.getFloat("subjectY", 0.5f),
            initialRotation = args.getFloat("rotation", 0f),
            initialLutId = args.getString("lutId"),
            onNavigateBack = { navController.popBackStack() },
            onCropped = { originalUri, croppedUri ->
                navController.navigate(
                    resultRoute(originalUri.toString(), croppedUri.toString())
                ) {
                    popUpTo(CompositionRoutes.ANALYZE_PATTERN)
                }
            }
        )
    }

    composable(
        route = CompositionRoutes.RESULT_PATTERN,
        arguments = listOf(
            navArgument("originalUri") { type = NavType.StringType },
            navArgument("croppedUri") { type = NavType.StringType },
        )
    ) { entry ->
        val args = entry.arguments!!
        val originalUri = Uri.parse(Uri.decode(args.getString("originalUri") ?: return@composable))
        val croppedUri = Uri.parse(Uri.decode(args.getString("croppedUri") ?: return@composable))
        ResultScreen(
            originalUri = originalUri,
            croppedUri = croppedUri,
            onNavigateBack = { navController.popBackStack() },
            onDone = {
                val route = buildSavedRoute?.invoke(croppedUri)
                if (route != null) {
                    // 跳到新图目的地,同时清掉 analyze/result 两级过程栈
                    navController.navigate(route) {
                        popUpTo(CompositionRoutes.ANALYZE_PATTERN) { inclusive = true }
                    }
                } else {
                    navController.popBackStack()
                }
            }
        )
    }
}

private fun cropRoute(
    uri: String,
    l: Float, t: Float, r: Float, b: Float,
    subjectX: Float = 0.5f, subjectY: Float = 0.5f,
    rotation: Float = 0f,
    lutId: String? = null,
): String {
    val base = "composition/crop/${Uri.encode(uri)}/$l/$t/$r/$b/$subjectX/$subjectY/$rotation"
    return if (!lutId.isNullOrBlank()) "$base?lut=${Uri.encode(lutId)}" else base
}

private fun resultRoute(originalUri: String, croppedUri: String) =
    "composition/result/${Uri.encode(originalUri)}/${Uri.encode(croppedUri)}"
