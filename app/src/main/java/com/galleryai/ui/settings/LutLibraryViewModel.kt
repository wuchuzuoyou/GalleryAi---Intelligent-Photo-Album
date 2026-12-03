package com.galleryai.ui.settings

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.galleryai.composition.engine.lut.LutLibraryManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * LUT 影调库管理页状态:内置/导入统一列表 + 导入流水线 + 管理操作。
 */
@HiltViewModel
class LutLibraryViewModel @Inject constructor(
    private val library: LutLibraryManager,
) : ViewModel() {

    var loading by mutableStateOf(true)
        private set
    var builtin by mutableStateOf<List<LutLibraryManager.ManagedLut>>(emptyList())
        private set
    var imported by mutableStateOf<List<LutLibraryManager.ManagedLut>>(emptyList())
        private set

    /** 导入处理中指示(流水线单条;允许并发导入但 UI 只显示计数)。 */
    var importingCount by mutableStateOf(0)
        private set
    var toast by mutableStateOf<String?>(null)
        private set

    fun consumeToast() { toast = null }

    fun refresh() {
        viewModelScope.launch {
            val (b, u) = library.managed()
            builtin = b
            imported = u
            loading = false
        }
    }

    fun import(uri: Uri) {
        importingCount++
        viewModelScope.launch {
            val r = library.import(uri)
            importingCount--
            toast = when (r) {
                is LutLibraryManager.ImportResult.Ok -> "已导入：${r.displayName}"
                is LutLibraryManager.ImportResult.Failed -> r.reason
            }
            refresh()
        }
    }

    fun setHidden(lutId: String, hidden: Boolean) {
        viewModelScope.launch {
            library.setHidden(lutId, hidden)
            refresh()
        }
    }

    fun setWeight(lutId: String, weight: Float) {
        viewModelScope.launch {
            library.setWeight(lutId, weight)
            refresh()
        }
    }

    fun resetOverride(lutId: String) {
        viewModelScope.launch {
            library.resetOverride(lutId)
            refresh()
        }
    }

    fun deleteUserLut(lutId: String) {
        viewModelScope.launch {
            library.deleteUserLut(lutId)
            toast = "已删除"
            refresh()
        }
    }
}
