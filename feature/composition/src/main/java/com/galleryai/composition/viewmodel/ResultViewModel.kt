package com.galleryai.composition.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.galleryai.composition.engine.ComposeEngine
import com.galleryai.composition.model.ComposedAnalysis
import com.galleryai.composition.util.ImageUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed class ComposedState {
    data object Idle : ComposedState()
    data object Loading : ComposedState()
    data class Success(val analysis: ComposedAnalysis) : ComposedState()
    data class Error(val message: String) : ComposedState()
}

@HiltViewModel
class ResultViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: ComposeEngine,
) : ViewModel() {

    var state by mutableStateOf<ComposedState>(ComposedState.Idle)
        private set

    fun analyze(originalUri: Uri, croppedUri: Uri) {
        if (state is ComposedState.Loading || state is ComposedState.Success) return
        state = ComposedState.Loading
        viewModelScope.launch {
            var cropped: Bitmap? = null
            var original: Bitmap? = null
            try {
                // 解读评分只用归一化特征,1024px 足够且省一半内存与缩放开销
                cropped = withContext(Dispatchers.IO) { ImageUtils.loadBitmap(context, croppedUri, 1024) }
                original = withContext(Dispatchers.IO) { ImageUtils.loadBitmap(context, originalUri, 1024) }
                if (cropped == null) {
                    state = ComposedState.Error("图片加载失败")
                    return@launch
                }
                state = ComposedState.Success(engine.analyzeComposed(cropped, original))
            } catch (e: Exception) {
                state = ComposedState.Error(e.message ?: "解读失败")
            } finally {
                cropped?.recycle()
                original?.recycle()
            }
        }
    }
}
