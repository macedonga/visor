package com.macedonga.visor.core.identity

/** Gzip-compress [data]. */
internal expect fun gzip(data: ByteArray): ByteArray
