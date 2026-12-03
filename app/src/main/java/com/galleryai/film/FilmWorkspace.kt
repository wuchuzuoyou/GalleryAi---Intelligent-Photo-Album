package com.galleryai.film

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.galleryai.jtl.JcamScreen

internal data class FilmWorkspaceRequest(
    val uri: Uri,
    val displayName: String,
    val initialEngineId: String,
    val canUseCameraEngines: Boolean,
    val canUseJtl: Boolean,
    val jtlRestore: FilmTag.Info? = null,
)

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
        FilmScreen(vm, onClose = onClose, onOpenJtl = if (request.canUseJtl) { { useJtl = true } } else null)
    }
}
