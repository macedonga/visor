@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.shared

import com.macedonga.visor.connection.RequestBook
import com.macedonga.visor.connection.RequestSource
import com.macedonga.visor.core.protocol.Wire
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.DataXMessage
import com.macedonga.visor.core.session.Responder
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreLocation.CLLocation
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.CoreLocation.kCLLocationAccuracyHundredMeters
import platform.Foundation.NSError
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.timeIntervalSinceNow
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.darwin.NSObject

/**
 * svc51: where the iPhone is, once, for the Display's browser (UserLocationRequest, type 30, empty). The answer, type 1,
 * is UserLocationResponse {1 GeoCoordinate {1 lat, 2 lng, 3 bearing}, 2 time ms, 3 error, 4 accuracy m, 5 heading}, as
 * the Android app sends it. As Meta's iPhone app, Visor asks for the location always: the first request asks the
 * person, or the next time Visor is open if it came with Visor in the background.
 */
internal class PhoneLocation(private val scope: CoroutineScope, private val requests: RequestBook) : Responder {

    private val where = whereabouts

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.info.flags.isClosed || message.info.messageType != MT_REQUEST) return
        val reply = DataXConnection.mirror(message.info.channelId)
        // Off the reader: a fix can take seconds.
        scope.launch {
            val id = requests.start("location://once", RequestSource.LOCATION)
            val (body, outcome) = answer()
            runCatching { connection.send(reply, body, messageType = MT_RESPONSE) }
                .onSuccess { requests.finish(id, outcome, failed = outcome != SENT, bytes = body.size.toLong()) }
                .onFailure { requests.finish(id, "failed: ${it.message}", failed = true) }
        }
    }

    private suspend fun answer(): Pair<ByteArray, String> {
        // Off the main thread: iOS warns that this one can hold it up.
        if (!CLLocationManager.locationServicesEnabled()) return error(LOCATION_OFF) to "Location Services off"
        val fix = withContext(Dispatchers.Main) {
            when (where.manager().authorizationStatus) {
                kCLAuthorizationStatusAuthorizedAlways, kCLAuthorizationStatusAuthorizedWhenInUse -> where.fix(FRESH_S, WAIT_MS)
                kCLAuthorizationStatusNotDetermined -> {
                    where.ask()
                    null
                }
                else -> null
            }
        }
        val status = withContext(Dispatchers.Main) { where.manager().authorizationStatus }
        if (fix == null) {
            val allowed = status == kCLAuthorizationStatusAuthorizedAlways || status == kCLAuthorizationStatusAuthorizedWhenInUse
            return if (allowed) error(OTHER_ERROR) to "no fix" else error(PERMISSION_OFF) to "location not allowed"
        }
        var coordinate = fix.coordinate.useContents { Wire.fieldDouble(1, latitude) + Wire.fieldDouble(2, longitude) }
        val course = fix.course.takeIf { it >= 0 }?.toFloat()
        if (course != null) coordinate += Wire.fieldFloat(3, course)
        var body = Wire.fieldBytes(1, coordinate) + Wire.fieldVarint(2, (fix.timestamp.timeIntervalSince1970 * 1000).toLong()) +
            Wire.fieldVarint(3, SUCCESS)
        if (fix.horizontalAccuracy >= 0) body += Wire.fieldFloat(4, fix.horizontalAccuracy.toFloat())
        if (course != null) body += Wire.fieldFloat(5, course)
        return body to SENT
    }

    private fun error(code: Long) = Wire.fieldVarint(3, code)

    private companion object {
        const val MT_REQUEST = 30
        const val MT_RESPONSE = 1
        const val SUCCESS = 0L
        const val PERMISSION_OFF = 1L
        const val LOCATION_OFF = 2L
        const val OTHER_ERROR = 3L
        const val FRESH_S = 60.0
        const val WAIT_MS = 5_000L
        const val SENT = "sent"
    }
}

/** The one CLLocationManager, for the glasses and the assistant. */
internal val whereabouts: Whereabouts by lazy { Whereabouts() }

/** A CLLocationManager, on the main thread, and the fixes waited on. */
internal class Whereabouts : NSObject(), CLLocationManagerDelegateProtocol {
    private var manager: CLLocationManager? = null
    private val waiting = mutableListOf<CompletableDeferred<CLLocation?>>()
    private var askLater = false

    init {
        // A question asked with Visor in the background shows once Visor is open.
        NSNotificationCenter.defaultCenter.addObserverForName(UIApplicationDidBecomeActiveNotification, null, NSOperationQueue.mainQueue) { _ ->
            if (askLater) ask()
        }
    }

    fun manager(): CLLocationManager = manager ?: CLLocationManager().also {
        it.delegate = this
        it.desiredAccuracy = kCLLocationAccuracyHundredMeters
        manager = it
    }

    fun ask() {
        askLater = manager().authorizationStatus == kCLAuthorizationStatusNotDetermined
        if (askLater) manager().requestAlwaysAuthorization()
    }

    /** A fix no older than [freshSeconds], or a new one within [waitMs]. */
    suspend fun fix(freshSeconds: Double, waitMs: Long): CLLocation? {
        manager().location?.takeIf { -it.timestamp.timeIntervalSinceNow < freshSeconds }?.let { return it }
        val next = CompletableDeferred<CLLocation?>()
        waiting += next
        if (waiting.size == 1) manager().requestLocation()
        return withTimeoutOrNull(waitMs) { next.await() }.also { waiting.remove(next) }
    }

    override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
        val fix = didUpdateLocations.lastOrNull() as? CLLocation
        waiting.toList().forEach { it.complete(fix) }
        waiting.clear()
    }

    override fun locationManager(manager: CLLocationManager, didFailWithError: NSError) {
        waiting.toList().forEach { it.complete(null) }
        waiting.clear()
    }
}
