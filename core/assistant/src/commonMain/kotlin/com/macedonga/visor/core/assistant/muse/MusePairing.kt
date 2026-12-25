package com.macedonga.visor.core.assistant.muse

import com.macedonga.visor.core.assistant.JSONObject
import com.macedonga.visor.core.assistant.monoNanos
import com.macedonga.visor.core.protocol.Ecdh
import com.macedonga.visor.core.protocol.aesGcmOpen
import com.macedonga.visor.core.protocol.aesGcmSeal
import com.macedonga.visor.core.protocol.hmacSha256
import com.macedonga.visor.core.protocol.secureRandomBytes
import com.macedonga.visor.core.protocol.sha256
import kotlin.io.encoding.Base64

/** Who this app is to Muse: a made-up address, kept for good, and the names the SDK takes from it. */
internal class GadgetIdentity(val mac: String) {
    private val tail = mac.replace(":", "").takeLast(6)
    val node = "gadget-$tail"
    val device = "hatch-link:$mac"
    val radioName = "MuseGadget" + tail.uppercase()

    companion object {
        fun newMac(): String = secureRandomBytes(6).also { it[0] = ((it[0].toInt() and 0xFC) or 0x02).toByte() }
            .joinToString(":") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }
}

/** What the Muse app hands over at the end: the tokens, and where the person's Muse is. */
internal class MuseHandover(val access: String, val refresh: String, val username: String, val api: String, val noiseHost: String, val machine: String)

/**
 * The gadget's side of the Muse app's Bluetooth pairing, version 5 as Meta's SDK has it for community devices: P-256
 * between the two, then AES-GCM records counted from 0. Any mistake ends the session. [say] sends a message to the
 * phone and [drop] hangs up on it; [accept] checks the tokens and keeps them, and says whether it could.
 */
internal class MusePairing(
    private val me: GadgetIdentity, private val sdkToken: String, private val say: suspend (String) -> Unit, private val drop: suspend () -> Unit,
    private val accept: suspend (MuseHandover) -> Boolean, private val onStep: () -> Unit,
) {
    private enum class Step { IDLE, HELLO, CONFIRMED }

    private var step = Step.IDLE
    private var deadline = 0L
    private var greeted = false
    private var session = ""
    private var receiveKey = NOTHING
    private var sendKey = NOTHING
    private var received = 0L
    private var sent = 0L

    /** The phone went away. */
    fun reset() {
        clear()
        greeted = false
    }

    private fun clear() {
        step = Step.IDLE
        session = ""
        receiveKey = NOTHING
        sendKey = NOTHING
        received = 0
        sent = 0
    }

    private fun wait(seconds: Int) {
        deadline = monoNanos() + seconds * 1_000_000_000L
    }

    /** One whole message from the phone. */
    suspend fun hear(message: ByteArray) = hear(message, sealed = false)

    private suspend fun hear(message: ByteArray, sealed: Boolean) {
        val command = runCatching { JSONObject(message.decodeToString()) }.getOrNull() ?: return status("error_invalid_command")
        val action = command.opt("action") as? String ?: ""
        val secret = action in SECRET
        when {
            !sealed && action == "pairing_client_hello" -> hello(command)
            !sealed && action == "pairing_encrypted" -> {
                val plain = open(command) ?: return refuse()
                hear(plain, sealed = true)
            }
            action == "get_device_info" -> say(info().toString())
            !sealed && greeted -> Unit
            !sealed && secret -> status("error_encryption_required")
            sealed && action == "pairing_client_finished" -> {
                if (step != Step.HELLO || received != 1L || command.length() != 1) return refuse()
                step = Step.CONFIRMED
                wait(120)
                onStep()
                status("pairing_confirmed", sdkToken)
            }
            sealed && secret && step != Step.CONFIRMED -> status("error_pairing_confirm_required")
            // The app asks for a Wi-Fi network; one it can take as it is, since the phone is online already.
            sealed && action == "wifi_scan" ->
                send("""{"type":"wifi_scan_result","networks":[{"ssid":"Current connection","rssi":-40,"secure":false}]}""")
            sealed && action == "provision_v2" -> provision(command)
            else -> status("error_unknown_action")
        }
    }

    private fun info() = JSONObject().put("type", "device_info").put("node_id", me.node).put("version", VERSION)
        .put("device_id", me.device).put("mac", me.mac).put("model", MODEL).put("pairing_protocol", 5)
        .put("pairing_auth", "none").put("pairing_auth_epoch", 0).put("pairing_policy", "confirm_app")
        .put("build_sha", "").put("network_ready", true)

    private suspend fun hello(m: JSONObject) {
        clear()
        val phoneKey = unbase64(m.opt("mobile_pub"))
        val phoneNonce = unbase64(m.opt("mobile_nonce"))
        val pair = Ecdh.generateEphemeral()
        val shared = if (m.optInt("version") != 5 || m.optString("pairing_auth") != "none" || m.optString("pairing_policy") != "confirm_app" ||
            phoneKey?.size != 65 || phoneKey[0] != 4.toByte() || phoneNonce?.size != 16
        ) null else runCatching { Ecdh.computeSharedSecret(pair.privateKey, phoneKey.copyOfRange(1, 65)) }.getOrNull()
        if (shared == null || phoneKey == null || phoneNonce == null) return status("error_pairing_invalid_hello")
        val key = byteArrayOf(4) + pair.publicKey64
        val nonce = secureRandomBytes(16)
        val transcript = sha256(
            listOf(
                "hatch-link-pairing-v5", "version=5", "initiator_role=mobile", "responder_role=link", "device_id=${me.device}", "node_id=${me.node}",
                "mac=${me.mac}", "model=$MODEL", "firmware_version=$VERSION", "selected_cipher_suite=p256-hkdf-sha256-aes-gcm-v1",
                "pairing_auth=none", "pairing_auth_epoch=0", "pairing_policy=confirm_app", "confirm_timeout_seconds=0",
                "mobile_pub=${base64(phoneKey)}", "device_pub=${base64(key)}", "mobile_nonce=${base64(phoneNonce)}", "device_nonce=${base64(nonce)}",
            ).joinToString("\n").encodeToByteArray(),
        )
        val prk = expand(hmacSha256(sha256(phoneNonce, nonce, transcript), shared), LABEL)
        receiveKey = expand(prk, "mobile->device")
        sendKey = expand(prk, "device->mobile")
        session = base64(sha256("hatch-link session id v1".encodeToByteArray(), transcript, shared).copyOf(16))
        step = Step.HELLO
        greeted = true
        wait(60)
        say(
            JSONObject().put("type", "pairing_ready").put("version", 5).put("device_id", me.device).put("node_id", me.node).put("mac", me.mac)
                .put("model", MODEL).put("firmware_version", VERSION).put("pairing_auth", "none").put("pairing_auth_epoch", 0)
                .put("pairing_policy", "confirm_app").put("device_pub", base64(key)).put("device_nonce", base64(nonce))
                .put("transcript_hash", base64(transcript)).put("session_id", session).toString(),
        )
    }

    private fun open(m: JSONObject): ByteArray? {
        if (step == Step.IDLE || monoNanos() > deadline || m.opt("session_id") != session || m.opt("counter") != received.toString()) return null
        val sealed = unbase64(m.opt("ciphertext")) ?: return null
        val tag = unbase64(m.opt("tag"))?.takeIf { it.size == 16 } ?: return null
        return aesGcmOpen(receiveKey, nonce(0, received), aad("m2d", received), sealed + tag)?.also { received++ }
    }

    private suspend fun send(message: String) {
        if (step == Step.IDLE) return
        val sealed = aesGcmSeal(sendKey, nonce(1, sent), aad("d2m", sent), message.encodeToByteArray())
        val record = JSONObject().put("type", "pairing_encrypted").put("session_id", session).put("counter", sent.toString())
            .put("ciphertext", base64(sealed.copyOf(sealed.size - 16))).put("tag", base64(sealed.copyOfRange(sealed.size - 16, sealed.size)))
        sent++
        say(record.toString())
    }

    private suspend fun status(status: String, token: String? = null) {
        if (step != Step.IDLE) send(JSONObject().put("type", "status").put("status", status).put("sdk_token", token).toString())
        // In the clear only these may be said.
        else if (status == "error_encryption_required" || status.startsWith("error_pairing_")) say(status)
    }

    private suspend fun refuse() {
        clear()
        status("error_pairing_decrypt")
        drop()
    }

    private suspend fun provision(m: JSONObject) {
        fun text(name: String) = m.opt(name) as? String ?: ""
        if (m.opt("ssid") !is String || m.opt("password") !is String || text("access_token").isEmpty() || text("refresh_token").isEmpty() || text("token_type") != "device") {
            return status("error_missing_credentials")
        }
        val apis = listOf(text("api_url"), text("api_url_v2")).map { it.trimEnd('/') }
        // The tokens go only to Muse's own servers, whatever the phone names.
        if (apis.any { it.isNotEmpty() && it !in APIS } || text("noise_host").let { it.isNotEmpty() && it != NOISE_HOST }) return status("error_invalid_host")
        wait(120)
        status("wifi_connecting")
        status("wifi_connected")
        val machine = text("preferred_vm_id").takeIf { id -> id.length in 1..64 && id.all { it in '!'..'~' } }.orEmpty()
        val kept = accept(MuseHandover(text("access_token"), text("refresh_token"), text("username"), apis[1].ifEmpty { API }, NOISE_HOST, machine))
        status(if (kept) "auth_ok" else "auth_failed")
        if (!kept) drop()
    }

    private fun nonce(direction: Int, count: Long) =
        ByteArray(12) { i -> if (i == 0) direction.toByte() else if (i < 4) 0 else (count ushr (8 * (11 - i))).toByte() }

    private fun aad(way: String, count: Long) = "$LABEL|$session|$way|$count".encodeToByteArray()

    private companion object {
        const val LABEL = "hatch-link ble setup v1"
        const val MODEL = "hatch_link"
        val SECRET = setOf("wifi_scan", "provision_v2")
        val CODEC = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

        fun base64(data: ByteArray): String = CODEC.encode(data)
        fun unbase64(value: Any?): ByteArray? = (value as? String)?.takeIf { it.length in 1..16_384 }?.let { runCatching { CODEC.decode(it) }.getOrNull() }

        /** HKDF's expand, for the 32 bytes one block gives. */
        fun expand(key: ByteArray, info: String) = hmacSha256(key, info.encodeToByteArray() + 1)
    }
}

/** A message over Bluetooth in packets: 0xFE, the packet's place, how many there are, and its share. */
internal class MusePackets {
    private var gathered = NOTHING
    private var total = 0
    private var next = 0

    fun reset() {
        gathered = NOTHING
        total = 0
        next = 0
    }

    /** The message [packet] completes; null while more is to come, or for a packet out of order. */
    fun take(packet: ByteArray): ByteArray? {
        if (packet.size < 3 || packet[0] != MAGIC) return packet
        val index = packet[1].toInt() and 0xFF
        val of = packet[2].toInt() and 0xFF
        if (index == 0 || of != total) {
            reset()
            total = of
        }
        if (index != next || index >= total || gathered.size + packet.size - 3 > MAX_MESSAGE) {
            reset()
            return null
        }
        gathered += packet.copyOfRange(3, packet.size)
        next++
        return if (next < total) null else gathered.also { reset() }
    }

    companion object {
        private const val MAGIC = 0xFE.toByte()
        private const val MAX_MESSAGE = 8_192

        /** [message] in packets of at most [room] bytes. */
        fun split(message: ByteArray, room: Int): List<ByteArray> {
            val share = minOf(room, 160) - 3
            val total = (message.size + share - 1) / share
            check(total in 1..255) { "a message of ${message.size} bytes does not fit" }
            return (0 until total).map { i ->
                byteArrayOf(MAGIC, i.toByte(), total.toByte()) + message.copyOfRange(i * share, minOf(message.size, (i + 1) * share))
            }
        }
    }
}

/** The gadget version told to Muse: this side of the SDK's protocol, not the app's. */
internal const val VERSION = "1.0.0"
internal const val API = "https://api.muse.ai"
internal const val NOISE_HOST = "hatch.metaaivm.com"
private val APIS = setOf(API, "https://hatch-api.meta.ai")
