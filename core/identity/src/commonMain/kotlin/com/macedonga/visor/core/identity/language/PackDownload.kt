package com.macedonga.visor.core.identity.language

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

/** The phone lacks the [bytes] of free space a download needs. */
class NoSpace(val bytes: Long) : IllegalStateException("the phone needs ${sizeText(bytes)} free")

/** A download that Meta's server or the file itself stopped. [status] is the server's answer for [Problem.STATUS]. */
class DownloadError(message: String, val problem: Problem, val status: Int = 0) : IllegalStateException(message) {
    enum class Problem { RESTART, STATUS, CHECKSUM }
}

/**
 * The zip to the file at [path], resumed where an earlier try stopped, checked against Meta's SHA-256; [spare] bytes
 * stay free beside it.
 */
suspend fun downloadPack(offer: PackOffer, path: String, spare: Long, onProgress: (Long) -> Unit) = withContext(Dispatchers.IO) {
    val part = "$path.part"
    var have = PackFiles.length(part) ?: 0L
    // A part already whole (the app stopped before the rename) goes straight to the check.
    if (offer.size <= 0 || have < offer.size) {
        val need = offer.size - have + spare
        if (PackFiles.freeSpace(path.substringBeforeLast('/')) < need) throw NoSpace(need)
        var lastReport = 0L
        val status = httpGetToFile(offer.url, part, have) { now ->
            have = now
            if (have - lastReport > 1_000_000) {
                lastReport = have
                onProgress(have)
            }
        }
        when (status) {
            206, 200 -> Unit
            416 -> {
                PackFiles.delete(part)
                throw DownloadError("the download answered 416; try again", DownloadError.Problem.RESTART)
            }
            else -> throw DownloadError("the download answered $status", DownloadError.Problem.STATUS, status)
        }
    }
    onProgress(have)
    if (offer.sha256.isNotEmpty() && PackFiles.sha256(part) != offer.sha256.lowercase()) {
        PackFiles.delete(part)
        throw DownloadError("the download did not match Meta's checksum; try again", DownloadError.Problem.CHECKSUM)
    }
    check(PackFiles.rename(part, path)) { "could not keep the download" }
}

/** 14.9 MB, 380 KB, 22 B. */
fun sizeText(bytes: Long): String = when {
    bytes >= 1_000_000 -> oneDecimal(bytes / 1_000_000.0) + " MB"
    bytes >= 1_000 -> "${bytes / 1_000} KB"
    else -> "$bytes B"
}
