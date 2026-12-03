package com.galleryai.ui.settings

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.galleryai.R
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class SupportMethod(val title: String, @param:DrawableRes val code: Int) {
    ALIPAY("支付宝", R.drawable.galleryai_support_alipay),
    WECHAT("微信支付", R.drawable.galleryai_support_wechat),
}

@Composable
internal fun SupportScreen(onBack: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    var method by rememberSaveable { mutableStateOf(SupportMethod.ALIPAY) }

    Column(Modifier.fillMaxSize().background(palette.surface)) {
        TopAppBar(
            title = "捐赠",
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回",
                        tint = MiuixTheme.colorScheme.onSurface)
                }
            },
        )
        Column(
            modifier = Modifier.fillMaxWidth().weight(1f).navigationBarsPadding()
                .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 400.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("感谢您的支持！", style = typography.headlineSmall, color = palette.onSurface)
                    Text(
                        "捐赠完全自愿，你的支持会帮助我继续维护 GalleryAI。所有用户享有同样的功能和更新。",
                        style = typography.bodyMedium,
                        color = palette.onSurfaceVariant,
                    )
                }
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SupportMethod.entries.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = method == option,
                            onClick = { method = option },
                            shape = SegmentedButtonDefaults.itemShape(index, SupportMethod.entries.size),
                        ) { Text(option.title) }
                    }
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        modifier = Modifier.widthIn(max = 280.dp).fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = Color.White,
                        border = BorderStroke(1.dp, palette.outlineVariant),
                    ) {
                        Image(
                            painter = painterResource(method.code),
                            contentDescription = "${method.title}收款二维码",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().padding(12.dp).aspectRatio(1f),
                        )
                    }
                    val scanApp = if (method == SupportMethod.WECHAT) "微信" else method.title
                    Text("打开${scanApp}扫一扫", style = typography.bodyMedium, color = palette.onSurfaceVariant)
                }
            }
        }
    }
}
