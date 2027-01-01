package com.macedonga.visor.core.session

import com.macedonga.visor.core.protocol.AirShieldCipher
import com.macedonga.visor.core.protocol.AuthenticationException
import com.macedonga.visor.core.protocol.Ecdh
import com.macedonga.visor.core.protocol.EnableEncryption
import com.macedonga.visor.core.protocol.EndLinkSetup
import com.macedonga.visor.core.protocol.FrameCrypto
import com.macedonga.visor.core.protocol.FrameType
import com.macedonga.visor.core.protocol.Framing
import com.macedonga.visor.core.protocol.HandshakeBinding
import com.macedonga.visor.core.protocol.Header
import com.macedonga.visor.core.protocol.Kdf
import com.macedonga.visor.core.protocol.LinkSetupMsgType
import com.macedonga.visor.core.protocol.LinkUuid
import com.macedonga.visor.core.protocol.RequestEncryption
import com.macedonga.visor.core.protocol.ServiceId
import com.macedonga.visor.core.protocol.secureRandomBytes
import com.macedonga.visor.core.transport.SduFraming
import com.macedonga.visor.core.transport.Transport
import kotlin.concurrent.Volatile
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** RequestEncryption and EndLinkSetup ride the secure variant of channel 1, bit 15 set. */
internal const val LINK_SETUP_CHANNEL = 0x8001

/** The handshake did not complete. */
class HandshakeException(message: String) : Exception(message)

/**
 * SecureLink: the AirShield handshake plus the per-direction frame cipher. The cipher belongs to the session, not to
 * the transport: after a link switch both sides go on with the first link's cipher on the other link.
 */
class SecureLink(
    private val transport: Transport,
    /** The EncryptionParameters this side announces. */
    private val parameters: Int = Kdf.ALL,
    /** Hold back our EnableEncryption until the peer's request, and answer with what both support, as Meta's app does. */
    private val waitsForOffer: Boolean = false,
) {

    /** The parameters of this link's keys and frames: [parameters], less what the peer lacks when this side waits for its offer. */
    private var agreed = parameters

    private val multiplexed get() = agreed and Kdf.MULTIPLEXED != 0

    private val txMutex = Mutex()

    private var txCrypto: FrameCrypto? = null
    private var rxCrypto: FrameCrypto? = null

    /** DATA frames that arrived during the handshake, handled after [open] returns. */
    private val pending = ArrayDeque<ByteArray>()

    /** Channel binding material for the svc36 exchange. Null until [open] succeeds. */
    var binding: HandshakeBinding? = null
        private set

    /** The code of the last skipped COMMAND frame. */
    var lastCommand: Int? = null
        private set

    /** What the glasses sent in the handshake, one line. Empty until [open] succeeds. */
    var handshake: String = ""
        private set

    /** The AirShield version of the peer's RequestEncryption; 0 until [open] succeeds. */
    var peerAirshieldVersion: Int = 0
        private set

    /**
     * What to announce to this peer: what it offers, when its frames or keys are not today's. Such a peer answers
     * nothing on a link that announced more, or ends it, so the link has to be opened again. Known once [open] succeeds.
     */
    var suited: Int = parameters
        private set

    /** This link speaks the peer's AirShield. */
    val matched: Boolean get() = suited == parameters

    /**
     * Takes the frames of relay sub-streams (ids 1 to 63) whole, header byte included: they belong to a session the
     * peer runs with another device through this phone, which this link neither seals nor reads. Null drops them.
     */
    @Volatile
    var substreams: ((ByteArray) -> Unit)? = null

    /** DATA frames [open] queued; [receive] unseals these first. */
    private var handshakeQueued = 0

    /** DATA frames unsealed so far, numbered from 0. */
    private var unsealed = 0

    /** Run the AirShield handshake and install the per-direction frame ciphers. */
    suspend fun open() {
        // Firmware that offers less than all sends no version either (#152, #286).
        val version = if (parameters == Kdf.ALL) OUR_VERSION else 0
        val keyPair = Ecdh.generateEphemeral()
        val myPublic = keyPair.publicKey64
        val myChallenge = bytes(16)
        val mySeed = bytes(32)
        val myIv = bytes(16)
        // The per-direction random preamble seq, unsigned 32-bit.
        val mySeq = bytes(4).foldIndexed(0L) { i, acc, b -> acc or ((b.toLong() and 0xFF) shl (8 * i)) }

        sendLinkSetup(
            LINK_SETUP_CHANNEL,
            LinkSetupMsgType.REQUEST_ENCRYPTION,
            RequestEncryption(publicKey = myPublic, challenge = myChallenge, supportedParameters = parameters, airshieldVersion = version).encode(),
        )
        suspend fun enable() = sendLinkSetup(
            ENABLE_CHANNEL,
            LinkSetupMsgType.ENABLE_ENCRYPTION,
            EnableEncryption(publicKey = myPublic, seed = mySeed, iv = myIv, base = mySeq, parameters = agreed).encode(),
        )
        if (!waitsForOffer) enable()

        var peerRequest: RequestEncryption? = null
        var peerEnable: EnableEncryption? = null
        for (attempt in 0 until HANDSHAKE_READS) {
            val sdu = transport.receive()
            if (multiplexed && sdu.isNotEmpty() &&
                (sdu[0].toInt() and Framing.TYPE_MASK) == FrameType.DATA.value
            ) {
                // An early encrypted frame. Handle it after open() returns.
                pending.addLast(sdu)
                continue
            }
            val info = Header.parse(sdu)
            val payload = sdu.copyOfRange(info.headerLen, sdu.size)
            when (info.messageType) {
                LinkSetupMsgType.REQUEST_ENCRYPTION.value -> {
                    val offer = RequestEncryption.decode(payload)
                    if (waitsForOffer && peerRequest == null) {
                        if (offer.hasSupportedParameters) agreed = parameters and offer.supportedParameters
                        enable()
                    }
                    peerRequest = offer
                }

                LinkSetupMsgType.ENABLE_ENCRYPTION.value ->
                    peerEnable = EnableEncryption.decode(payload)
            }
            if (peerRequest != null && peerEnable != null) break
        }

        handshakeQueued = pending.size
        val request = peerRequest
        val enable = peerEnable
        if (request == null || enable == null) {
            throw HandshakeException(
                "handshake: missing RequestEncryption / EnableEncryption from peer",
            )
        }
        suited = when {
            waitsForOffer -> parameters
            !request.hasSupportedParameters || request.supportedParameters and FORMAT == FORMAT -> Kdf.ALL
            else -> request.supportedParameters and Kdf.ALL
        }
        // Only DATA and COMMAND frames follow, and a COMMAND shares DataX's bit 7: a relay's commands would unframe the link.
        transport.handshakeDone(if (multiplexed) SduFraming.FRAMED else SduFraming.UNTYPED)

        val secret = Ecdh.computeSharedSecret(keyPair.privateKey, enable.publicKey)

        binding = HandshakeBinding(
            glChallenge = request.challenge,
            mySeed = mySeed,
            glReqPub = request.publicKey,
            myPub = myPublic,
        )

        // What both ends support is what the link uses: the band offers 27, no Multikey.
        val multikey = (agreed and request.supportedParameters and enable.parameters and Kdf.MULTIKEY) != 0
        val directSecret = agreed and Kdf.DIRECT_SECRET != 0
        val signedMethod = agreed and Kdf.SIGNED_METHOD != 0
        // Keep exactly as measured: TX takes the peer's RequestEncryption challenge as nonce and
        // our seed.
        // The quirks of each peer message pick its direction's HKDF info and MAC word, as libairshield does (#80).
        val rxKeys = Kdf.deriveDirectionKeys(secret, myChallenge, enable.seed, enable.iv, multikey = multikey, quirks = enable.quirks, directSecret = directSecret)
        val txKeys = Kdf.deriveDirectionKeys(secret, request.challenge, mySeed, myIv, multikey = multikey, quirks = request.quirks, directSecret = directSecret)
        rxCrypto = FrameCrypto(rxKeys, enable.base.toInt(), quirks = enable.quirks, signedMethod = signedMethod)
        txCrypto = FrameCrypto(txKeys, mySeq.toInt(), quirks = request.quirks, signedMethod = signedMethod)
        handshake = describe(request, enable, multikey)
        peerAirshieldVersion = request.airshieldVersion

        // EndLinkSetup is NOT sent here.
    }

    private fun describe(request: RequestEncryption, enable: EnableEncryption, multikey: Boolean): String {
        val requestParameters = if (request.hasSupportedParameters) request.supportedParameters.toString() else "absent"
        val enableParameters = if (enable.hasParameters) enable.parameters.toString() else "absent"
        return "peer RequestEncryption supportedParameters=$requestParameters ellipticCurve=${request.ellipticCurve} " +
            "quirks=${request.quirks} airshieldVersion=${request.airshieldVersion} keyHints=${request.keyHint.size}; " +
            "peer EnableEncryption parameters=$enableParameters quirks=${enable.quirks} base=${enable.base} " +
            "phasedLinkSetupSupported=${enable.phasedLinkSetupSupported} " +
            "supportedLinkSetupServices=${enable.supportedLinkSetupServices} " +
            "linkSwitchVersionSupported=${enable.linkSwitchVersionSupported}; " +
            "publicKeysEqual=${request.publicKey.contentEquals(enable.publicKey)} multikey=$multikey announced=$parameters agreed=$agreed " +
            "queuedDuringHandshake=$handshakeQueued"
    }

    /** The link uuid this side's EndLinkSetup gave the link: a switch to it names it. */
    val linkUuid: ByteArray = LinkUuid.random()

    /** Send EndLinkSetup as the first encrypted DATA frame: as the main link, or as one kept ready for a switch. */
    suspend fun finishLinkSetup(main: Boolean = true) {
        val state = if (main) EndLinkSetup.MAIN else EndLinkSetup.READY
        val body = EndLinkSetup.encode(state = state, streamUuid = LinkUuid.random(), linkUuid = linkUuid)
        val sdu = Header.build(
            channelId = LINK_SETUP_CHANNEL,
            dataLen = body.size,
            serviceId = null,
            messageType = LinkSetupMsgType.END_LINK_SETUP.value,
        ) + body
        sealAndSend(sdu)
    }

    suspend fun send(plaintext: ByteArray) = sealAndSend(plaintext)

    /** Send a relay sub-stream frame as it is, between whole messages of this link's own stream. */
    suspend fun sendRaw(sdu: ByteArray) {
        txMutex.withLock { withContext(NonCancellable) { txTransport.send(sdu) } }
    }

    // Where sealed frames go: this link's transport, or another link's after a switch.
    @Volatile
    private var txTransport: Transport = transport

    /** Send every later frame on [to], sealed under this link's cipher. */
    fun moveTx(to: Transport) {
        txTransport = to
    }

    /** The next frame on this link's own transport, those the handshake held back first. */
    suspend fun nextSdu(): ByteArray = pending.removeFirstOrNull() ?: transport.receive()

    /** The plaintext of [sdu] under this link's cipher, from whichever transport carried it; null for a COMMAND frame. */
    fun open(sdu: ByteArray): ByteArray? {
        val crypto = checkNotNull(rxCrypto) { "link not open" }
        if (!multiplexed) return unseal(crypto, 0, sdu)
        val frame = Framing.unpack(sdu)
        if (frame.streamId != 0) {
            substreams?.invoke(sdu)
            return null
        }
        if (frame.type != FrameType.DATA.value) {
            lastCommand = frame.body.firstOrNull()?.toInt()?.and(0xFF)
            return null
        }
        return unseal(crypto, frame.streamId, frame.body)
    }

    /** The next DATA frame's plaintext on this link's own transport. */
    suspend fun receive(): ByteArray {
        while (true) open(nextSdu())?.let { return it }
    }

    /** Unseal the next DATA frame; a failed check names the frame and whether the handshake queued it. */
    private fun unseal(crypto: FrameCrypto, stream: Int, body: ByteArray): ByteArray {
        val index = unsealed++
        try {
            return crypto.unseal(body)
        } catch (error: AuthenticationException) {
            val origin = if (index < handshakeQueued) "queued during the handshake" else "after the handshake"
            throw AuthenticationException("${error.message} (frame $index, stream $stream, $origin)", error)
        }
    }

    /** A link setup message: a DataX message sent directly as the SDU, no AirShield byte. */
    private suspend fun sendLinkSetup(
        channelId: Int,
        messageType: LinkSetupMsgType,
        protobuf: ByteArray,
    ) {
        // The serviceId tag goes on the first message of the exchange only, per the capture.
        val serviceId =
            if (messageType == LinkSetupMsgType.REQUEST_ENCRYPTION) ServiceId.LINK_SETUP.value
            else null
        val sdu = Header.build(
            channelId = channelId,
            dataLen = protobuf.size,
            serviceId = serviceId,
            messageType = messageType.value,
        ) + protobuf
        txMutex.withLock { transport.send(sdu) }
    }

    /**
     * Seal and send under one lock, and without a cancellation point between them. A message longer than one frame
     * runs on into the next frames, as the glasses send theirs; the lock keeps another message out of the middle.
     */
    private suspend fun sealAndSend(plaintext: ByteArray) {
        txMutex.withLock {
            val crypto = checkNotNull(txCrypto) { "link not open" }
            withContext(NonCancellable) {
                var at = 0
                do {
                    var end = minOf(plaintext.size, at + FRAME_PLAINTEXT)
                    // As the glasses do: a last byte that would be taken for a pad goes in a frame of its own.
                    if (AirShieldCipher.endsLikePad(plaintext.copyOfRange(at, end))) end--
                    val sealed = crypto.seal(plaintext.copyOfRange(at, end))
                    // Framing.pack adds the 0x40 type byte: [0x40][8B tag][1B blockCount][ct].
                    txTransport.send(if (multiplexed) Framing.pack(FrameType.DATA, 0, sealed) else sealed)
                    at = end
                } while (at < plaintext.size)
            }
        }
    }

    private fun bytes(n: Int) = secureRandomBytes(n)

    private companion object {
        const val ENABLE_CHANNEL = 0x0001

        /** How many frames [open] will read while waiting for the peer's two messages. */
        const val HANDSHAKE_READS = 8

        const val OUR_VERSION = 16

        /** The parameters that decide the keys and the frames. A peer without Multikey alone takes a link that announced it. */
        const val FORMAT = Kdf.MULTIPLEXED or Kdf.SIGNED_METHOD or Kdf.DIRECT_SECRET

        /** The most one frame holds: 256 blocks, less the pad's one byte at least. */
        const val FRAME_PLAINTEXT = 256 * 16 - 1
    }
}

/**
 * [transport] connected and its AirShield handshake done within [millis]. Glasses that turn out to speak another
 * AirShield than the one [parameters] announce are connected to once more, in theirs. A peer that does not come back
 * well from a closed link, as a Neural Band in pairing mode (#286), is opened with [waitsForOffer]: one connection does.
 */
suspend fun openSecureLink(
    transport: Transport,
    parameters: Int,
    millis: Long,
    what: String,
    waitsForOffer: Boolean = false,
    onConnected: () -> Unit = {},
): SecureLink {
    var announced = parameters
    repeat(2) { round ->
        transport.connect()
        onConnected()
        val link = SecureLink(transport, announced, waitsForOffer)
        withLinkDeadline(transport, millis, what) { link.open() }
        if (link.matched || round == 1) return link
        announced = link.suited
        transport.close()
        delay(REOPEN_MILLIS)
    }
    error("unreachable")
}

/** The glasses get this long to let go of a closed link before the next. */
private const val REOPEN_MILLIS = 1_000L
