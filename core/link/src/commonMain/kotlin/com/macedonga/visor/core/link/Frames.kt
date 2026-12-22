package com.macedonga.visor.core.link

import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.Failure
import com.macedonga.visor.kit.protocol.JsonRpc
import com.macedonga.visor.kit.protocol.RpcError
import com.macedonga.visor.kit.protocol.RpcResponse
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable

/** A request on the files channel: a thumbnail of [key], or one of its parts from byte [from]. */
@Serializable
internal data class BlobRequest(
    val id: Long,
    val get: String,
    val key: String,
    val part: String = Library.MAIN,
    val px: Int = 320,
    val from: Long = 0,
) {
    companion object {
        const val THUMB = "thumb"
        const val FILE = "file"
    }
}

/**
 * The answer to a [BlobRequest]. Without a [refusal], `size - from` bytes follow, then 32 more: the SHA-256 of the
 * whole file, from its first byte.
 */
@Serializable
internal data class BlobHeader(
    val id: Long,
    val size: Long = 0,
    val from: Long = 0,
    val name: String = "",
    val mime: String = "",
    val modified: Long = 0,
    val refusal: Refusal? = null,
)

internal fun <T> encode(serializer: KSerializer<T>, value: T): String = LinkJson.encodeToString(serializer, value)

internal fun resultOf(id: Long, json: String) = """{"jsonrpc":"2.0","id":$id,"result":$json}"""

internal fun errorOf(id: Long, failure: Failure): String {
    val code = when (failure.code) {
        ErrorCode.UNKNOWN_METHOD -> JsonRpc.METHOD_NOT_FOUND
        ErrorCode.INVALID_PARAMS -> JsonRpc.INVALID_PARAMS
        else -> JsonRpc.FAILED
    }
    return LinkJson.encodeToString(RpcResponse.serializer(), RpcResponse(id = id, error = RpcError(code, failure.message, failure)))
}
