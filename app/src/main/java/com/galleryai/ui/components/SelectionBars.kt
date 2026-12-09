package com.galleryai.ui.components

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galleryai.data.MediaStoreScanner.MediaItem
import com.galleryai.ui.theme.AppleTheme
import com.kyant.shapes.Capsule

/** 多选模式顶栏(Apple Photos 风格): 磨砂顶栏 + 已选计数 + 全选胶囊 + 完成/取消 */
@Composable
fun SelectionTopBar(count: Int, onCancel: () -> Unit, onSelectAll: () -> Unit) {
    val apple = AppleTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(apple.glassTint.copy(alpha = 0.94f)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(54.dp)
                .padding(horizontal = 12.dp),
        ) {
            AppleGlassCircleButton(onClick = onCancel, visualSize = 36.dp) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "取消选择",
                    tint = apple.label,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = "已选 $count 项",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = apple.label,
                style = TextStyle(fontFeatureSettings = "tnum"),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 10.dp),
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(Capsule())
                    .background(apple.blue.copy(alpha = 0.14f))
                    .border(0.5.dp, apple.blue.copy(alpha = 0.28f), Capsule())
                    .clickable(onClick = onSelectAll)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Text(
                    text = "全选",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = apple.blue,
                )
            }
        }
        HorizontalDivider(
            thickness = 0.5.dp,
            color = apple.separator.copy(alpha = 0.25f),
        )
    }
}

/**
 * 多选操作行:分享 / 收藏 / 删除。
 * 不带容器背景——由宿主(标准底栏槽位 / 悬浮玻璃底栏)自己提供外观,
 * 两处复用同一份内容与行为。
 */
@Composable
fun SelectionActionsRow(
    onShare: () -> Unit,
    onFavorite: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly,
        modifier = modifier,
    ) {
        SelectionAction(Icons.Filled.Share, "分享") { onShare() }
        SelectionAction(Icons.Filled.Favorite, "收藏") { onFavorite() }
        SelectionAction(Icons.Filled.Delete, "删除", tint = MaterialTheme.colorScheme.error) {
            onDelete()
        }
    }
}

@Composable
private fun SelectionAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = onClick) {
            Icon(icon, contentDescription = label, tint = tint)
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = tint)
    }
}

/** 批量分享(ACTION_SEND_MULTIPLE),ClipData 确保跨应用读授权 */
fun shareUris(context: Context, items: List<MediaItem>, label: String) {
    if (items.isEmpty()) return
    val uris = items.map { it.uri }
    val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        type = "*/*"
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        clipData = ClipData.newRawUri(uris.first().toString(), uris.first()).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, label))
}
