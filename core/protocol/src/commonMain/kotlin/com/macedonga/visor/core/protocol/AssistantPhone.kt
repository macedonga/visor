package com.macedonga.visor.core.protocol

/** svc15 messages about the paired phone, and the iPhone's own: app launch over iAP2 and the glasses' ANCS relay. */
object AssistantPhone {
    const val SERVICE = 15

    /** Phone to glasses, after the init response: [pairedDevice] under [PhoneOs.assistantPairedDevice]. */
    const val PAIRED_DEVICE_IOS = 10
    const val PAIRED_DEVICE_ANDROID = 11

    /** Phone to glasses: launch an iOS app, a bare UTF-8 bundle id. The glasses send iAP2 RequestAppLaunch. */
    const val APP_LAUNCH_REQUEST = 1013

    /** Glasses to phone: empty on success, else the error's name ("Failure", "NotSupported", "NotAvailable"...). */
    const val APP_LAUNCH_RESPONSE = 1014

    /**
     * Phone to glasses, after [PAIRED_DEVICE_IOS]: the companion's bare UTF-8 bundle id. The glasses launch it over
     * iAP2 once the assistant has disconnected, retrying while iAP2 is down.
     */
    const val COMPANION_APP_BUNDLE_ID = 1015

    /** Phone to glasses, empty: start the glasses' own ANCS client, which reads the iPhone's notifications. */
    const val APPLE_NOTIFICATION_SUBSCRIBE = 1520

    /** Glasses to phone after [APPLE_NOTIFICATION_SUBSCRIBE]: each new notification. Format not yet seen on the wire. */
    const val ANCS_NOTIFICATION = 1521

    /** Glasses to phone: a notification's body once read, identifier and message. Format not yet seen on the wire. */
    const val ANCS_MESSAGE = 1522

    /** Phone to glasses, empty, sent right after the paired device. */
    const val PHONE_STATE_SUBSCRIBE = 1523

    /** Phone to glasses on a new channel: InitMessageRequest {1 session, 2 client, 3 endpoint, 4 2}. The answer is 1001. */
    const val INIT_MESSAGE_REQUEST = 1000
    const val INIT_MESSAGE_RESPONSE = 1001

    /** Glasses to phone: {1 seq, 2 inner type, 3 inner payload}, acked with {1 seq} on 9001 or sent again. */
    const val ENVELOPE = 9000
    const val ENVELOPE_ACK = 9001

    /** Glasses to phone: a text that came over MAP, as a bMessage. */
    const val MAP_MESSAGE = 1011

    /** Phone to glasses: a MapMessage for the glasses to send over MAP; the outcome comes on [MAP_SEND_MESSAGE_RESPONSE]. */
    const val MAP_SEND_MESSAGE_REQUEST = 1034
    const val MAP_SEND_MESSAGE_RESPONSE = 1532

    /** Phone to glasses: connect a Bluetooth profile to the phone, [profileConnect]. The answer is 1511. */
    const val BLUETOOTH_PROFILE_CONNECT_REQUEST = 1510
    const val BLUETOOTH_PROFILE_CONNECT_RESPONSE = 1511

    /** Phone to glasses: listen to a Bluetooth feature's state, an int32: [FEATURE_MESSAGING]. */
    const val BLUETOOTH_FEATURE_STATE_LISTEN_REQUEST = 1512

    /** Phone to glasses, empty. */
    const val CALLING_SVC_SUBSCRIBE_STATE = 8000

    /** Profiles for [profileConnect]: phone book access, then message access. */
    const val PROFILE_PBAP = 17L
    const val PROFILE_MAP = 18L

    /** The feature Meta's iPhone app listens to; taken to be messaging from its enum's order. */
    const val FEATURE_MESSAGING = 3

    /** PairedDevice {1 "<ms>-<uuid>"}. Type 11 also clears the stored bundle id, so an iPhone never sends it. */
    fun pairedDevice(millis: Long, uuid: String): ByteArray = Wire.fieldString(1, "$millis-$uuid")

    fun bundleId(id: String): ByteArray = id.encodeToByteArray()

    /** A profile number as Meta's iPhone app sends it: eight bytes, little-endian. */
    fun profileConnect(profile: Long): ByteArray = ByteArray(8) { i -> (profile ushr (8 * i)).toByte() }

    /** What Meta's iPhone app sends after its init response, in this order: 10, 1015 when it has a bundle id, 1512, 8000, 1523, 1520. */
    fun iphoneStart(millis: Long, uuid: String, bundleId: String?): List<Pair<Int, ByteArray>> = listOfNotNull(
        PAIRED_DEVICE_IOS to pairedDevice(millis, uuid),
        bundleId?.let { COMPANION_APP_BUNDLE_ID to bundleId(it) },
        BLUETOOTH_FEATURE_STATE_LISTEN_REQUEST to ByteArray(4) { i -> (FEATURE_MESSAGING ushr (8 * i)).toByte() },
        CALLING_SVC_SUBSCRIBE_STATE to ByteArray(0),
        PHONE_STATE_SUBSCRIBE to ByteArray(0),
        APPLE_NOTIFICATION_SUBSCRIBE to ByteArray(0),
    )

    /** A [APP_LAUNCH_RESPONSE]'s error name, or null when the launch went through. */
    fun appLaunchError(payload: ByteArray): String? = if (payload.isEmpty()) null else payload.decodeToString()
}
