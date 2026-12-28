package com.macedonga.visor.core.assistant

/** Blocking speech work that must return by [waitMs] even if [work] ignores cancellation. */
expect fun <T> speechBounded(waitMs: Long, abandon: () -> Unit = {}, work: () -> T): T

internal expect suspend fun <T> speechBoundedSuspend(waitMs: Long, abandon: () -> Unit = {}, work: () -> T): T
