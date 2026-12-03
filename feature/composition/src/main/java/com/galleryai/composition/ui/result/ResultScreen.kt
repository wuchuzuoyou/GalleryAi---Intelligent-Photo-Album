package com.galleryai.composition.ui.result

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.rememberAsyncImagePainter
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.galleryai.composition.ui.analyze.ScoreRing
import com.galleryai.composition.viewmodel.ComposedState
import com.galleryai.composition.viewmodel.ResultViewModel
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResultScreen(
    originalUri: Uri,
    croppedUri: Uri,
    onNavigateBack: () -> Unit,
    onDone: () -> Unit,
    viewModel: ResultViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    var saved by remember { mutableStateOf(false) }

    LaunchedEffect(croppedUri) { viewModel.analyze(originalUri, croppedUri) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("裁剪结果") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "原图",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            )
            Image(
                painter = rememberAsyncImagePainter(originalUri),
                contentDescription = null,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 250.dp)
                    .clip(RoundedCornerShape(8.dp)),
                contentScale = ContentScale.Fit,
            )

            Spacer(modifier = Modifier.height(24.dp))

            Text(
                "裁剪后",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            )
            // 裁剪结果是主角,放大展示(用户反馈"裁切后照片变的很小")
            Image(
                painter = rememberAsyncImagePainter(croppedUri),
                contentDescription = null,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .clip(RoundedCornerShape(8.dp)),
                contentScale = ContentScale.Fit,
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Composition interpretation of the final photo
            Text(
                "构图解读",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            )
            when (val st = viewModel.state) {
                is ComposedState.Loading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            "正在解读构图...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                is ComposedState.Error -> {
                    Text(
                        "解读失败：${st.message}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                is ComposedState.Success -> {
                    val a = st.analysis
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ScoreRing(score = a.composition.composite * 10, size = 48f)
                                Spacer(modifier = Modifier.width(14.dp))
                                Column {
                                    Text(
                                        "${a.aspectLabel} · 构图 ${String.format("%.0f", a.composition.composite * 10)} 分",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    a.nimaScore?.let {
                                        Text(
                                            "美学评分 ${String.format("%.1f", it)}/10",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    a.improvement?.let { imp ->
                                        if (abs(imp) >= 0.02f) {
                                            Text(
                                                "较原图 ${if (imp > 0) "+" else ""}${String.format("%.1f", imp * 10)} 分",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (imp > 0) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.error,
                                            )
                                        }
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            HorizontalDivider()
                            Spacer(modifier = Modifier.height(10.dp))
                            a.advice.forEach { line ->
                                Text(
                                    "• $line",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(vertical = 2.dp),
                                )
                            }
                        }
                    }
                }

                is ComposedState.Idle -> {}
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (saved) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("已保存到相册 /Pictures/ComposeAI/")
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Button(
                onClick = onDone,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("完成")
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
