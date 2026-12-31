@file:OptIn(KitInternal::class)

package com.macedonga.visor.programs

import com.macedonga.visor.band.BandBook
import com.macedonga.visor.band.BandErrand
import com.macedonga.visor.band.BandLink
import com.macedonga.visor.band.BandState
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.protocol.Band
import com.macedonga.visor.core.protocol.currentTimeMillis
import com.macedonga.visor.core.protocol.nanoTime
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.BandStatus
import com.macedonga.visor.kit.protocol.BuzzRequest
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.Finger
import com.macedonga.visor.kit.protocol.Gesture
import com.macedonga.visor.kit.protocol.GestureAction
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Link
import com.macedonga.visor.kit.protocol.MotionRequest
import com.macedonga.visor.kit.protocol.MotionSample
import com.macedonga.visor.kit.protocol.MotionSource
import com.macedonga.visor.kit.protocol.Quaternion
import com.macedonga.visor.kit.protocol.Vector3
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transform

/**
 * The Neural Band for programs, the same on both phones. [forwarded] gives the gestures of a band that stays on the
 * Display, for the app that asks; null on a phone that cannot get them there.
 */
class BandAnswers(
    private val connection: GlassesConnection,
    private val band: BandLink,
    private val bands: BandBook,
    private val forwarded: ((String) -> Flow<Gesture>)?,
) {
    /** The band Visor holds, or else the one the Display reports it holds, with the battery it reports. */
    fun status(state: BandState = band.state.value): BandStatus {
        val held = paired()
        val device = connection.state.value.device
        if (!held && device?.bandBattery == null) return BandStatus(paired = false, link = Link.DISCONNECTED)
        return BandStatus(
            paired = true,
            link = if (!held) {
                Link.DISCONNECTED
            } else {
                when (state.link) {
                    LinkState.READY -> Link.CONNECTED
                    LinkState.DISCONNECTED, LinkState.LOST -> Link.DISCONNECTED
                    else -> Link.CONNECTING
                }
            },
            battery = state.battery.takeIf { held } ?: device?.bandBattery,
            charging = state.charging.takeIf { held } ?: device?.bandCharging,
            leftHanded = state.leftHanded.takeIf { held },
            borrowed = held && state.gestures,
            held = held,
            shared = held && band.shared.value,
        )
    }

    // The Display reports the band it holds in its device state, so that changes the answer too.
    fun statusChanges(): Flow<BandStatus> =
        combine(connection.pair, bands.all, band.state, connection.state, band.shared) { _, _, state, _, _ -> status(state) }.distinctUntilChanged()

    /**
     * The band's gestures while collected. A shared band gives them straight from its link, which the phone holds
     * anyway. Otherwise the band stays on the Display and its gestures come forwarded, where the phone can have that. A
     * change of sharing moves the collection over.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun gestures(app: String): Flow<Gesture> = band.shared.flatMapLatest { shared ->
        if (shared && paired()) {
            flow {
                band.startLesson()
                try {
                    emitAll(band.gestures.map(::gesture))
                } finally {
                    band.endLesson()
                }
            }
        } else {
            flow {
                // Any band the Display holds will do where they are forwarded: that needs none of the band's keys.
                if (!paired() && connection.state.value.device?.bandBattery == null) {
                    throw KitException(ErrorCode.UNSUPPORTED, "No Neural Band is paired with these glasses.")
                }
                if (forwarded == null) {
                    requirePaired()
                    throw notShared()
                }
                emitAll(forwarded.invoke(app))
            }
        }
    }

    /**
     * The band's IMU while collected: the band sends each sensor on its own, so each sample carries the newest reading
     * of each, and one goes out per 1/rate s at most. The time is when the phone got it: the band's own timestamps are
     * in a unit not pinned down yet.
     */
    fun motion(request: MotionRequest): Flow<MotionSample> {
        requirePaired()
        if (!band.shared.value) throw notShared()
        if (request.rateHz !in MotionRequest.RATES) {
            throw KitException(ErrorCode.INVALID_PARAMS, "The band is read at ${MotionRequest.RATES.joinToString()} Hz.")
        }
        return flow {
            band.startMotion()
            try {
                // Sharing that stops, by the person or on its own, ends the stream rather than leaving it silent.
                val stopped = band.shared.filter { !it }.map<Boolean, MotionSample> { throw notShared() }
                var accel: Vector3? = null
                var gyro: Vector3? = null
                var mag: Vector3? = null
                var quat: Quaternion? = null
                var sentAt: Long? = null
                val gapNs = 1_000_000_000L / request.rateHz
                merge(stopped, band.motion.transform { m ->
                    val v = m.values
                    when (m.type) {
                        Band.IMU_ACCEL -> accel = Vector3(v[0], v[1], v[2])
                        Band.IMU_GYRO -> gyro = Vector3(v[0], v[1], v[2])
                        Band.IMU_MAG -> mag = Vector3(v[0], v[1], v[2])
                        Band.IMU_QUAT -> quat = Quaternion(v[0], v[1], v[2], v[3])
                    }
                    val now = nanoTime()
                    val last = sentAt
                    if (last != null && now - last < gapNs) return@transform
                    sentAt = now
                    emit(MotionSample(now, accel, gyro, mag, quat, MotionSource.BAND))
                }).collect { emit(it) }
            } finally {
                band.endMotion()
            }
        }
    }

    suspend fun buzz(request: BuzzRequest) {
        requirePaired()
        when (band.vibrate(request.durationMs.toLong(), request.strength)) {
            BandErrand.DONE, BandErrand.NOT_CHANGED -> Unit
            BandErrand.NO_ANSWER -> throw KitException(ErrorCode.NOT_CONNECTED, "The band did not come up in time.")
            BandErrand.REFUSED -> throw KitException(ErrorCode.REFUSED, "The band refused the buzz.")
        }
    }

    private fun paired(): Boolean = bands.forGlasses(connection.pair.value) != null

    private fun requirePaired() {
        if (paired()) return
        if (connection.state.value.device?.bandBattery != null) {
            throw KitException(ErrorCode.UNSUPPORTED, "Only the Display holds this Neural Band. Set it up in Visor's band settings.", reason = "not_set_up")
        }
        throw KitException(ErrorCode.UNSUPPORTED, "No Neural Band is paired with these glasses.")
    }

    private fun notShared() = KitException(
        ErrorCode.UNSUPPORTED,
        "This needs the band shared with the phone: in Visor, Settings > Neural Band > Share with the phone.",
        reason = "not_shared",
    )

    // A gesture as the band sent it: the finger, its own event and what it made of it (Band.Gesture's codes).
    private fun gesture(g: Band.Gesture) = Gesture(
        finger = FINGERS[g.finger] ?: Finger("unknown"),
        action = ACTIONS[g.action] ?: GestureAction.UNKNOWN,
        derived = DERIVED[g.derived],
        time = currentTimeMillis(),
    )

    private companion object {
        // EmgImu$GestureEvent's action and derived action, as Band.Gesture documents them.
        val FINGERS = mapOf(1 to Finger.THUMB, 2 to Finger.INDEX, 3 to Finger.MIDDLE)
        val ACTIONS = mapOf(
            1 to GestureAction.PRESS, 2 to GestureAction.RELEASE, 3 to GestureAction.TAP, 4 to GestureAction.DOUBLE_TAP,
            5 to GestureAction.CLICK, 6 to GestureAction.UP, 7 to GestureAction.DOWN, 8 to GestureAction.LEFT, 9 to GestureAction.RIGHT,
        )
        val DERIVED = mapOf(
            1 to GestureAction.TAP, 2 to GestureAction.DOUBLE_TAP, 3 to GestureAction.HOLD, 4 to GestureAction.RELEASE,
            5 to GestureAction.UP, 6 to GestureAction.DOWN, 7 to GestureAction.LEFT, 8 to GestureAction.RIGHT,
        )
    }
}
