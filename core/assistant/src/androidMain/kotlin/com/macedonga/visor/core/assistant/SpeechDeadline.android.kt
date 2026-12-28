package com.macedonga.visor.core.assistant

import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

private val speechSlots = Semaphore(2)

actual fun <T> speechBounded(waitMs: Long, abandon: () -> Unit, work: () -> T): T {
    val budget = waitMs.coerceAtLeast(1)
    val finished = AtomicBoolean(false)
    var outcome: Result<T>? = null
    val lock = Object()
    val started = speechNowMs()
    if (!speechSlots.tryAcquire(budget, TimeUnit.MILLISECONDS)) throw AnswerSpeechError("no speech in time")
    thread(name = "visor-speech", isDaemon = true) {
        val result = runCatching(work)
        synchronized(lock) {
            if (finished.compareAndSet(false, true)) {
                outcome = result
                lock.notifyAll()
            }
        }
        speechSlots.release()
    }
    val left = (budget - (speechNowMs() - started)).coerceAtLeast(1)
    synchronized(lock) {
        if (!finished.get()) lock.wait(left)
        if (!finished.get()) {
            finished.set(true)
            thread(name = "visor-speech-abandon", isDaemon = true) { runCatching(abandon) }
            throw AnswerSpeechError("no speech in time")
        }
    }
    return outcome!!.getOrThrow()
}

internal actual suspend fun <T> speechBoundedSuspend(waitMs: Long, abandon: () -> Unit, work: () -> T): T =
    suspendCancellableCoroutine { cont ->
        val finished = AtomicBoolean(false)
        cont.invokeOnCancellation {
            if (finished.compareAndSet(false, true)) {
                thread(name = "visor-speech-abandon", isDaemon = true) { runCatching(abandon) }
            }
        }
        thread(name = "visor-speech-wait", isDaemon = true) {
            try {
                val value = speechBounded(waitMs, abandon, work)
                if (finished.compareAndSet(false, true) && cont.isActive) cont.resume(value)
            } catch (error: Throwable) {
                if (finished.compareAndSet(false, true) && cont.isActive) cont.resumeWithException(error)
            }
        }
    }
