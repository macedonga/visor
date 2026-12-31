package com.macedonga.visor.outside

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.programs.DoorState
import com.macedonga.visor.programs.NetworkClients
import com.macedonga.visor.programs.ProgramDoor
import com.macedonga.visor.programs.ProgramsModel
import com.macedonga.visor.programs.SCOPES
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow

/** Programs and agents, as the Apps page works them on Android. */
@Singleton
class KitPrograms @Inject constructor(
    override val clients: NetworkClients,
    private val network: ProgramDoor,
    private val developer: DeveloperMode,
) : ProgramsModel {
    override val door: StateFlow<DoorState> get() = network.state

    // Raw access answers nothing while Developer mode is off.
    override val scopes: List<Scope> get() = if (developer.on.value) SCOPES else SCOPES - Scope.RAW
    override val local get() = true
    override val webhooks get() = true
    override fun address(): String? = network.address(clients.lan.value)
}

/**
 * This phone's IPv4 address for the devices around it: on its Wi-Fi or cable, or else on the hotspot it runs. A VPN's or
 * the mobile network's reaches none of them.
 */
fun lanAddress(context: Context): String? {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
    @Suppress("DEPRECATION")
    val joined = manager.allNetworks.firstOrNull { network ->
        val caps = manager.getNetworkCapabilities(network) ?: return@firstOrNull false
        // Without internet it may be the glasses' own Wi-Fi.
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    }
    joined?.let { manager.getLinkProperties(it) }?.linkAddresses?.map { it.address }?.ipv4()?.let { return it }
    return try {
        NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty()
            .filter { it.isUp && HOTSPOT.containsMatchIn(it.name) }
            .firstNotNullOfOrNull { it.inetAddresses.toList().ipv4() }
    } catch (e: SocketException) {
        null
    }
}

private fun List<InetAddress>.ipv4(): String? = firstOrNull { it is Inet4Address }?.hostAddress

// The names phones give the interface of their own hotspot.
private val HOTSPOT = Regex("^(ap|swlan|softap|wlan)\\d")
