package com.macedonga.visor.settings

import android.content.Context
import android.net.wifi.WifiManager
import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.core.connection.GlassesWifi
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

@HiltViewModel
class WifiNetworksModel @Inject constructor(@ApplicationContext private val context: Context, wifi: GlassesWifi) : ViewModel() {
    val networks = WifiNetworks(viewModelScope, wifi.asList(), ::phoneNetwork)

    /** The network the phone is on, when Android gives its name. */
    private fun phoneNetwork(): String? {
        val info = context.getSystemService(WifiManager::class.java)?.connectionInfo ?: return null
        return info.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
    }
}

/** The shared page over the glasses' Wi-Fi list and the network Android is on. */
@Composable
fun WifiNetworksScreen(model: WifiNetworksModel = hiltViewModel()) = WifiNetworksPage(model.networks)
