package com.macedonga.visor.core.media

import java.io.File

/** The IMU log in [file] ([imuRecords]), or null when there is none or it is not whole records. */
fun readImu(file: File): List<ImuSample>? = if (file.isFile) imuRecords(file.readBytes()) else null

/** The frame log in [file] ([frameRecords]), or null when there is none or it is not whole records. */
fun readFrames(file: File): List<FrameRecord>? = if (file.isFile) frameRecords(file.readBytes()) else null
