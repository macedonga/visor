package com.macedonga.visor.link

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.computers.ComputersPage
import com.macedonga.visor.computers.ComputersPageModel
import com.macedonga.visor.core.media.localNetworkAllowed
import com.macedonga.visor.core.media.localNetworkPermissions
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.computers_camera_denied
import com.macedonga.visor.res.computers_network_denied
import com.macedonga.visor.settings.openAppPage
import com.macedonga.visor.ui.allows
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class ComputersModel @Inject constructor(door: DesktopDoor) : ViewModel() {
    val page = ComputersPageModel(door, viewModelScope)
}

/** The computers Visor is linked with, on the shared page; Android's camera reads the code. */
@Composable
fun ComputersScreen(model: ComputersModel = hiltViewModel()) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val page = model.page
    var scanning by rememberSaveable { mutableStateOf(false) }

    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        when {
            granted -> scanning = true
            // Refused for good: only the system's page can turn it back on.
            activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == false -> openAppPage(context)
            else -> page.say(Res.string.computers_camera_denied)
        }
    }
    val askNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        when {
            localNetworkAllowed(context) -> page.acceptHeld()
            localNetworkPermissions.all { activity?.shouldShowRequestPermissionRationale(it) == false } -> openAppPage(context)
            else -> page.say(Res.string.computers_network_denied)
        }
    }

    ComputersPage(
        page,
        onLink = { if (context.allows(Manifest.permission.CAMERA)) scanning = true else askCamera.launch(Manifest.permission.CAMERA) },
        onAccept = { code ->
            if (localNetworkAllowed(context)) {
                page.accept(code)
            } else {
                page.hold(code)
                askNetwork.launch(localNetworkPermissions)
            }
        },
    )

    if (scanning) {
        BackHandler { scanning = false }
        CodeScanner(
            onRead = { text -> page.door.read(text).also { if (it) scanning = false } },
            onClose = { scanning = false },
        )
    }
}
