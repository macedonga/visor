package com.macedonga.visor.core.assistant

actual fun <T> speechBounded(waitMs: Long, abandon: () -> Unit, work: () -> T): T = work()

internal actual suspend fun <T> speechBoundedSuspend(waitMs: Long, abandon: () -> Unit, work: () -> T): T = work()
