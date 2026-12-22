package com.macedonga.visor.shared

import com.macedonga.visor.core.media.CaptureLibrary as ImportLibrary
import com.macedonga.visor.core.media.CaptureType
import com.macedonga.visor.core.media.DiskFile
import com.macedonga.visor.core.media.Edit
import com.macedonga.visor.core.media.Kept
import com.macedonga.visor.core.media.frameRecords
import com.macedonga.visor.core.media.head
import com.macedonga.visor.core.media.imuRecords
import com.macedonga.visor.core.media.moveOver
import com.macedonga.visor.core.media.put
import com.macedonga.visor.core.media.text
import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.gallery.SensorReading
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** What the import recorded of each file it put in the gallery, by capture handle, in [ImportLibrary.galleryRecords]. */
internal class GalleryRecords {
    @Serializable
    private class Record(
        val handle: String,
        val uri: String,
        val type: String,
        val takenAt: Long,
        val clipBytes: Long = 0,
        val keyFrameUs: Long = -1,
        val shutterNs: Long = 0,
        val lat: Double? = null,
        val lon: Double? = null,
    )

    private val monitor = Monitor()
    private val file = ImportLibrary.galleryRecords()
    private val json = Json { ignoreUnknownKeys = true }
    private var kept: Map<String, Kept> = read()

    fun all(): Map<String, Kept> = monitor.locked { kept }

    fun put(record: Kept) = monitor.locked {
        kept = kept + (record.handle to record.copy(edit = Edit()))
        write()
    }

    /** The records of these files go. */
    fun drop(uris: Set<String>) = monitor.locked {
        val left = kept.filterValues { it.uri !in uris }
        if (left.size == kept.size) return@locked
        kept = left
        write()
    }

    private fun read(): Map<String, Kept> = runCatching {
        json.decodeFromString(ListSerializer(Record.serializer()), file.text()).associate { r ->
            r.handle to Kept(r.handle, r.uri, CaptureType.valueOf(r.type), r.takenAt, r.clipBytes, r.keyFrameUs, r.shutterNs, r.lat, r.lon)
        }
    }.getOrDefault(emptyMap())

    // Written beside, then renamed over: a crash never leaves half a file.
    private fun write() {
        val records = kept.values.map { Record(it.handle, it.uri, it.type.name, it.takenAt, it.clipBytes, it.keyFrameUs, it.shutterNs, it.lat, it.lon) }
        val part = DiskFile(file.getPath() + ".tmp")
        DiskFile(file.getPath().substringBeforeLast('/')).mkdirs()
        part.put(json.encodeToString(ListSerializer(Record.serializer()), records))
        part.moveOver(file)
    }
}

/** The sensor logs the import kept in [dir], read, as Android reads its originals. */
internal fun sensorReading(dir: DiskFile, shutterNs: Long): SensorReading? {
    fun bytes(name: String) = DiskFile(dir, name).takeIf { it.exists() }?.let { it.head(it.length().toInt()) }
    val imu = bytes(ImportLibrary.IMU)?.let(::imuRecords) ?: return null
    if (imu.size < 2) return null
    return SensorReading.of(imu, bytes(ImportLibrary.FRAMES)?.let(::frameRecords).orEmpty(), shutterNs)
}
