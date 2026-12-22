package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.media.AirshipReceiver
import com.macedonga.visor.core.media.DiskFile
import com.macedonga.visor.core.media.ExtraFiles
import com.macedonga.visor.core.media.NAMESPACE_SHARING
import com.macedonga.visor.core.media.Offer
import com.macedonga.visor.core.media.Received
import com.macedonga.visor.core.media.head

/** The photos the assistant asks for over airship, taken from [airship] as Android's assistant takes them. */
fun Assistant.takeFilesFrom(airship: AirshipReceiver) {
    airship.extras += object : ExtraFiles {
        override fun wants(offer: Offer): Boolean = wantsFile(offer.namespace, offer.size, offer.namespace == NAMESPACE_SHARING)

        // Read here, because the receiver deletes the file.
        override fun take(received: Received) = takeFile(received.file.bytes(), received.offer.namespace)

        override fun peek(received: Received) = peekFile(received.offer.size) { received.file.bytes() }
    }
}

private fun DiskFile.bytes(): ByteArray = head(length().toInt())
