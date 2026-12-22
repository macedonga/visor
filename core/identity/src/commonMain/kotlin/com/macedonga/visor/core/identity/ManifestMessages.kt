package com.macedonga.visor.core.identity

import com.macedonga.visor.core.protocol.Wire

/** The messages that ask for a constellation manifest and put one in, on the glasses and on the band. */
object ManifestMessages {
    /** svc10, the link manager, carries the install. */
    const val SERVICE = 10
    const val GET_VERSION = 4144
    const val VERSION_INFO = 4145
    const val SET_AUTHORITY_KEY = 4127
    const val FILE_DATA = 4122
    const val FILE_COMPLETE = 4126
    private const val CHUNK = 1024

    /** The manifest a device holds: GET_VERSION's answer {1 version, 2 key salt}. */
    class Version(val version: Long, val salt: ByteArray)

    fun version(payload: ByteArray): Version = Wire.parse(payload).let { Version(it.varint(1), it.bytes(2)) }

    /** SetManifestAuthorityKey {1 the authority's 64-byte public key}. Installing it clears the glasses' manifest. */
    fun authorityKey(publicKey: ByteArray): ByteArray = Wire.fieldBytes(1, publicKey)

    /** The manifest in 1024-byte pieces, each with its message type: data, and the last one complete. */
    fun chunks(manifest: ByteArray): List<Pair<Int, ByteArray>> {
        val pieces = manifest.toList().chunked(CHUNK).map { it.toByteArray() }
        return pieces.mapIndexed { i, piece -> (if (i == pieces.lastIndex) FILE_COMPLETE else FILE_DATA) to piece }
    }
}
