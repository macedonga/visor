package com.macedonga.visor.gallery

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Whether the video at [uri] has sound. */
suspend fun hasSound(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context, uri, null)
        extractor.soundTrack() != null
    } finally {
        extractor.release()
    }
}

/** The sound of the video at [uri] as an M4A named [name], as the glasses recorded it: nothing is encoded again. Null when it has none. */
suspend fun videoSound(context: Context, uri: Uri, name: String): File? = withContext(Dispatchers.IO) {
    val dir = File(context.cacheDir, "sound")
    // One at a time: what was shared before has been read by now, or is asked for again.
    dir.deleteRecursively()
    dir.mkdirs()
    val extractor = MediaExtractor()
    val out = File(dir, "$name.m4a")
    try {
        extractor.setDataSource(context, uri, null)
        val track = extractor.soundTrack() ?: return@withContext null
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val to = muxer.addTrack(format)
            muxer.start()
            val most = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
            val piece = ByteBuffer.allocate(maxOf(most, 64 * 1024))
            val info = MediaCodec.BufferInfo()
            while (true) {
                ensureActive()
                val size = extractor.readSampleData(piece, 0)
                if (size < 0) break
                info.set(0, size, extractor.sampleTime, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer.writeSampleData(to, piece, info)
                extractor.advance()
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
        out
    } catch (e: Throwable) {
        out.delete()
        throw e
    } finally {
        extractor.release()
    }
}

private fun MediaExtractor.soundTrack(): Int? =
    (0 until trackCount).firstOrNull { getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
