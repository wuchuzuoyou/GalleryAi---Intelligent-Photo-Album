package com.galleryai.film

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.galleryai.dcp.DcpLens
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
internal class FilmDcpLibraryViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
) : ViewModel() {
    data class ImportReport(val added: Int, val duplicates: Int, val failures: List<String>)

    data class State(
        val items: List<FilmDcpStore.Imported> = emptyList(),
        val busy: Boolean = false,
        val report: ImportReport? = null,
        val error: String? = null,
    )

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            FilmDcpStore.revision.collect {
                try {
                    val items = withContext(Dispatchers.IO) { FilmDcpStore.list(context) }
                    mutableState.update { it.copy(items = items) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    mutableState.update { it.copy(error = "无法读取 DCP 配置库") }
                }
            }
        }
    }

    fun import(uris: List<Uri>) {
        if (uris.isEmpty()) return
        runOperation {
            var added = 0
            var duplicates = 0
            val failures = mutableListOf<String>()
            for (uri in uris.distinct()) {
                val name = FilmDcpStore.displayName(context, uri)
                if (name.contains('.') && !name.endsWith(".dcp", ignoreCase = true)) {
                    failures += "$name · 不是 .dcp 文件"
                    continue
                }
                try {
                    when (FilmDcpStore.import(context, uri, name)) {
                        FilmDcpStore.ImportResult.ADDED -> added++
                        FilmDcpStore.ImportResult.DUPLICATE -> duplicates++
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures += "$name · ${e.message ?: "导入失败"}"
                }
            }
            mutableState.update { it.copy(report = ImportReport(added, duplicates, failures)) }
        }
    }

    fun assign(id: String, camera: String, lens: DcpLens) =
        runOperation { FilmDcpStore.assign(context, id, camera, lens) }

    fun prefer(id: String) = runOperation { FilmDcpStore.prefer(context, id) }

    fun delete(id: String) = runOperation { FilmDcpStore.delete(context, id) }

    fun dismissMessage() {
        mutableState.update { it.copy(report = null, error = null) }
    }

    private fun runOperation(block: () -> Unit) {
        if (mutableState.value.busy) return
        mutableState.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableState.update { it.copy(error = "无法更新 DCP 配置库") }
            } finally {
                mutableState.update { it.copy(busy = false) }
            }
        }
    }
}
