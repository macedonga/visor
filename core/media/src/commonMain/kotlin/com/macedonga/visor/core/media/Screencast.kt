package com.macedonga.visor.core.media

import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.core.protocol.Wire
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.session.ServiceData
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// The MobileConfig switch the glasses check before they run the screencast service.
const val SCREENCAST_FLAG = "hn_demos.enable_hn_screencast"

enum class ScreencastPhase { IDLE, STARTING, LIVE, FAILED }

enum class ScreencastFault { NOT_CONNECTED, NOT_READ, NO_FLAG, FLAG_NOT_SENT, NEEDS_RESTART, NO_WIFI, NO_ANSWER, ASLEEP, GLASSES_TIMEOUT, UNKNOWN }

data class ScreencastState(val phase: ScreencastPhase = ScreencastPhase.IDLE, val fault: ScreencastFault? = null, val detail: String = "")

/** One whole H.264 frame, its parameter sets in band. [flags] are MediaCodec's: key frame, codec config. */
class ScreencastFrame(val timestampMs: Long, val flags: Int, val data: ByteArray) {
    val key get() = flags and FLAG_KEY != 0
    val config get() = flags and FLAG_CONFIG != 0

    companion object {
        const val FLAG_KEY = 1
        const val FLAG_CONFIG = 2
    }
}

/**
 * The Display's own screen, streamed to the phone on svc23463 and driven on svc23464, over Wi-Fi as the Meta app runs
 * it: the manager opened and answered, then the encoder settings and their answer, then the frames opened. The service
 * is started by the glasses' init on the MobileConfig switch's sysprop, so a new switch needs the glasses restarted.
 */
class Screencast(private val connection: GlassesConnection, private val config: GlassesConfig, private val live: LiveStream) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(ScreencastState())
    val state: StateFlow<ScreencastState> = _state.asStateFlow()

    private val _frames = MutableSharedFlow<ScreencastFrame>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val frames: SharedFlow<ScreencastFrame> = _frames.asSharedFlow()

    private var job: Job? = null
    private val lock = Monitor()
    @Volatile private var answer: CompletableDeferred<Pair<Boolean, Int>>? = null
    @Volatile private var stopping = CompletableDeferred<Unit>()

    // The frame being assembled: its time, flags and the chunks still owed.
    private var timestamp = 0L
    private var flags = 0
    private var chunksLeft = 0
    private var frame = ByteRun()

    init {
        scope.launch { connection.serviceData.collect { onData(it) } }
    }

    /** Switch the glasses' screencast on and wait for their answer; the state says how it went. */
    fun start() = lock.locked {
        val phase = _state.value.phase
        if (phase == ScreencastPhase.STARTING || phase == ScreencastPhase.LIVE) return@locked
        _state.value = ScreencastState(ScreencastPhase.STARTING)
        // A stopped run may still be letting Wi-Fi go: this one starts after it.
        val previous = job
        val waited = previous?.isActive == true
        job = scope.launch {
            previous?.join()
            // Bluetooth comes back a few seconds after the Wi-Fi teardown.
            if (waited) withTimeoutOrNull(RELINK_MS) { connection.state.first { it.link == LinkState.READY } }
            run()
        }
    }

    /** Stop the screencast on the glasses and forget the state. */
    fun stop() = lock.locked {
        // Live, the run sends the stop itself and lets Wi-Fi go; still starting, it is cut short.
        if (_state.value.phase != ScreencastPhase.LIVE) job?.cancel()
        stopping.complete(Unit)
        _state.value = ScreencastState()
    }

    private suspend fun run() {
        fun fail(fault: ScreencastFault, detail: String = "") {
            _state.value = ScreencastState(ScreencastPhase.FAILED, fault, detail)
        }
        _state.value = ScreencastState(ScreencastPhase.STARTING)
        if (connection.state.value.link != LinkState.READY) return fail(ScreencastFault.NOT_CONNECTED)
        if (config.state.value.params.isEmpty() && !config.readNow()) return fail(ScreencastFault.NOT_READ)
        val cfg = config.state.value
        if (SCREENCAST_FLAG !in cfg.params) return fail(ScreencastFault.NO_FLAG)
        if (cfg.values[SCREENCAST_FLAG] != true) {
            config.send(mapOf(SCREENCAST_FLAG to true))?.let { return fail(ScreencastFault.FLAG_NOT_SENT, it) }
            return fail(ScreencastFault.NEEDS_RESTART)
        }
        stopping = CompletableDeferred()
        val why = live.overWifi { mux ->
            coroutineScope {
                val listening = launch { live.wifiData.collect { onData(it) } }
                try {
                    // The Meta app waits for the manager's answer to the open, then to the settings, then opens the frames.
                    // An open left unanswered goes on to the settings.
                    val opened = ask(OPEN_MS) { mux.sendOnService(SVC_HN_SCREENCAST_MANAGER, MT_CONTROL, byteArrayOf(0)) }
                    val got = if (opened == null || opened.first) {
                        ask { mux.sendOnService(SVC_HN_SCREENCAST_MANAGER, MT_CONFIGURE, configure()) }
                    } else opened
                    if (got?.first == true) {
                        mux.sendOnService(SVC_HN_SCREENCAST, MT_CONTROL, byteArrayOf(0))
                        _state.value = ScreencastState(ScreencastPhase.LIVE)
                        // A Wi-Fi link that drops ends the mirror as a stop would.
                        val lost = launch { live.wifiLost.first { it }; stopping.complete(Unit) }
                        stopping.await()
                        lost.cancel()
                        when {
                            !live.wifiLost.value -> {
                                mux.sendOnService(SVC_HN_SCREENCAST_MANAGER, MT_CONTROL, byteArrayOf(3))
                                delay(STOP_MS)
                            }
                            _state.value.phase == ScreencastPhase.LIVE -> fail(ScreencastFault.NO_ANSWER)
                            else -> Unit
                        }
                    } else refused(got)
                } finally {
                    listening.cancel()
                }
            }
            null
        }
        if (why != null) fail(ScreencastFault.NO_WIFI, why)
    }

    /**
     * Send, and wait for the manager's answer: success, and why not. A 0xC001 from the glasses also answers, as
     * "not running": the switch is on but the glasses have not started the service since it was set.
     */
    private suspend fun ask(waitMs: Long = ANSWER_MS, send: suspend () -> Unit): Pair<Boolean, Int>? = coroutineScope {
        val reply = CompletableDeferred<Pair<Boolean, Int>>().also { answer = it }
        val absent = launch(start = CoroutineStart.UNDISPATCHED) {
            live.wifiErrors.first { it.serviceId == SVC_HN_SCREENCAST_MANAGER && it.errorId == NOT_RUNNING_STATUS }
            reply.complete(Pair(false, NOT_RUNNING))
        }
        send()
        withTimeoutOrNull(waitMs) { reply.await() }.also {
            absent.cancel()
            answer = null
        }
    }

    private fun refused(got: Pair<Boolean, Int>?) {
        _state.value = ScreencastState(
            ScreencastPhase.FAILED,
            when {
                got == null -> ScreencastFault.NO_ANSWER
                got.second == NOT_RUNNING -> ScreencastFault.NEEDS_RESTART
                got.second == 2 -> ScreencastFault.ASLEEP
                got.second == 3 -> ScreencastFault.GLASSES_TIMEOUT
                else -> ScreencastFault.UNKNOWN
            },
        )
    }

    private fun onData(m: ServiceData) {
        when (m.serviceId) {
            SVC_HN_SCREENCAST_MANAGER -> {
                val reply = runCatching { Wire.parse(m.payload) }.getOrNull() ?: return
                answer?.complete(Pair(reply.varint(1) != 0L, reply.varint(2).toInt()))
            }
            SVC_HN_SCREENCAST -> chunk(m.payload)
        }
    }

    // A 32-byte message opens a frame; every other one is the next chunk of the open frame.
    private fun chunk(p: ByteArray) {
        if (p.size == HEADER_BYTES) {
            timestamp = p.longLe(0)
            flags = p.intLe(8)
            chunksLeft = p.intLe(24)
            frame = ByteRun()
            return
        }
        if (chunksLeft <= 0) return
        frame.write(p)
        if (--chunksLeft == 0) _frames.tryEmit(ScreencastFrame(timestamp, flags, frame.toByteArray()))
    }

    // Five little-endian int32s: bitrate, I-frame interval, 2^profile, 2^level, framerate. These are the Meta app's defaults.
    private fun configure(): ByteArray = intArrayOf(100_000, 1_000_000, 1, 1, 5)
        .flatMap { v -> List(4) { (v ushr (8 * it)).toByte() } }.toByteArray()

    private companion object {
        const val MT_CONTROL = 129
        const val MT_CONFIGURE = 1
        const val HEADER_BYTES = 32
        const val ANSWER_MS = 15_000L
        const val STOP_MS = 300L
        const val OPEN_MS = 3_000L
        const val RELINK_MS = 20_000L
        const val NOT_RUNNING = -1
        const val NOT_RUNNING_STATUS = 0xC001
    }
}

private fun ByteArray.intLe(at: Int): Int =
    (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8) or ((this[at + 2].toInt() and 0xFF) shl 16) or ((this[at + 3].toInt() and 0xFF) shl 24)
