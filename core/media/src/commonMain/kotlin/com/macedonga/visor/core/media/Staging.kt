package com.macedonga.visor.core.media

import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.core.protocol.currentTimeMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** What a capture's pieces say of it while they wait, kept beside them as meta.json. */
class StagedMeta(val type: CaptureType, val takenAt: Long, val landscape: Boolean, val steadiness: Int) {

    fun json(): String = "{\"type\":\"${type.name}\",\"takenAt\":$takenAt,\"landscape\":$landscape,\"steadiness\":$steadiness}"

    companion object {
        fun parse(text: String): StagedMeta {
            fun value(key: String) = Regex("\"$key\":\"?([^\",}]+)").find(text)?.groupValues?.get(1)
            return StagedMeta(
                CaptureType.valueOf(checkNotNull(value("type")) { "no type" }),
                checkNotNull(value("takenAt")?.toLongOrNull()) { "no time" },
                value("landscape") == "true",
                value("steadiness")?.toIntOrNull() ?: 0,
            )
        }
    }
}

/**
 * Gathers each capture's files as they land, in any order, in a folder of its own under [root], and hands the folder
 * to [finish] once the photo or video and what goes with it are here. Finishing takes seconds, so it runs on a queue
 * of its own and never holds up what is still arriving.
 */
class Staging(
    private val root: DiskFile,
    /** Whether the capture with this handle is on the phone already. */
    private val isKept: (String) -> Boolean,
    private val say: (String) -> Unit,
    /** A capture that could not be saved, and why. Its pieces stay for the next try. */
    private val onFailed: (String, String) -> Unit,
    /** Makes what the phone keeps from a capture's folder, and removes the folder. */
    private val finish: (DiskFile) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<() -> Unit>(Channel.UNLIMITED)
    private val monitor = Monitor()

    init {
        scope.launch { for (task in queue) task() }
    }

    /** Keeps [file], one of [capture]'s assets; queues the capture when it was the last piece. */
    fun take(capture: Capture, assetId: String, file: DiskFile): Unit = monitor.locked {
        val name = partName(capture, assetId) ?: return@locked
        val dir = DiskFile(root, capture.handle).apply { mkdirs() }
        file.moveOver(DiskFile(dir, name))
        DiskFile(dir, META).put(
            StagedMeta(capture.type, capture.takenAtMillis ?: currentTimeMillis(), capture.landscape, capture.steadiness).json(),
        )
        if (capture.wanted.mapNotNull { partName(capture, it.id) }.any { !DiskFile(dir, it).exists() }) return@locked
        queue.trySend { safely(dir) }
    }

    /** Whether [handle]'s photo or video is here: it is saved when the rest come, or by [saveStragglers] without them. */
    fun hasMain(handle: String): Boolean = DiskFile(DiskFile(root, handle), MAIN).exists()

    /** Saves whatever has its photo or video and nothing new for [olderThanMs]; one still missing it waits, up to [STALE_MS]. */
    fun saveStragglers(olderThanMs: Long) {
        queue.trySend {
            val now = currentTimeMillis()
            for (dir in root.children()) {
                if (now - dir.lastModified() < olderThanMs) continue
                when {
                    DiskFile(dir, MAIN).exists() -> safely(dir)
                    // A piece that came after its capture was already saved.
                    isKept(dir.getName()) -> dir.removeAll()
                    now - dir.lastModified() > STALE_MS -> dir.removeAll()
                }
            }
        }
    }

    private fun safely(dir: DiskFile) {
        if (!dir.isDirectory()) return
        runCatching { finish(dir) }.onFailure {
            say("Could not save ${dir.getName().take(8)}: ${it.message}")
            onFailed(dir.getName(), it.message ?: it::class.simpleName.orEmpty())
        }
    }

    companion object {
        /** A capture's pieces by name: the photo or video, a live photo's clip, the two sensor logs, and [StagedMeta]. */
        const val MAIN = "main"
        const val MOTION = "motion"
        const val IMU = "imu"
        const val FRAMES = "frames"
        const val META = "meta.json"
        private const val STALE_MS = 7 * 24 * 3_600_000L

        private fun partName(capture: Capture, assetId: String): String? = when (assetId) {
            capture.main?.id -> MAIN
            capture.motion?.id -> MOTION
            capture.imu?.id -> IMU
            capture.frames?.id -> FRAMES
            else -> null
        }
    }
}
