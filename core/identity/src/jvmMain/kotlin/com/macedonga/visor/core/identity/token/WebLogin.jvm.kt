package com.macedonga.visor.core.identity.token

import com.macedonga.visor.core.identity.Sealer
import java.io.File

/** A [WebLoginSource] backed by a sealed file on disk. */
fun WebLoginSource(cacheFile: File, sealer: Sealer): WebLoginSource = WebLoginSource(
    object : TokenCache {
        override fun read(): String? {
            if (!cacheFile.exists()) return null
            return try {
                String(sealer.unseal(cacheFile.readBytes()), Charsets.UTF_8).trim().ifEmpty { null }
            } catch (error: Exception) {
                // A cache sealed by another install is not an error worth failing on: log in
                // again and overwrite it.
                null
            }
        }

        override fun write(frla: String) {
            cacheFile.parentFile?.mkdirs()
            cacheFile.writeBytes(sealer.seal(frla.toByteArray(Charsets.UTF_8)))
        }

        override fun clear() {
            cacheFile.delete()
        }
    },
)
