package com.galleryai.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.galleryai.film.FilmProject
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ReferencesScreen(onBack: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    val links = LocalUriHandler.current
    Column(Modifier.fillMaxSize().background(palette.surface)) {
        TopAppBar(
            title = "引用",
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = MiuixTheme.colorScheme.onSurface,
                    )
                }
            },
        )
        Column(
            Modifier.fillMaxWidth().weight(1f).navigationBarsPadding()
                .verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
        ) {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    "GalleryAI 的渲染引擎使用了以下项目。感谢原作者的贡献。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.onSurface,
                    modifier = Modifier.padding(16.dp),
                )
            }
            SmallTitle(text = "渲染引擎")
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                FilmProject.entries.forEach { project ->
                    ArrowPreference(
                        title = project.title,
                        summary = "${project.author}\n${project.engineUsage}",
                        onClick = { links.openUri(project.repositoryUrl) },
                    )
                }
            }
        }
    }
}
