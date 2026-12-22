package com.macedonga.visor.shared

import com.macedonga.visor.core.protocol.Wire
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.DataXMessage
import com.macedonga.visor.core.session.Responder
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSTimeZone
import platform.Foundation.currentLocale
import platform.Foundation.daylightSavingTimeOffset
import platform.Foundation.localTimeZone
import platform.Foundation.secondsFromGMT
import platform.Foundation.timeIntervalSince1970

/**
 * svc15000, wearables_time_sync, a channel the glasses open to the phone (note 149). On a new channel the phone says
 * its time first: SystemTimeResponse (type 2) with t0 0 and the three change flags set. A SystemTimeRequest (type 1)
 * gets its t0 back with the phone's receive and send times. LastTimeSyncResult (type 3) gets no answer.
 * SystemTimeResponse: 1 t0, 2 t1, 3 t2, 4 zone, 5 time, 6 12 or 24 hours, 7 success, 10 to 12 time, zone and hours
 * changed, 16 raw zone offset, 17 offset with summer time, 18 summer time, in minutes. Times are microseconds.
 */
internal class PhoneTime(private val log: (String) -> Unit) : Responder {

    // The channels told the time on the connection the glasses opened them on.
    private var on: DataXConnection? = null
    private val told = HashSet<Int>()

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val received = nowMicros()
        if (message.info.flags.isClosed) return
        val reply = DataXConnection.mirror(message.info.channelId)
        if (connection !== on) {
            on = connection
            told.clear()
        }
        if (told.add(reply)) runCatching { connection.send(reply, response(0, received, changed = true), messageType = MT_RESPONSE) }
        when (val type = message.info.messageType) {
            MT_REQUEST -> {
                val t0 = runCatching { Wire.parse(message.payload).varint(1) }.getOrDefault(0)
                runCatching { connection.send(reply, response(t0, received, changed = false), messageType = MT_RESPONSE) }
            }
            0, MT_LAST_SYNC -> Unit
            else -> log("Time: svc15000 type $type, ${message.payload.size} bytes, not answered")
        }
    }

    private fun response(t0: Long, t1: Long, changed: Boolean): ByteArray {
        val zone = NSTimeZone.localTimeZone
        val offset = zone.secondsFromGMT / 60
        val summer = (zone.daylightSavingTimeOffset / 60).toLong()
        val now = nowMicros()
        var body = Wire.fieldVarintNonZero(1, t0) + Wire.fieldVarintUnsigned(2, t1) + Wire.fieldVarintUnsigned(3, now) +
            Wire.fieldString(4, zone.name) + Wire.fieldVarintUnsigned(5, now) + Wire.fieldVarint(6, if (hours24()) 24 else 12) +
            Wire.fieldVarint(7, 1)
        if (changed) body += Wire.fieldVarint(10, 1) + Wire.fieldVarint(11, 1) + Wire.fieldVarint(12, 1)
        return body + Wire.fieldVarintNonZero(16, offset - summer) + Wire.fieldVarintNonZero(17, offset) + Wire.fieldVarintNonZero(18, summer)
    }

    // The iPhone's own choice, which its locale and the 24-Hour Time switch make: a time pattern with no am or pm.
    private fun hours24(): Boolean = NSDateFormatter.dateFormatFromTemplate("j", 0u, NSLocale.currentLocale)?.contains('a') != true

    private fun nowMicros(): Long = (NSDate().timeIntervalSince1970 * 1_000_000).toLong()

    private companion object {
        const val MT_REQUEST = 1
        const val MT_RESPONSE = 2
        const val MT_LAST_SYNC = 3
    }
}
