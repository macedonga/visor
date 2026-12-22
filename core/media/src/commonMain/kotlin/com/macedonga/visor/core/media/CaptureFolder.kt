package com.macedonga.visor.core.media

/**
 * The library of a phone that keeps Visor's captures as files of its own: one folder, [NAME] in the app's documents,
 * each capture a file named as the Android albums name theirs, `Visor_yyyyMMdd_HHmmss.ext` in the phone's own time.
 * The gallery shows what is in the folder. The import saves a finished capture with [add], and nowhere else.
 */
interface CaptureFolder {
    /**
     * Moves the finished file at [path] into the folder, named and dated by [takenAt], with the extension it came
     * with (one of [PHOTOS] or [VIDEOS]). Gives the name it has there, which is what [Kept.uri] holds, or null when
     * the file could not be moved.
     */
    fun add(path: String, takenAt: Long): String?

    /** Keeps what the import knows of a file it added, as Android's gallery index does: its capture, a live photo's clip. */
    fun record(kept: Kept)

    /** Takes these out for good, each by the name [add] gave it. */
    fun remove(uris: Collection<String>)

    companion object {
        const val NAME = "Visor"
        const val PREFIX = "Visor_"

        /** When it was taken, as the name says it. */
        const val STAMP = "yyyyMMdd_HHmmss"

        /** The extensions the gallery shows, in lowercase. */
        val PHOTOS = setOf("jpg", "jpeg", "heic", "png")
        val VIDEOS = setOf("mp4", "mov", "m4v")
    }
}
