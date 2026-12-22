package com.macedonga.visor.core.assistant.mcp

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network

/** The hub on an Android phone: the app's version told to servers, and every change of network watched. */
fun McpHub(context: Context, store: McpStore): McpHub {
    val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "1"
    val hub = McpHub(store, version)
    runCatching {
        context.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = hub.networkChanged()
            override fun onLost(network: Network) = hub.networkChanged()
        })
    }
    return hub
}
