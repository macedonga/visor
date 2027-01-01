package com.macedonga.visor.core.media

import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.core.protocol.currentTimeMillis
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import platform.Foundation.NSTemporaryDirectory

/**
 * Where the stream goes on an iPhone besides the screen: the replay ring always, an MP4 while recording, an RTMP
 * server while broadcasting, the speaker while [listening]. What is saved goes into Visor's gallery, [folder], with a
 * copy in Photos.
 */
actual class LiveOutputs(private val folder: CaptureFolder) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Monitor()
    private val replayLock = Mutex()
    private val recordLock = Mutex()

    actual val replay = ReplayRing(LiveSettings().replaySeconds * 1_000_000L)
    val broadcast = Broadcast(scope)

    private val _recording = MutableStateFlow<RecordingState?>(null)
    val recording: StateFlow<RecordingState?> = _recording.asStateFlow()

    actual val holdsSize: Boolean get() = recording.value != null || broadcast.running

    /** The name in the gallery of the last thing saved; a video or a photo. */
    private val _saved = MutableStateFlow<String?>(null)
    val saved: StateFlow<String?> = _saved.asStateFlow()

    /** Hears why Photos did not take a copy. */
    var note: (String) -> Unit = {}

    private var mp4: Mp4Writer? = null
    @Volatile var config: ByteArray? = null
        private set
    @Volatile var aac: AacFormat? = null
        private set

    private var speaker: AacSpeaker? = null

    /** The glasses' microphones in the iPhone's speaker. */
    @Volatile
    var listening = false
        set(value) {
            field = value
            lock.locked { speaker?.listening = value }
        }

    actual fun onConfig(next: ByteArray) {
        config = next
        replay.config(next)
    }

    actual fun onAudioFormat(format: AacFormat) {
        if (aac?.asc?.contentEquals(format.asc) == true) return
        aac = format
        lock.locked {
            speaker?.release()
            speaker = runCatching { AacSpeaker(format) }.getOrNull()?.also { it.listening = listening }
        }
    }

    actual fun onVideo(input: VideoFrame) {
        val frame = VideoFrame(input.seq, rebase(input.ptsUs), input.data, input.arrivedNs, input.codec)
        replay.add(frame)
        lock.locked { mp4?.let { r -> runCatching { r.video(frame) } } }
        broadcast.video(frame)
    }

    actual fun onAudio(input: AudioPacket) {
        val packet = AudioPacket(input.ptsUs + shift, input.data)
        replay.add(packet)
        lock.locked { mp4?.let { r -> runCatching { r.audio(packet) } } }
        broadcast.audio(packet)
        if (listening) lock.locked { speaker }?.feed(input)
    }

    // A restarted stream starts its clock again; everything downstream wants one clock that only goes forward.
    @Volatile private var shift = 0L
    private var lastIn = -1L
    private var lastOut = -1L

    private fun rebase(pts: Long): Long {
        if (lastIn >= 0 && (pts <= lastIn || pts - lastIn > JUMP_US)) shift = lastOut + FRAME_US - pts
        lastIn = pts
        lastOut = pts + shift
        return lastOut
    }

    /** Starts writing an MP4 from the next keyframe. */
    suspend fun startRecording(): RecordStart = recordLock.withLock {
        withContext(Dispatchers.IO) {
            val c = config ?: return@withContext RecordStart.NOT_READY
            if (lock.locked { mp4 } != null) return@withContext RecordStart.STARTED
            val now = currentTimeMillis()
            val r = runCatching { Mp4Writer(spare("Visor_$now.mp4"), c, aac, realTime = true) }.getOrNull()
                ?: return@withContext RecordStart.FAILED
            lock.locked { mp4 = r }
            _recording.value = RecordingState(now)
            RecordStart.STARTED
        }
    }

    /** Closes the recording and keeps it: its name in the gallery, or null when it held nothing. */
    suspend fun stopRecording(): String? = recordLock.withLock {
        withContext(Dispatchers.IO) {
            val since = _recording.value?.since ?: currentTimeMillis()
            // Taken under the lock: no frame is on its way into it once it is out.
            val r = lock.locked { mp4.also { mp4 = null } } ?: return@withContext null
            _recording.value = null
            keep(r, since)
        }
    }

    /** What the replay ring holds, written out as its own video. Null if there was nothing to save; throws if the phone refused the file. */
    suspend fun saveReplay(): String? = replayLock.withLock {
        withContext(Dispatchers.IO) {
            val held = replay.take() ?: return@withContext null
            val duration = (held.video.last().ptsUs - held.video.first().ptsUs) / 1000
            val takenAt = currentTimeMillis() - duration
            val r = Mp4Writer(spare("Visor_${takenAt}_replay.mp4"), held.config, aac.takeIf { held.audio.isNotEmpty() }, realTime = false)
            // Interleaved by time, as the writer prefers. A failed write keeps what came before it.
            runCatching {
                var a = 0
                for (frame in held.video) {
                    while (a < held.audio.size && held.audio[a].ptsUs <= frame.ptsUs) r.audio(held.audio[a++])
                    r.video(frame)
                }
            }
            keep(r, takenAt)
        }
    }

    private val _keeping = MutableStateFlow(0)

    /** Videos being finished and kept now. */
    val keeping: StateFlow<Int> = _keeping.asStateFlow()

    // A finished video into Photos and then the gallery.
    private suspend fun keep(r: Mp4Writer, takenAt: Long): String? {
        _keeping.update { it + 1 }
        try {
            if (!r.finish()) return null
            return keep(r.file, video = true, takenAt)
        } finally {
            _keeping.update { it - 1 }
        }
    }

    private suspend fun keep(file: DiskFile, video: Boolean, takenAt: Long): String? {
        // Photos copies the file, so it goes first; the gallery then takes the file itself.
        val why = suspendCancellableCoroutine { waiting -> copyToPhotos(file, video, takenAt) { waiting.resume(it) } }
        if (why != null) note("Photos did not take ${file.getName()}: $why")
        val name = folder.add(file.getPath(), takenAt)
        if (name == null) file.delete()
        _saved.value = name ?: return null
        return name
    }

    /** The picture now, decoded from the ring and saved as a photo. */
    suspend fun saveFrame(): String? {
        val jpeg = replay.lastPicture()?.let { frameJpeg(it, quality = 95) } ?: return null
        return savePhoto(jpeg, currentTimeMillis())
    }

    /** A photo into the gallery and Photos: a JPEG from the screen, or the glasses' own HEIC. */
    suspend fun savePhoto(bytes: ByteArray, takenAt: Long, heic: Boolean = false): String? = withContext(Dispatchers.IO) {
        val file = spare("Visor_$takenAt" + if (heic) ".heic" else ".jpg")
        val written = runCatching { FileSink(file).run { write(bytes); close() } }.isSuccess
        if (!written) {
            file.delete()
            return@withContext null
        }
        keep(file, video = false, takenAt)
    }

    // A file of its own to write into before it is kept.
    private fun spare(name: String) = DiskFile(NSTemporaryDirectory() + name)

    /** The person stopped the stream: a recording in progress is closed and kept, a broadcast ends. */
    actual fun onStreamEnded() {
        scope.launch { stopRecording() }
        broadcast.stop()
    }

    /** A new stream: the ring starts empty. */
    actual fun onStreamStarted() {
        replay.clear()
        // The last stream's sound: this one may have none, and an MP4 with an empty sound track does not finish.
        aac = null
    }

    private companion object {
        const val JUMP_US = 3_000_000L
        const val FRAME_US = 33_000L
    }
}
