package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.transport.IOException
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** WebRTC on the phone. Authentication stays in Kotlin, outside the local page. */
interface CodexPeer {
    fun send(json: String)
    fun close()
}

internal fun codexPeerPage(): String = checkNotNull(resourceBytes("codex_live.html")).decodeToString()

/** A voice-only call. Neither a tool backend nor Visor's ordinary model takes part. */
internal class CodexLive(
    parent: CoroutineScope,
    private val account: CodexAccount,
    private val login: String,
    private val instructions: String,
    private val playout: LivePlayout,
    private val onFailed: () -> Unit,
) : LiveSession {
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]) + Dispatchers.Default.limitedParallelism(1))
    private val messages = Channel<String>(128)
    private val ready = CompletableDeferred<Unit>()
    private var peer: CodexPeer? = null // Main thread only.
    private val mic = CodexMic(scope) { if (account.current(login)) peer?.send(it) }

    override suspend fun start() {
        check(account.current(login))
        scope.launch {
            try {
                withContext(Dispatchers.Main.immediate) {
                    peer = account.platform.peer { if (!messages.trySend(it).isSuccess) messages.close(IOException("Codex media queue full", null)) }
                }
                listen()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive) fail(e)
            } finally {
                playout.interrupt()
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    peer?.close()
                    peer = null
                }
            }
        }
        scope.launch {
            account.awaitRevocation(login)
            fail(IllegalStateException("Codex account or permission changed"))
        }
        withTimeoutOrNull(20_000) { ready.await() } ?: throw LiveModelSilent("Codex did not open the call")
    }

    private suspend fun listen() {
        var rate = 0
        var started = false
        var burst = Uuid.random().toString()
        for (message in messages) {
            check(account.current(login))
            when {
                message.startsWith("offer:") -> {
                    val answer = account.connect(login, instructions, message.substring(6))
                    val json = JSONObject().put("type", "answer").put("sdp", answer).toString()
                    withContext(Dispatchers.Main.immediate) { if (account.current(login)) peer?.send(json) }
                }
                message.startsWith("rate:") -> rate = message.substring(5).toInt()
                message == "started" -> started = true
                message == "mic" -> mic.ready()
                message.startsWith("pcm:") -> if (rate > 0) {
                    playout.pushAudio(burst, bytesToPcm(Base64.decode(message, 4)), rate, "", "")
                }
                message == "cut" -> playout.interrupt()
                message == "quiet" -> {
                    playout.finishAudio(burst)
                    burst = Uuid.random().toString()
                }
                message == "failed" -> throw IOException("Codex voice disconnected", null)
            }
            if (started && rate > 0 && !ready.isCompleted) ready.complete(Unit)
        }
    }

    private fun fail(error: Exception) {
        if (!ready.completeExceptionally(error)) onFailed()
        close()
    }

    override fun prime(buffered: List<ShortArray>, clipped: Boolean) = mic.prime(buffered, clipped)
    override fun hearPcm16k(samples: ShortArray) = mic.hear(samples)

    override fun close() {
        scope.cancel()
        messages.cancel()
        ready.cancel()
    }
}
