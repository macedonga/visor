package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.connection.SnApp
import com.macedonga.visor.core.protocol.Thrift
import com.macedonga.visor.core.protocol.ThriftWriter
import com.macedonga.visor.core.protocol.currentTimeMillis
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid

/** svc15, Oxide: the assistant. */
const val SVC_ASSISTANT = 15

internal const val MT_INIT_MESSAGE_REQUEST = 1000
internal const val MT_INIT_MESSAGE_RESPONSE = 1001
// A message too big for one frame: a header {1 type, 2 total size, 3 id}, then buffers {1 bytes, 2 id, 3 last}.
internal const val MT_SEGMENTED_HEADER = 1002
internal const val MT_SEGMENTED_BUFFER = 1003
internal const val MT_NET_EVENT = 1010
internal const val MT_DEVICE_ACTIVE = 1016
internal const val MT_START_INTERACTION = 1023
internal const val MT_RUNNING_LOCALE = 1026
// The glasses' notice that a notification reached their assistant, once per session: {1 its hashCode as text}.
internal const val MT_INCOMING_NOTIFICATION_RESPONSE = 1027
internal const val MT_TIME_STRETCH_ENABLED = 1028
internal const val MT_NUM_OF_DEVICES_PAIRED = 1029
internal const val MT_AIR_RESOURCES_UNAVAILABLE = 1031
internal const val MT_AIR_RESOURCES_AVAILABLE = 1032
internal const val MT_TTS_BUFFER_CONFIG = 1033
internal const val MT_MMAI_ENABLED = 1036
internal const val MT_ASSISTANT_READY = 1037
internal const val MT_LIVE_MODE_AIR_RESOURCES_UNAVAILABLE = 1038
internal const val MT_LIVE_MODE_AIR_RESOURCES_AVAILABLE = 1039
// NativeCallRequest {1 number, 2 interaction}: the glasses dial over hands-free, and answer nothing.
internal const val MT_NATIVE_CALL_REQUEST = 1041

/** The firmware release from which the glasses know [MT_NATIVE_CALL_REQUEST]. */
internal const val DIALS_SINCE = 131
// MediaControlCommand {1 operation, 2 a uuid of the command}: the glasses press the key on the phone's player, and answer nothing.
internal const val MT_MEDIA_CONTROL = 1120

/** [MT_MEDIA_CONTROL]'s operation for each control, and the firmware release from which the glasses know it. */
internal val MediaControl.operation: Pair<Long, Int>
    get() = when (this) {
        MediaControl.PAUSE, MediaControl.STOP -> 1L to 130
        MediaControl.RESUME -> 2L to 130
        MediaControl.NEXT -> 5L to 130
        MediaControl.PREVIOUS -> 6L to 130
        MediaControl.RESTART -> 14L to 131
    }
internal const val MT_INIT_STREAM_REQUEST = 5000
internal const val MT_INIT_STREAM_RESPONSE = 5001
internal const val MT_STREAM_HEADER = 5002
internal const val MT_STREAM_AUDIO = 5003
internal const val MT_STREAM_STATUS = 5005
internal const val MT_STREAM_END = 6000
internal const val MT_STREAM_CONSUMED = 6001
internal const val MT_ENVELOPE = 9000
internal const val MT_ENVELOPE_ACK = 9001

// NetEvent ids, as the glasses' EventId table names them (events.tsv).
internal const val EV_TTS_REQUEST = 15
internal const val EV_FINAL_TRANSCRIPTION = 52
internal const val EV_VOICE_ACTION_RESPONSE = 53
internal const val EV_ACTION_FULFILLMENT_REQUEST = 55
internal const val EV_FULFILLMENT_REQUEST = 57
internal const val EV_MWA_VOICE_INTERACTION_CLOSE_REQUEST = 59
internal const val EV_MWA_VOICE_INTERACTION_COMPLETE = 60
internal const val EV_PARTIAL_VOICE_INTERACTION_FULFILLMENT_RESPONSE = 61
internal const val EV_KEEP_MWA_ALIVE = 63
internal const val EV_MMAI_INTERACTION_REQUEST = 65
internal const val EV_ACTION_FULFILLMENT_RESPONSE = 67
internal const val EV_START_OF_USER_SPEECH = 71
internal const val EV_REMOTE_IMAGE_CAPTURE_REQUEST = 73
internal const val EV_REMOTE_IMAGE_CAPTURE_RESPONSE = 74
internal const val EV_PREDEFINED_INTENT_REQUEST = 203
internal const val EV_LIVE_AI_STREAM_INITIATION_ACK = 261
internal const val EV_LIVE_AI_CLIENT_RECEIVED_FIRST_FRAME = 262
internal const val EV_SERVER_CONNECTION_STATUS = 263
internal const val EV_LIVE_AI_STATE_UPDATE = 264
internal const val EV_MWA_INTERACTION_CREATION_SUCCESS = 265
internal const val EV_SESSION_MODE_UPDATE_RESPONSE = 289
internal const val EV_FRAME_KEEP_ALIVE = 302
internal const val EV_FRAME_KEEP_ALIVE_RESPONSE = 304
internal const val EV_DEVICE_VOICE_STATE = 307
internal const val EV_WW_VERIFICATION_COMPLETE = 323
internal const val EV_SESSION_STATE_BROADCAST = 333
internal const val EV_START_REMOTE_INTERACTION = 337
internal const val EV_SESSION_STATE_UPDATE = 339
internal const val EV_ON_PHONE_UNDERSTANDING = 342
internal const val EV_REMOTE_INTERACTION_COMPLETE = 360
internal const val EV_ICA_TRANSPORT_ACK = 378
internal const val EV_TTS_START_INFO = 388
internal const val EV_TTS_END_INFO = 389
internal const val EV_KEEP_AIR_SESSION_ALIVE = 392
// ExternalTranscriptionRequest {1 interactionId, 2 transcription, 3 deviceContext, 4 handwriting}: words typed or written.
internal const val EV_EXTERNAL_TRANSCRIPTION_REQUEST = 341
// CarbonCrossSurfaceMessage: the glasses' tool registry sync, sent at connect while their developer mode is on.
internal const val EV_CARBON_CROSS_SURFACE = 396
// The glasses' own tools and intents, run for a Display turn (see GlassesTools.kt).
internal const val EV_REMOTE_INTENT_REQUEST = 380
internal const val EV_REMOTE_INTENT_RESPONSE = 381
internal const val EV_MCP_REQUEST = 311
internal const val EV_MCP_RESPONSE = 312
internal const val EV_MCP_REQUEST_ACK = 387

/** The glasses' name for a NetEvent id. */
internal fun eventName(id: Int): String = EVENT_NAMES[id] ?: "event $id"

private val EVENT_NAMES: Map<Int, String> by lazy {
    val text = resourceBytes("events.tsv")?.decodeToString() ?: return@lazy emptyMap()
    text.lineSequence().mapNotNull { line -> line.split('\t').takeIf { it.size == 2 }?.let { it[0].toInt() to it[1] } }.toMap()
}

internal const val REPLY_INTENT = "IN:GET_WEATHER"

/**
 * svc28 SNIntent (2300) for the Display's typed-question receiver in SystemUI: {1 action, 2 {1 "text_query", 5 text}}.
 * svc28 sends an action it does not name on as a broadcast, the data as its extras.
 */
internal fun textQueryIntent(text: String): ByteArray = SnApp.intent(TEXT_QUERY_ACTION, listOf(SnApp.data(TEXT_QUERY_KEY, text)))

private const val TEXT_QUERY_ACTION = "com.meta.smartglass.app.systemui.assistant.ACTION_TEXT_QUERY_OVERLAY"
private const val TEXT_QUERY_KEY = "text_query"

/**
 * The svc15 carrier. Field 4 must be I64: written as I32 the glasses discard the whole event
 * without a word.
 */
internal fun netEvent(eventId: Int, body: ByteArray): ByteArray =
    ThriftWriter().i32(1, eventId).str(2, body).bool(3, false).i64(4, body.size.toLong()).bool(11, false).done()

internal const val SERVER_HOST = "prod.facebookvirtualassistant.com"

/** How the server answers a new interaction: created, then connected twice. */
internal fun serverHello(id: String): List<Pair<Int, ByteArray>> = listOf(
    EV_MWA_INTERACTION_CREATION_SUCCESS to ThriftWriter().str(1, id).bool(2, true).bool(3, false)
        .str(4, Uuid.random().toString().uppercase()).str(5, SERVER_HOST)
        .str(6, "ble").str(10, "${currentTimeMillis()}-${Uuid.random()}").bool(11, false).bool(13, true).bool(14, false).done(),
    EV_SERVER_CONNECTION_STATUS to ThriftWriter().str(1, id).bool(2, false).bool(3, false).i32(4, 1).bool(7, false).done(),
    EV_SERVER_CONNECTION_STATUS to ThriftWriter().str(1, id).bool(2, true).bool(3, false).i32(4, 2).done(),
)

/**
 * PredefinedIntentRequest {2 intent, 4 slots, 5 domain, 6 interaction} for a ringing call. A slot is JSON: the caller as a
 * PersonEntity, whose provider 3 is the phone's own line. The glasses choose the words, in their language.
 */
internal fun incomingCall(id: String, name: String, number: String, known: Boolean): ByteArray {
    val caller = JSONObject().put("name", name).put("provider", 3).put("isKnownContact", known)
    if (number.isNotEmpty()) caller.put("providerSpecificContactID", number)
    val slots = mapOf("SL:CONTACT" to caller.toString(), "SL:CALL_MODALITY" to "\"AUDIO\"")
    return ThriftWriter().str(2, "IN:INCOMING_CALL").strings(4, slots).str(5, "calling").str(6, id).done()
}

internal class NetEvent(val id: Int, val body: ByteArray)

/** A NetEvent's id and body, inflating a compressed body. */
internal fun parseNetEvent(blob: ByteArray): NetEvent {
    val f = Thrift.loads(blob)
    var body = f[2].asBytes()
    if (f[3] == true && body.isNotEmpty()) {
        body = runCatching { inflate(body) }.getOrDefault(body)
    }
    return NetEvent((f[1] as? Long)?.toInt() ?: -1, body)
}

/** The Thrift reader turns valid UTF-8 into a String; a valid string re-encodes to the same bytes. */
internal fun Any?.asBytes(): ByteArray = when (this) {
    is ByteArray -> this
    is String -> encodeToByteArray()
    else -> ByteArray(0)
}

internal fun Any?.asText(): String = when (this) {
    is String -> this
    is ByteArray -> decodeToString()
    else -> ""
}

@Suppress("UNCHECKED_CAST")
internal fun Any?.asStruct(): Map<Int, Any?> = this as? Map<Int, Any?> ?: emptyMap()

/**
 * The answer struct: a real VARM the glasses accepted, with our strings spliced in. The capture's place and its
 * request and interaction ids were replaced in the file with neutral ones of the same shape.
 * Splicing keeps every other byte; re-encoding it would change integer widths.
 */
internal fun varm(
    interactionId: String,
    transcript: String,
    text: String,
    onGlasses: Boolean = false,
    voiceId: String? = null,
    card: Boolean = false,
): ByteArray {
    val raw = checkNotNull(resourceBytes("varm_template.bin")) { "varm_template.bin is missing" }
    val old = Thrift.loads(raw)
    val server = old[1].asStruct()
    val mapping = HashMap<String, ByteArray>()
    mapping[old[8].asText()] = interactionId.encodeToByteArray()
    server[2].asStruct()[1].asText().takeIf { it.isNotEmpty() }?.let { mapping[it] = (transcript.ifEmpty { text }).encodeToByteArray() }
    val answer = (server[3] as? List<*>)?.firstOrNull().asStruct()[2].asStruct()[1].asText()
    if (answer.isNotEmpty()) mapping[answer] = text.encodeToByteArray()
    // Field 13 is speakRequestVoiceId ("en_US.58" when captured).
    if (onGlasses && !voiceId.isNullOrEmpty()) old[13].asText().takeIf { it.isNotEmpty() }?.let { mapping[it] = voiceId.encodeToByteArray() }
    val spliced = Thrift.replaceStrings(raw, mapping)
    if (!onGlasses) return if (card) Thrift.setBool(spliced, 24, true) else spliced
    // No audio follows: streamingBackTts (6) and isUsingPartialResponseStreaming (14) go false; ev60 then carries the text.
    val quiet = listOf(6, 14).fold(spliced) { b, field -> Thrift.setBool(b, field, false) }
    // expectedUxTemplate (24) tells the glasses a card is coming in ev60.
    return if (card) Thrift.setBool(quiet, 24, true) else quiet
}

/**
 * A simple card for a Display, as ev60's onDeviceUxMessage carries it: base64 of a compact AssistantTemplate
 * (type 0, a SimpleTemplate inside). The Display throws on a template without hideAfterMs.
 */
internal fun answerCard(text: String): String {
    // The dialog card shows its title only, in a scrolling block: the answer. The Display shows the question itself.
    val simple = ThriftWriter().str(1, text).done()
    val hideAfterMs = (8_000L + 60L * text.length).coerceAtMost(30_000L)
    val template = ThriftWriter().i32(1, 0).str(2, simple).str(9, text).i64(10, hideAfterMs).done()
    return Base64.encode(template)
}

/**
 * ev60 MwaVoiceInteractionComplete, which ends the turn: ttsMessage, fulfillment type 1 (server), requiresAnswer when
 * they should listen for a reply, shouldSmartFollowUp (11) when they may listen for another question. With [streamed]
 * false the glasses speak the text themselves; true marks it as already played from the stream (7 and 8).
 * Status 1000 is success. A [card] goes in onDeviceUxMessage (field 27) for the Display to draw.
 */
internal fun interactionComplete(
    interactionId: String, text: String, expectsAnswer: Boolean = false, followUp: Boolean = false, card: String? = null,
    streamed: Boolean = false,
): ByteArray {
    var result = ThriftWriter().str(1, text).i32(2, 1).bool(3, expectsAnswer).bool(4, false).bool(7, streamed).bool(8, streamed)
        .bool(11, followUp)
    if (card != null) {
        val ux = ThriftWriter().listOfBinaries(1, listOf(card.encodeToByteArray())).str(2, interactionId).done()
        result = result.struct(27, ux)
    }
    return ThriftWriter().str(1, interactionId).i32(2, 1000).str(3, "").struct(4, result.done()).done()
}
