package com.macedonga.visor.core.media

/** What can be drawn over the picture, each on or off. */
enum class LiveOverlay { READOUTS, HEAT, GRID }

/** How the phone and glasses meet on Wi-Fi for the Live view. */
enum class LiveWifi {
    /** A Wi-Fi Direct group the phone owns; the glasses join it. */
    DIRECT,
    /** A network the glasses host; the phone joins it. */
    GLASSES,
    /** A regular Wi-Fi network the glasses join, streaming to the phone over the local network. */
    NETWORK,
}

/** How the Live view is set up. Quality is automatic unless [manual]; the rest are the Advanced settings. */
data class LiveSettings(
    val manual: Boolean = false,
    val quality: StreamQuality = StreamQuality.FULL_HD,
    val bitrate: Int = 4_000_000,
    val frameRate: Int = 30,
    val overlays: Set<LiveOverlay> = setOf(LiveOverlay.HEAT),
    /** Nothing over the full picture, whatever [overlays] says: for sharing the screen. */
    val pictureOnly: Boolean = false,
    val replaySeconds: Int = 120,
    /** The glasses' microphones in the phone's speaker while watching. Recordings get them either way. */
    val listen: Boolean = false,
    val rtmpUrl: String = "",
    val rtmpKey: String = "",
    val rtmpCodec: BroadcastCodec = BroadcastCodec.H264,
    /** How the phone and glasses connect over Wi-Fi. */
    val wifi: LiveWifi = LiveWifi.DIRECT,
    /** The Wi-Fi network the glasses join when [wifi] is [LiveWifi.NETWORK]; empty uses the phone's network if saved on the glasses. */
    val wifiSsid: String = "",
    /** Its WPA2 passphrase; empty when [wifiOpen] is true or the glasses already keep it. */
    val wifiPassword: String = "",
    /** True when [wifiSsid] is an open network with no passphrase. */
    val wifiOpen: Boolean = false,
) {
    val glassesHost: Boolean get() = wifi == LiveWifi.GLASSES
}
