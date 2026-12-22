package com.macedonga.visor.core.media

/** What an import waits on the person for, where the phone gets on a network with the glasses with their help. */
sealed interface WifiAsk {
    /**
     * The glasses keep no Wi-Fi network: the person names the one this phone is on, and the glasses join it.
     * [checking] while the glasses try it; [wrongPassword] or [failed] after they could not.
     */
    data class Home(val checking: Boolean = false, val wrongPassword: Boolean = false, val failed: Boolean = false) : WifiAsk

    /** The glasses host the network [name]: the person joins it in the phone's settings, and the import goes on. */
    data class Join(val name: String, val password: String) : WifiAsk
}
