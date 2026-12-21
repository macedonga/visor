package com.macedonga.visor.desktop

import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.Feeds
import com.macedonga.visor.kit.protocol.LiveConfig
import com.macedonga.visor.kit.protocol.LiveKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** How the glasses' live camera is, on this computer. */
sealed interface LiveState {
    data object Off : LiveState

    /** Asked for at [since]: the glasses are bringing their camera up. */
    data class Starting(val since: Long) : LiveState

    /** Pictures come, since [since]: at [rate] frames a second as asked, with the microphones when [audio]. */
    data class On(val codec: String, val width: Int?, val height: Int?, val since: Long, val rate: Int, val audio: Boolean) : LiveState

    /**
     * It ended by itself, for [reason] as the phone gave it: `stopped`, `not_connected`, `timeout`, `link`. Pictures
     * came for [ran] milliseconds, null when none ever did.
     */
    data class Ended(val reason: String, val ran: Long? = null) : LiveState
}

/**
 * The glasses' camera, live, for other programs on this computer. The phone sends the pictures as the glasses encoded
 * them. They go out as they came in a transport stream any program can open, and to the [camera] that programs list.
 */
class LiveCamera(private val phone: Phone, private val camera: Camera, private val scope: CoroutineScope, private val log: (String) -> Unit) {
    private class Chunk(val bytes: ByteArray, val key: Boolean)

    private val _state = MutableStateFlow<LiveState>(LiveState.Off)
    val state: StateFlow<LiveState> = _state.asStateFlow()

    private val _readers = MutableStateFlow(0)

    /** How many programs are reading the stream now. */
    val readers: StateFlow<Int> = _readers.asStateFlow()

    private val open = CopyOnWriteArrayList<Reader>()
    private var job: Job? = null

    /** Asked for or on: the glasses' camera is, or is about to be, filming. */
    val running: Boolean get() = _state.value.let { it is LiveState.Starting || it is LiveState.On }

    /** Whether the phone gives this computer the camera live at all. */
    val served: Boolean get() = (phone.state.value as? LinkState.Connected)?.kit?.feeds?.contains(Feeds.CAMERA_LIVE.name) == true

    @Synchronized
    fun start(config: LiveConfig) {
        if (job?.isActive == true) return
        _state.value = LiveState.Starting(System.currentTimeMillis())
        job = scope.launch { run(config) }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        _state.value = LiveState.Off
        end()
    }

    private suspend fun run(config: LiveConfig) {
        val reason = try {
            watch(config)
            "stopped"
        } catch (e: CancellationException) {
            throw e
        } catch (e: KitException) {
            e.reason ?: e.code.id
        } catch (e: IOException) {
            "link"
        } finally {
            end()
        }
        log("Live: ended, $reason")
        _state.value = LiveState.Ended(reason, (_state.value as? LiveState.On)?.let { System.currentTimeMillis() - it.since })
    }

    private suspend fun watch(config: LiveConfig) = coroutineScope {
        val session = phone.session ?: throw KitException(ErrorCode.NOT_CONNECTED, "No phone", reason = "link")
        val patience = launch {
            delay(START_MS)
            if (_state.value is LiveState.Starting) throw KitException(ErrorCode.TIMEOUT, "No picture", reason = "timeout")
        }
        var mux: Ts? = null
        var sets: ByteArray? = null
        var asc: ByteArray? = null
        var codec = ""
        var size: Pair<Int?, Int?> = null to null
        val out = ByteArrayOutputStream(256 * 1024)
        session.records(Feeds.CAMERA_LIVE, config).collect { (header, bytes) ->
            val video = header.kind == LiveKind.VIDEO
            when {
                video && header.config -> {
                    val hevc = header.codec == Stream.HEVC
                    // New parameter sets mid-way are the Live starting again: the same stream goes on with them.
                    if (mux?.hevc != hevc) mux = Ts(hevc)
                    sets = bytes.takeIf(Ts::startCoded)
                    codec = header.codec
                    size = header.width to header.height
                    camera.begin(hevc, header.width, header.height)
                    (_state.value as? LiveState.On)?.let { _state.value = it.copy(codec = codec, width = size.first, height = size.second) }
                }
                header.config -> asc = bytes
                video -> {
                    val ts = mux ?: return@collect
                    out.reset()
                    if (header.key) {
                        ts.sound = asc != null
                        ts.tables(out)
                    }
                    val unit = Ts.unit(bytes, header.key, sets, ts.hevc)
                    ts.video(out, unit, Ts.ticks(header.ptsUs), header.key)
                    send(Chunk(out.toByteArray(), header.key))
                    camera.picture(unit, header.ptsUs, header.key)
                    if (_state.value is LiveState.Starting) {
                        patience.cancel()
                        log("Live: $codec ${size.first}x${size.second}")
                        _state.value = LiveState.On(codec, size.first, size.second, System.currentTimeMillis(), config.frameRate, config.audio)
                    }
                }
                else -> {
                    val ts = mux?.takeIf { it.sound } ?: return@collect
                    val frame = Ts.adts(asc ?: return@collect, bytes) ?: return@collect
                    out.reset()
                    ts.audio(out, frame, Ts.ticks(header.ptsUs))
                    send(Chunk(out.toByteArray(), false))
                }
            }
        }
        patience.cancel()
    }

    private fun send(chunk: Chunk) {
        for (reader in open) reader.offer(chunk)
    }

    private fun end() {
        for (reader in open) reader.offer(Stream.END)
        camera.end()
    }

    /**
     * Writes the stream to [out] from the next picture a reader can start on, until the Live ends or the reader goes.
     * It returns false at once when the camera is not live.
     */
    fun read(out: OutputStream): Boolean {
        if (!running) return false
        val reader = Reader()
        open += reader
        _readers.update { it + 1 }
        try {
            while (true) {
                val chunk = reader.take()
                if (chunk === Stream.END) return true
                if (chunk == null) {
                    // Nothing for a while: over if the camera is, and otherwise the wait goes on.
                    if (!running) return true
                    continue
                }
                out.write(chunk.bytes)
                out.flush()
            }
        } catch (e: IOException) {
            // The reader went away.
            return true
        } finally {
            open -= reader
            _readers.update { it - 1 }
        }
    }

    private class Reader {
        private val queue = ArrayBlockingQueue<Chunk>(Stream.QUEUE)

        // Until a picture it can start on; and again after it fell behind.
        @Volatile
        private var waiting = true

        fun offer(chunk: Chunk) {
            if (chunk === Stream.END) {
                queue.clear()
                queue.offer(chunk)
                return
            }
            if (waiting) {
                if (!chunk.key) return
                waiting = false
            }
            if (!queue.offer(chunk)) {
                // Too slow for the camera: what it missed is dropped whole, and it goes on from the next such picture.
                queue.clear()
                waiting = true
            }
        }

        fun take(): Chunk? = queue.poll(Stream.WAIT_MS, TimeUnit.MILLISECONDS)
    }

    private object Stream {
        const val HEVC = "video/hevc"
        val END = Chunk(ByteArray(0), false)

        // Pictures and sound waiting for one reader: a few seconds of them.
        const val QUEUE = 512
        const val WAIT_MS = 2_000L
    }

    companion object {
        // The phone gives the glasses a minute and a half to start; a little more than that here.
        const val START_MS = 100_000L
    }
}
