package com.galleryai.ui.photos

import android.Manifest
import androidx.compose.runtime.Composable
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.PermissionStatus
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberMultiplePermissionsState

/**
 * 相册读权限封装(minSdk 34,只走媒体细粒度权限):
 * - READ_MEDIA_IMAGES + READ_MEDIA_VIDEO
 * - READ_MEDIA_VISUAL_USER_SELECTED(Android 14 部分访问)
 *
 * [permanentlyDenied] 为 true 时(全部被拒且不再弹窗),UI 应提供
 * "去系统设置"入口而不是反复 launchPermissionRequest。
 * 注意:首次未询问过时 also false(与永久拒无法区分),UI 层用
 * "至少点过一次授权"来消除误判。
 */
class MediaPermissionGate(
    val hasAccess: Boolean,
    val partialOnly: Boolean,
    val permanentlyDenied: Boolean,
    val requestFullAccess: () -> Unit,
)

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun rememberMediaPermissionGate(): MediaPermissionGate {
    val mediaPerms = rememberMultiplePermissionsState(
        listOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        )
    )
    val fullGranted = mediaPerms.permissions.all { it.status.isGranted }
    // Android 14 部分访问:整体权限被拒但用户选择了部分照片
    val partialGranted = mediaPerms.permissions.any {
        it.permission == Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED &&
            it.status.isGranted
    }
    // 永久拒绝:存在被拒权限,且所有被拒权限都不再弹 rationale
    val revoked = mediaPerms.permissions.filter { !it.status.isGranted }
    val permanentlyDenied = revoked.isNotEmpty() && revoked.all {
        (it.status as? PermissionStatus.Denied)?.shouldShowRationale == false
    }
    return MediaPermissionGate(
        hasAccess = fullGranted || partialGranted,
        partialOnly = !fullGranted && partialGranted,
        permanentlyDenied = permanentlyDenied,
        requestFullAccess = { mediaPerms.launchMultiplePermissionRequest() },
    )
}
