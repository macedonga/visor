package com.macedonga.visor.gallery

import com.macedonga.visor.core.media.Assembly
import com.macedonga.visor.core.media.readFrames
import com.macedonga.visor.core.media.readImu
import java.io.File

/** The reading of a capture's sensor logs, from the folder its originals are kept in. */
fun SensorReading.Companion.read(originals: File, shutterNs: Long): SensorReading? {
    val imu = readImu(File(originals, Assembly.IMU)) ?: return null
    if (imu.size < 2) return null
    return of(imu, readFrames(File(originals, Assembly.FRAMES)).orEmpty(), shutterNs)
}
