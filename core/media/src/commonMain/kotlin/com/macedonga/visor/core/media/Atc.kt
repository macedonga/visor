package com.macedonga.visor.core.media

import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.protocol.LinkUuid
import com.macedonga.visor.core.protocol.Wire
import com.macedonga.visor.core.session.DataXConnection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.withTimeoutOrNull

/** svc10, ATC LinkManager2: moves the glasses onto a network. */
const val SVC_ATC = 10
private const val MT_JOIN_ACCESS_POINT = 0x1010
private const val MT_JOIN_ACCESS_POINT_RESULT = 0x1011

/** LeaveAccessPoint, empty: the glasses drop off the network they joined. */
const val MT_LEAVE_ACCESS_POINT = 0x1012

/** Link type 7, HIGH: what media is registered as, and what gets 4096-byte chunks on Wi-Fi. */
const val LINK_WIFI = 7

/** Media cannot come over Wi-Fi this time, for [message]. */
class WifiUnavailable(message: String, val kind: ImportProblem.Kind = ImportProblem.Kind.WIFI_FAILED) : Exception(message)

class JoinResult(val status: Int, val address: String?, val port: Int) {
    val ok: Boolean get() = status == 1 && !address.isNullOrEmpty() && port > 0
    val statusName: String get() = JOIN_STATUS.getOrElse(status) { "status $status" }
    /** True when trying again shortly can help, not on bad input, disabled Wi-Fi, or throttling. */
    val retryable: Boolean get() = status == 2 || status == 3 || status == 6 || status == 8
    /** True after a Wi-Fi firmware restart or busy radio, which recovers over ~30 s. */
    val transient: Boolean get() = status == 2 || status == 8
}

private val JOIN_STATUS = listOf(
    "UNKNOWN", "SUCCESS", "INTERNAL_ERROR", "JOIN_FAILED", "UNAVAILABLE", "BAD_INPUT", "TIMED_OUT",
    "CANCELLED", "BUSY", "WIFI_NOT_ENABLED", "THROTTLED_THERMAL", "THROTTLED_LOW_BATTERY",
)

/** JoinAccessPoint's bandwidth, the ATC Bandwidth enum. */
const val BW_UNSPECIFIED = 0
const val BW_20MHZ = 1
const val BW_40MHZ = 2
const val BW_80MHZ = 3

/**
 * JoinAccessPoint: put the glasses on [ssid]. A phone-owned group is an ordinary WPA2 access point
 * to them; JoinWifiDirectGroup has never worked. The uuid must be v4 or they answer status 2.
 * [bandwidth] is what the Meta app sends, but joining they take the access point's width anyway:
 * the glasses' ATC applies it only to a SoftAP of their own.
 */
private suspend fun joinAccessPoint(connection: DataXConnection, ssid: String, passphrase: String, bandwidth: Int = BW_UNSPECIFIED) {
    val raw = LinkUuid.random()
    val payload = Wire.fieldString(1, ssid) +
        (if (passphrase.isNotEmpty()) Wire.fieldString(2, passphrase) else ByteArray(0)) +
        Wire.fieldBytes(3, raw) +
        Wire.fieldVarintNonZero(4, bandwidth.toLong())
    connection.sendOnService(SVC_ATC, MT_JOIN_ACCESS_POINT, payload)
}

/** Pick a reachable address from repeated NetworkAddress entries: IPv4 first, else non-link-local IPv6, else first. */
private fun pickAddress(raw: List<ByteArray>): String? {
    val all = raw.map { Wire.parse(it).bytes(3).decodeToString().substringBefore('/').trim() }.filter { it.isNotEmpty() }
    return all.firstOrNull { '.' in it && ':' !in it }
        ?: all.firstOrNull { !it.startsWith("fe80:", ignoreCase = true) }
        ?: all.firstOrNull()
}

/** JoinAccessPointResult: 1 status, 2 addresses (NetworkAddress, the address as text in 3), 3 port. */
private fun parseJoinResult(payload: ByteArray): JoinResult {
    val f = Wire.parse(payload)
    return JoinResult(f.varint(1).toInt(), pickAddress(f.repeatedBytes(2)), f.varint(3).toInt())
}

/** JoinAccessPoint and its answer; null if none came in [timeoutMs]. [before] runs first, on the same turn. */
suspend fun joinGlasses(
    connection: GlassesConnection,
    ssid: String,
    passphrase: String,
    bandwidth: Int = BW_UNSPECIFIED,
    timeoutMs: Long,
    before: suspend (DataXConnection) -> Unit = {},
): JoinResult? = withTimeoutOrNull(timeoutMs) {
    connection.serviceData
        .onSubscription { connection.submit { before(it); joinAccessPoint(it, ssid, passphrase, bandwidth) } }
        .first { it.serviceId == SVC_ATC && it.messageType == MT_JOIN_ACCESS_POINT_RESULT }
        .let { parseJoinResult(it.payload) }
}

private const val MT_CREATE_SOFT_AP = 0x1000
const val MT_SOFT_AP_INFO = 0x1001
const val MT_DESTROY_SOFT_AP = 0x1002
private const val BAND_SOFT_AP_2GHZ = 1L
private const val SOFT_AP_CHANNEL = 6L
// Where the glasses listen on every network they are on.
private const val GLASSES_PORT = 20203

/** SoftApNetworkInfo: 1 status, 2 addresses (NetworkAddress, the text in 3), 3 credentials {1 ssid, 2 password}, 4 port. */
class SoftApInfo(val status: Int, val address: String?, val port: Int, val ssid: String, val password: String) {
    val ok: Boolean get() = status == 1 && !address.isNullOrEmpty() && ssid.isNotEmpty()
    val statusName: String get() = SOFT_AP_STATUS.getOrElse(status) { "status $status" }
}

private val SOFT_AP_STATUS = listOf("UNKNOWN", "SUCCESS", "INTERNAL_ERROR", "START_AP_FAILED", "GET_IP_FAILED")

/**
 * CreateSoftApNetwork: the glasses host a network of their own, 2.4 GHz on channel 6 at 20 MHz. It is the one
 * mode where they take the width they are asked for; joining a network they take its width.
 */
suspend fun createSoftAp(connection: DataXConnection, ssid: String, password: String, country: String) {
    val raw = LinkUuid.random()
    val credentials = Wire.fieldString(1, ssid) + Wire.fieldString(2, password)
    val payload = Wire.fieldVarintNonZero(3, BAND_SOFT_AP_2GHZ) + Wire.fieldVarintNonZero(4, SOFT_AP_CHANNEL) +
        Wire.fieldString(6, country) + Wire.fieldBytes(7, raw) + Wire.fieldBytes(8, credentials) +
        Wire.fieldVarintNonZero(9, BW_20MHZ.toLong())
    connection.sendOnService(SVC_ATC, MT_CREATE_SOFT_AP, payload)
}

/** Their reply; the credentials they used, else [ssid] and [password], and port 20203 when they leave it out. */
fun parseSoftApInfo(payload: ByteArray, ssid: String, password: String): SoftApInfo {
    val f = Wire.parse(payload)
    val address = pickAddress(f.repeatedBytes(2))
    val credentials = f.repeatedBytes(3).firstOrNull()?.let(Wire::parse)
    val theirSsid = credentials?.bytes(1)?.decodeToString().orEmpty()
    val theirPassword = credentials?.bytes(2)?.decodeToString().orEmpty()
    return SoftApInfo(
        f.varint(1).toInt(), address, f.varint(4).toInt().takeIf { it > 0 } ?: GLASSES_PORT,
        theirSsid.ifEmpty { ssid }, theirPassword.ifEmpty { password },
    )
}

/** The Wi-Fi Direct group's band, as an Android phone's group takes it. */
const val BAND_AUTO = 0
const val BAND_2GHZ = 2
const val BAND_5GHZ = 5
