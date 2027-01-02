package com.macedonga.visor.core.media

import java.io.File

/** A burst can reach the phone before the glasses have sent its capture IDs. */
internal class PendingStills(private val dir: File) {
    private fun path(id: String): File? {
        if (!id.matches(Regex("[a-fA-F0-9-]{1,64}"))) return null
        return File(dir, "$id.heic")
    }

    fun hold(id: String, file: File): Boolean {
        val target = path(id) ?: return false
        dir.mkdirs()
        file.moveOver(target)
        return true
    }

    fun match(capture: Capture): File? {
        val main = capture.still ?: return null
        val candidates = if (capture.ambiguousStill) capture.stillCandidates() else listOf(main)
        return candidates.mapNotNull { path(it.id) }.filter { it.isFile && hasPhotoResolution(it) }
            .maxByOrNull { it.length() }
    }

    fun remove(capture: Capture) {
        capture.stillCandidates().forEach { path(it.id)?.delete() }
    }

    fun expire() {
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60_000L
        dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
    }
}
