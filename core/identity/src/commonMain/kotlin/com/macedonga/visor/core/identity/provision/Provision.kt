package com.macedonga.visor.core.identity.provision

import com.macedonga.visor.core.identity.BuildConfig
import com.macedonga.visor.core.identity.gzip
import com.macedonga.visor.core.identity.httpPost
import com.macedonga.visor.core.identity.pyUrlencode
import com.macedonga.visor.core.identity.token.checkSession
import com.macedonga.visor.core.identity.token.errorMessage
import com.macedonga.visor.core.protocol.IdentityMsgType
import com.macedonga.visor.core.protocol.IdentityStatus
import com.macedonga.visor.core.protocol.ServiceId
import com.macedonga.visor.core.protocol.Wire
import com.macedonga.visor.core.protocol.fmt
import com.macedonga.visor.core.protocol.nanoTime
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.transport.TransportClosedException
import kotlin.io.encoding.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

// Ownership receipts come from the hardware Graph host.
private const val GRAPH_BASE = "https://graph.facebook-hardware.com"
private const val PAIR_PROTOCOL_VERSION = "4"

// Meta answers `pair` with an empty 403 when the user agent is the one iOS adds.
private const val USER_AGENT = "Dalvik/2.1.0 (Linux; U; Android 15)"

private const val STEP_TIMEOUT_MILLIS = 20_000L
private const val SLOW_MILLIS = 3_000L
private const val PRESS_TIMEOUT_MILLIS = 90_000L
private const val UNASKED_SAID = 6

open class ProvisioningError(message: String) : Exception(message)

/** 0x1042: the glasses already have an owner, and Meta's receipt names a different account. */
class WrongOwnerError : ProvisioningError("These glasses belong to another Meta account")

private fun hwAppToken(): String = BuildConfig.META_HW_TOKEN.ifEmpty {
    throw ProvisioningError("This build has no Meta app token. Add VISOR_META_HW_TOKEN to local.properties and build again.")
}

/** An ownership receipt as carried over svc36: {1: signature, 2: JSON body}. */
class Receipt(val signature: ByteArray, val bodyJson: ByteArray) {

    fun encode(): ByteArray = Wire.fieldBytes(1, signature) + Wire.fieldBytes(2, bodyJson)

    val info: JsonObject
        get() = try {
            Json.parseToJsonElement(bodyJson.decodeToString()).jsonObject
        } catch (error: Exception) {
            JsonObject(emptyMap())
        }

    companion object {
        fun decode(data: ByteArray): Receipt {
            val fields = Wire.parse(data)
            return Receipt(signature = fields.bytes(1), bodyJson = fields.bytes(2))
        }
    }
}

/** IdentityResponse {1: certificate, 2: serial, 3: registration challenge, 4: DRK present, 5: secondary certificate}. */
class DeviceIdentity(val certDer: ByteArray, val serial: String, val registration: ByteArray, val secondaryCert: ByteArray) {
    companion object {
        fun decode(data: ByteArray): DeviceIdentity {
            val fields = Wire.parse(data)
            return DeviceIdentity(
                certDer = fields.bytes(1), serial = fields.bytes(2).decodeToString(), registration = fields.bytes(3),
                secondaryCert = fields.bytes(5),
            )
        }
    }
}

/** What Meta's error says besides its message: the code, the subcode, the words for the user (#193). */
private fun JsonObject.errorRest(): String {
    val rest = (this["error"] as? JsonObject)?.filterKeys { it != "message" && it != "fbtrace_id" }.orEmpty()
    if (rest.isEmpty()) return ""
    return rest.entries.joinToString(", ", " (", ")") { (key, value) -> "$key ${(value as? JsonPrimitive)?.content ?: value}" }
}

/** pair_request then pair. */
class PairingBackend(private val token: String) {

    private fun common(): LinkedHashMap<String, String> = linkedMapOf(
        "access_token" to hwAppToken(),
        "user_access_token" to token,
        "user_token_universe" to "ar",
        "pair_protocol_version" to PAIR_PROTOCOL_VERSION,
    )

    /** [sent] says what a refused call was given, since Meta names no parameter. */
    private fun post(method: String, fields: Map<String, String>, receiptKey: String, sent: String = ""): Receipt {
        val form = gzip(pyUrlencode(fields).encodeToByteArray())
        val reply = try {
            httpPost(
                "$GRAPH_BASE/$method",
                mapOf(
                    "Content-Type" to "application/x-www-form-urlencoded",
                    "Content-Encoding" to "gzip",
                    "User-Agent" to USER_AGENT,
                ),
                form,
            )
        } catch (error: Exception) {
            throw ProvisioningError("$method: Meta could not be reached: ${error.message}")
        }
        val text = reply.body.decodeToString()
        val payload = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: throw ProvisioningError("$method: HTTP ${reply.status} ${text.take(300)}")
        checkSession(payload)
        payload.errorMessage()?.let { throw ProvisioningError("$method: $it${payload.errorRest()}$sent") }
        if (reply.status >= 400) throw ProvisioningError("$method: HTTP ${reply.status} ${text.take(300)}")
        val value = payload[receiptKey] ?: throw ProvisioningError("$method: no $receiptKey in the response")
        val signature = (payload["receipt_signature"] as? JsonPrimitive)?.content
            ?: throw ProvisioningError("$method: no receipt_signature in the response")
        val body = if (value is JsonPrimitive && value.isString) value.content else pyJsonDumps(value)
        return Receipt(
            // MIME base64 skips characters outside the base64 alphabet.
            signature = Base64.Mime.decode(signature),
            bodyJson = body.encodeToByteArray(),
        )
    }

    fun pairRequest(certDer: ByteArray, serial: String, deviceNonce: ByteArray, appPubkey: ByteArray, secondaryCert: ByteArray): Receipt {
        val fields = common()
        fields["device_cert"] = Base64.encode(certDer)
        fields["serial_number"] = serial
        fields["additional_data"] = pyJsonDumps(
            buildJsonObject {
                put("device_nonce", Base64.encode(deviceNonce))
                put("app_pubkey", Base64.encode(appPubkey))
                // IdentityResponse field 5, as the Meta app sends it; glasses have none.
                put("secondary_cert", Base64.encode(secondaryCert))
            },
        )
        return post(
            "pair_request", fields, "pending_ownership_receipt",
            sent = "; sent a certificate of ${certDer.size} bytes, a serial of ${serial.length} characters, a nonce of " +
                "${deviceNonce.size} bytes, a key of ${appPubkey.size} bytes and a second certificate of ${secondaryCert.size} bytes",
        )
    }

    fun pair(devicePendingReceipt: Receipt): Receipt {
        val fields = common()
        fields["device_pending_ownership_receipt"] = devicePendingReceipt.bodyJson.decodeToString()
        fields["device_pending_ownership_receipt_signature"] = Base64.encode(devicePendingReceipt.signature)
        // A normal pairing leaves ephemeral_pairing_flag out.
        return post("pair", fields, "final_ownership_receipt")
    }
}

/** The steps a setup reports as it reaches each one, for the person watching it. */
enum class ProvisionStep {
    TOKEN,
    CONNECT,
    SECURE_LINK,
    IDENTITY,
    SKIP_CHALLENGE,
    PAIR_REQUEST,
    START_CHANGE_OWNER,
    /** The glasses still wait for a press of their button. */
    PRESS_BUTTON,
    PAIR,
    FINISH_CHANGE_OWNER,
}

/** Meta's final receipt, and the glasses' identity the change of owner ran with. */
internal class Changed(val receipt: Receipt, val identity: DeviceIdentity)

/** Change owner: four svc36 exchanges around Meta's pair_request and pair. */
internal class ProvisioningFlow(
    private val connection: DataXConnection,
    private val backend: PairingBackend,
    private val appPubkey: ByteArray,
    private val lastCommand: () -> Int?,
    private val onStep: (ProvisionStep) -> Unit,
) {
    /** What came that no step waited for: a device that closes the link without an answer may have said why. */
    private val unasked = mutableListOf<String>()

    private val channel = connection.openChannel(ServiceId.IDENTITY.value)
    private var first = true

    private suspend fun send(messageType: IdentityMsgType, payload: ByteArray = ByteArray(0)) {
        // A peer names a channel's service only on that channel's first message; later ones
        // carry service_id 0.
        connection.send(
            channel,
            payload,
            messageType = messageType.value,
            serviceId = if (first) ServiceId.IDENTITY.value else null,
        )
        first = false
    }

    /** Wait for one message type for [millis]; [slow] runs once if nothing came within [SLOW_MILLIS]. */
    private suspend fun await(messageType: IdentityMsgType, millis: Long = STEP_TIMEOUT_MILLIS, slow: (() -> Unit)? = null): ByteArray {
        val start = nanoTime()
        val deadline = start + millis * 1_000_000
        var waitingForSlow = slow != null
        val mirror = DataXConnection.mirror(channel)
        while (true) {
            val now = nanoTime()
            val remaining = (deadline - now) / 1_000_000
            if (remaining <= 0) break
            val untilSlow = (start + SLOW_MILLIS * 1_000_000 - now) / 1_000_000
            if (waitingForSlow && untilSlow <= 0) {
                waitingForSlow = false
                slow?.invoke()
            }
            val message = try {
                withTimeoutOrNull(if (waitingForSlow) minOf(remaining, untilSlow) else remaining) { connection.receive() } ?: continue
            } catch (closed: TransportClosedException) {
                val waited = (nanoTime() - start) / 1_000_000
                throw TransportClosedException("${closed.message}, $waited ms into the wait for ${messageType.name}; ${heard()}", closed)
            }
            if (message.info.messageType == messageType.value) return message.payload
            if (message.info.flags.hasError && message.info.channelId == mirror) {
                if (message.info.errorId == IdentityStatus.INVALID_USER_ID.value) throw WrongOwnerError()
                throw ProvisioningError(
                    "glasses answered status 0x%04x while awaiting %s".fmt(message.info.errorId, messageType.name),
                )
            }
            unasked += "service %d type 0x%04x status 0x%04x on 0x%04x (%d bytes)".fmt(
                message.info.serviceId, message.info.messageType, message.info.errorId, message.info.channelId, message.payload.size,
            )
        }
        throw ProvisioningError("timed out awaiting ${messageType.name}; ${heard()}")
    }

    private fun heard(): String =
        "it sent ${if (unasked.isEmpty()) "nothing else" else unasked.takeLast(UNASKED_SAID).joinToString(", ")}" +
            lastCommand()?.let { ", command 0x%02x".fmt(it) }.orEmpty()

    suspend fun run(): Changed {
        onStep(ProvisionStep.IDENTITY)
        send(IdentityMsgType.IDENTITY_REQUEST)
        val identity = DeviceIdentity.decode(await(IdentityMsgType.IDENTITY_RESPONSE))
        // Meta's pair_request needs the certificate; glasses Meta never registered may send only field 3 (#118).
        if (identity.certDer.isEmpty()) {
            throw ProvisioningError("the glasses sent no device certificate, and a registration package of ${identity.registration.size} bytes")
        }

        onStep(ProvisionStep.SKIP_CHALLENGE)
        send(IdentityMsgType.SKIP_CHALLENGE)
        val nonce = Wire.parse(await(IdentityMsgType.SKIP_CHALLENGE_ACK)).bytes(1)

        onStep(ProvisionStep.PAIR_REQUEST)
        val pending = withContext(Dispatchers.IO) {
            backend.pairRequest(
                certDer = identity.certDer, serial = identity.serial, deviceNonce = nonce, appPubkey = appPubkey,
                secondaryCert = identity.secondaryCert,
            )
        }

        onStep(ProvisionStep.START_CHANGE_OWNER)
        send(IdentityMsgType.START_CHANGE_OWNER_REQ, pending.encode())
        // Some glasses ack the skip and still answer only after a press of their button (#80).
        val devicePending = Receipt.decode(
            await(IdentityMsgType.START_CHANGE_OWNER_RESP, PRESS_TIMEOUT_MILLIS) { onStep(ProvisionStep.PRESS_BUTTON) },
        )

        onStep(ProvisionStep.PAIR)
        val final = withContext(Dispatchers.IO) { backend.pair(devicePendingReceipt = devicePending) }

        onStep(ProvisionStep.FINISH_CHANGE_OWNER)
        send(IdentityMsgType.FINISH_CHANGE_OWNER_REQ, final.encode())
        await(IdentityMsgType.FINISH_CHANGE_OWNER_RESP)
        return Changed(final, identity)
    }
}
