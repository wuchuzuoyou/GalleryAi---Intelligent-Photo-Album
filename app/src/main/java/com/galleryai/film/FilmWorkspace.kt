package com.galleryai.film

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.galleryai.jtl.JcamScreen

internal data class FilmWorkspaceRequest(
    val uri: Uri,
    val displayName: String,
    val initialEngineId: String,
    val canUseCameraEngines: Boolean,
    val canUseJtl: Boolean,
    val jtlRestore: FilmTag.Info? = null,
) {
    companion object {
        val Saver: Saver<FilmWorkspaceRequest?, Any> = Saver(
            save = { req ->
                if (req == null) false
                else listOf(
                    req.uri.toString(),
                    req.displayName,
                    req.initialEngineId,
                    req.canUseCameraEngines,
                    req.canUseJtl,
                    req.jtlRestore?.engineId.orEmpty(),
                    req.jtlRestore?.lookId.orEmpty(),
                    req.jtlRestore?.params.orEmpty(),
                    req.jtlRestore?.source.orEmpty(),
                    req.jtlRestore?.sourceName.orEmpty(),
                    req.jtlRestore?.format.orEmpty(),
                )
            },
            restore = { raw ->
                val list = raw as? List<*> ?: return@Saver null
                if (list.size < 5) return@Saver null
                val uri = runCatching { Uri.parse(list[0] as String) }.getOrNull() ?: return@Saver null
                val restore = if (list.size >= 11 && (list[5] as? String)?.isNotEmpty() == true) {
                    FilmTag.Info(
                        engineId = list[5] as String,
                        lookId = list[6] as? String ?: "",
                        params = list[7] as? String ?: "",
                        source = (list[8] as? String)?.takeIf { it.isNotEmpty() },
                        sourceName = (list[9] as? String)?.takeIf { it.isNotEmpty() },
                        format = (list[10] as? String)?.takeIf { it.isNotEmpty() },
                    )
                } else null
                FilmWorkspaceRequest(
                    uri = uri,
                    displayName = list[1] as? String ?: "",
                    initialEngineId = list[2] as? String ?: FilmEngines.FUJI_X100VI.id,
                    canUseCameraEngines = list[3] as? Boolean ?: false,
                    canUseJtl = list[4] as? Boolean ?: false,
                    jtlRestore = restore,
                )
            },
        )
    }
}

/** Both rendering paths use the same photo workspace and engine picker. */
@Composable
internal fun FilmWorkspace(
    vm: FilmViewModel,
    request: FilmWorkspaceRequest,
    onClose: () -> Unit,
) {
    var useJtl by remember(request) { mutableStateOf(request.initialEngineId == FilmEngines.JTL.id) }
    var showEngines by remember(request) { mutableStateOf(false) }
    if (useJtl && request.canUseJtl) {
        JcamScreen(request.uri, request.displayName, onClose, onChooseEngine = if (request.canUseCameraEngines) {
            { showEngines = true }
        } else null, restore = request.jtlRestore)
        if (showEngines) {
            FilmCameraStyleSheet(
                engine = FilmEngines.JTL,
                includeJtl = true,
                onDismiss = { showEngines = false },
                onSelect = { id ->
                    showEngines = false
                    if (FilmEngines.find(id) != null) {
                        if (vm.sourceUri == request.uri && vm.state.value.phase != FilmViewModel.Phase.FAILED) {
                            vm.selectEngine(id)
                        } else {
                            vm.open(request.uri, initialEngineId = id)
                        }
                        useJtl = false
                    }
                },
            )
        }
    } else if (request.canUseCameraEngines) {
        LaunchedEffect(request.uri, request.initialEngineId) {
            if (vm.sourceUri == null) {
                vm.open(request.uri, initialEngineId = request.initialEngineId)
            }
        }
        FilmScreen(vm, onClose = onClose, onOpenJtl = if (request.canUseJtl) { { useJtl = true } } else null)
    } else {
        LaunchedEffect(request) { onClose() }
    }
}
