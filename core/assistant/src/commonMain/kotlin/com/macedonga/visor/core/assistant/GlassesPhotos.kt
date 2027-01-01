package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.protocol.Wire
import com.macedonga.visor.core.protocol.uuidText
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.DataXMessage
import com.macedonga.visor.core.session.Responder
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

const val SVC_GLASSES_PHOTO = 53

/**
 * svc53: the photo the glasses take for a question about what they see. Type 1 opens it with the image's id
 * (16 raw bytes, the id the question's request names), type 2 carries the HEIC in pieces, type 3 closes it. It can
 * land before the question does, so the last few are kept by id.
 */
class GlassesPhotos : Responder {
    private val parts = ByteArrayOutputStream()
    private var id = ""
    private val recent = LinkedHashMap<String, ByteArray>()
    // The last one no question has had yet, by its id.
    private var unclaimed: Pair<String, ByteArray>? = null

    private val _arrived = MutableSharedFlow<Pair<String, ByteArray>>(extraBufferCapacity = 4)
    val arrived: SharedFlow<Pair<String, ByteArray>> = _arrived.asSharedFlow()

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        when (message.info.messageType) {
            1 -> {
                id = runCatching { Wire.parse(message.payload).bytes(1) }.getOrNull()?.takeIf { it.size == 16 }?.let(::uuidText).orEmpty()
                parts.reset()
            }
            2 -> parts.write(message.payload)
            3 -> {
                val bytes = parts.toByteArray()
                parts.reset()
                if (bytes.isEmpty()) return
                synchronized(recent) {
                    unclaimed = id to bytes
                    if (id.isNotEmpty()) recent[id] = bytes
                    while (recent.size > KEPT) recent.remove(recent.keys.first())
                }
                _arrived.tryEmit(id to bytes)
            }
        }
    }

    /** The photo with [id], if it already came; it is handed over once. */
    fun take(id: String): ByteArray? = synchronized(recent) {
        if (unclaimed?.first == id) unclaimed = null
        recent.remove(id)
    }

    /** Whether a photo came since [forget] that no question has had. */
    val waiting: Boolean get() = synchronized(recent) { unclaimed != null }

    /** That photo, for a question that names none. It stays under its id: the glasses' own request can still come for it (#234). */
    fun takeUnclaimed(): ByteArray? = synchronized(recent) { unclaimed?.second.also { unclaimed = null } }

    /** The next question is another one: a photo from before is not about it. */
    fun forget() = synchronized(recent) { unclaimed = null }

    private companion object {
        const val KEPT = 4
    }
}
