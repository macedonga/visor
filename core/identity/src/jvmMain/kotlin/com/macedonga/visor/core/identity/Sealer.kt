package com.macedonga.visor.core.identity

/** Encrypts what the store keeps on disk: the Android Keystore on the phone. */
interface Sealer {
    fun seal(data: ByteArray): ByteArray

    fun unseal(blob: ByteArray): ByteArray
}

/** The sealed blob would not open, or would not seal. */
open class SealingException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** What was sealed never opens again: its key is gone from the phone, or the blob is damaged. */
class SealLostException(message: String, cause: Throwable? = null) : SealingException(message, cause)
