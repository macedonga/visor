@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.shared

import com.macedonga.visor.core.assistant.Handset
import com.macedonga.visor.core.assistant.HandsetDone
import com.macedonga.visor.core.assistant.Heard
import com.macedonga.visor.core.assistant.heardAs
import com.macedonga.visor.core.assistant.isPhoneNumber
import com.macedonga.visor.core.assistant.soundsLike
import com.macedonga.visor.core.assistant.Reminders
import com.macedonga.visor.core.media.PhoneAudio
import com.macedonga.visor.core.settings.GlassesContact
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.confirm_call_title
import com.macedonga.visor.res.confirm_text_title
import com.macedonga.visor.res.meta_ai_find_phone
import com.macedonga.visor.res.weather_here
import com.macedonga.visor.ui.getString
import com.macedonga.visor.ui.temperatureWords
import kotlin.coroutines.resume
import kotlin.math.roundToLong
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import platform.AVFAudio.AVAudioPlayer
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.CallKit.CXCall
import platform.CallKit.CXCallObserver
import platform.Contacts.CNAuthorizationStatusAuthorized
import platform.Contacts.CNContact
import platform.Contacts.CNContactFetchRequest
import platform.Contacts.CNContactFormatter
import platform.Contacts.CNContactFormatterStyle
import platform.Contacts.CNContactNicknameKey
import platform.Contacts.CNContactPhoneNumbersKey
import platform.Contacts.CNContactPhoneticFamilyNameKey
import platform.Contacts.CNContactPhoneticGivenNameKey
import platform.Contacts.CNContactStore
import platform.Contacts.CNEntityType
import platform.Contacts.CNLabelHome
import platform.Contacts.CNLabelPhoneNumberMobile
import platform.Contacts.CNLabelPhoneNumberiPhone
import platform.Contacts.CNLabelWork
import platform.Contacts.CNLabeledValue
import platform.Contacts.CNPhoneNumber
import platform.Contacts.CNPostalAddress
import platform.Contacts.CNPostalAddressFormatter
import platform.Contacts.CNPostalAddressFormatterStyle
import platform.Contacts.predicateForContactsMatchingName
import platform.CoreLocation.CLGeocoder
import platform.CoreLocation.CLLocation
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLPlacemark
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.postalAddress
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.EventKit.EKAuthorizationStatusFullAccess
import platform.EventKit.EKEntityType
import platform.EventKit.EKEvent
import platform.EventKit.EKEventStatusCanceled
import platform.EventKit.EKEventStore
import platform.EventKit.EKParticipant
import platform.EventKit.EKParticipantStatus
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSMeasurement
import platform.Foundation.NSMeasurementFormatter
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSTimeZone
import platform.Foundation.timeZoneForSecondsFromGMT
import platform.Foundation.NSUnitSpeed
import platform.Foundation.isLowPowerModeEnabled
import platform.Foundation.preferredLanguages
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.timeIntervalSinceNow
import platform.MessageUI.MFMessageComposeViewController
import platform.MessageUI.MFMessageComposeViewControllerDelegateProtocol
import platform.MessageUI.MessageComposeResult
import platform.Network.nw_interface_type_cellular
import platform.Network.nw_interface_type_wifi
import platform.Network.nw_path_get_status
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.Network.nw_path_uses_interface_type
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable
import platform.UIKit.UIApplicationState
import platform.UIKit.UIDevice
import platform.UIKit.UIDeviceBatteryState
import platform.UIKit.UIViewController
import platform.darwin.NSObject
import platform.darwin.dispatch_get_main_queue

/**
 * The iPhone's own things for the model, in words it reads back to the wearer, as Android's PhoneLine: calls the
 * glasses [dial], or else through the Phone app, which asks before it dials; texts in Messages' own sheet, which the
 * wearer sends; the iPhone's ring, place, battery, calendar and the weather.
 */
internal class IosHandset(
    override val reminders: Reminders,
    override val datebook: IosDatebook,
    private val dial: suspend (number: String) -> Boolean,
    private val log: (String) -> Unit,
) : Handset {
    private val contacts = IosContacts()
    private val ringer = IosRinger()
    private val network = NetworkWatch()
    private val observer = CXCallObserver()

    /** Made once with the assistant, it lives as long as the app; this lets go of what it watches, should it end. */
    fun close() {
        network.close()
        ringer.close()
    }

    override fun offers(tool: String): Boolean = tool !in setOf("recent_calls", "messages", "notifications", "reply_message")

    override suspend fun call(who: String, kind: String, whatsApp: Boolean): HandsetDone {
        if (observer.calls.any { (it as? CXCall)?.hasEnded == false }) return HandsetDone("A call is already under way on the phone.", failed = true)
        val number = when (val pick = contacts.pick(who, kind)) {
            is Pick.Not -> return unpicked(pick)
            is Pick.One -> pick.number
        }
        val digits = number.number.filter { it.isDigit() || it == '+' }
        if (!whatsApp && dial(digits)) {
            if (withTimeoutOrNull(DIAL_MS) { calls().first { it } } == true) {
                log("Phone: the glasses are calling ${number.label}")
                return HandsetDone("Calling ${number.label}. Say only that, in a few words.", subject = number.name)
            }
            log("Phone: the glasses did not start the call to ${number.label}")
        }
        // WhatsApp opens on the chat, where the wearer starts the call.
        val link = if (whatsApp) "https://wa.me/${digits.filter { it.isDigit() }}" else "tel:$digits"
        val opened = openOrNotice(link, getString(Res.string.confirm_call_title, number.name.ifEmpty { number.number }), number.number, CALL_ID)
        log("Phone: ${if (opened == Opened.APP || opened == Opened.NOTICE) "calling" else "could not call"} ${number.label}${if (whatsApp) " on WhatsApp" else ""}")
        return when (opened) {
            Opened.APP -> HandsetDone(
                if (whatsApp) "WhatsApp is open on the chat with ${number.label}; the wearer starts the call there. Say only that, in a few words."
                else "The phone asks the wearer to confirm the call to ${number.label}; it starts once they tap Call. Say only that, in a few words.",
                subject = number.name,
            )
            Opened.NOTICE -> HandsetDone(
                "The call to ${number.label} waits in a notification on the phone; tapping it ${if (whatsApp) "opens WhatsApp on the chat" else "calls"}. Say only that, in a few words.",
                subject = number.name,
            )
            Opened.NO_APP -> HandsetDone("The call to ${number.label} did not start: ${if (whatsApp) "WhatsApp is not on the phone" else "the phone did not take it"}.", failed = true, subject = number.name)
            Opened.NO_NOTICES -> HandsetDone(
                "The call to ${number.label} did not start: with Visor in the background it needs notifications. Tell the wearer to allow Notifications in Visor, Settings > Phone access.",
                failed = true, subject = number.name,
            )
        }
    }

    private fun unpicked(pick: Pick.Not): HandsetDone {
        log("Phone: nobody to call or text yet: ${pick.why}")
        return HandsetDone(pick.text, failed = !pick.ask, asked = pick.ask)
    }

    override suspend fun text(who: String, kind: String, message: String): HandsetDone {
        val number = when (val pick = contacts.pick(who, kind)) {
            is Pick.Not -> return unpicked(pick)
            is Pick.One -> pick.number
        }
        val dial = number.number.filter { it.isDigit() || it == '+' }
        // On screen, Messages' sheet with the words in it; the wearer sends it.
        when (withContext(Dispatchers.Main) { composeText(dial, message) }) {
            Sheet.SENT -> {
                log("Phone: texted ${number.label}")
                return HandsetDone("Sent to ${number.label}: \"$message\".", subject = number.name)
            }
            Sheet.CLOSED -> {
                log("Phone: did not text ${number.label}")
                return HandsetDone("The text to ${number.label} was not sent: the wearer closed it.", failed = true, subject = number.name)
            }
            Sheet.OPEN -> return HandsetDone("The text to ${number.label} is on the phone's screen, ready to send.", subject = number.name)
            Sheet.NONE -> Unit
        }
        val link = "sms:$dial&body=${encoded(message)}"
        val opened = openOrNotice(link, getString(Res.string.confirm_text_title, number.name.ifEmpty { number.number }), message, TEXT_ID)
        log("Phone: the text to ${number.label} ${if (opened == Opened.NOTICE) "waits in a notification" else "did not go"}")
        return when (opened) {
            Opened.NOTICE, Opened.APP -> HandsetDone(
                "The text to ${number.label} waits in a notification on the phone; tapping it opens Messages with the words, ready to send.",
                subject = number.name,
            )
            Opened.NO_APP -> HandsetDone("The text to ${number.label} did not go: the phone sends no texts.", failed = true, subject = number.name)
            Opened.NO_NOTICES -> HandsetDone(
                "The text to ${number.label} did not go: with Visor in the background it needs notifications. Tell the wearer to allow Notifications in Visor, Settings > Phone access.",
                failed = true, subject = number.name,
            )
        }
    }

    // Recent calls are in the Phone app's own list.
    override suspend fun recentCalls(count: Int, missed: Boolean, names: Boolean): HandsetDone = HandsetDone("The call history is in the Phone app.", failed = true)

    override suspend fun findPhone(stop: Boolean): HandsetDone {
        if (stop) return HandsetDone(if (withContext(Dispatchers.Main) { ringer.stop() }) "The phone stopped ringing." else "The phone was not ringing.")
        return when (withContext(Dispatchers.Main) { ringer.ring() }) {
            Ring.ALREADY -> HandsetDone("The phone is ringing already.")
            Ring.RINGING -> {
                log("Phone: ringing so the wearer can find it")
                HandsetDone("The phone rings for ${IosRinger.RING_MS / 1000} seconds, or until it is unlocked.")
            }
            Ring.QUIET -> {
                // With Visor in the background, a notice and its sound.
                if (!notices.allowed()) return HandsetDone("The phone could not ring: Visor is in the background and may not post notifications.", failed = true)
                notices.post(RING_ID, getString(Res.string.meta_ai_find_phone), "Visor", null, sound = true)
                log("Phone: a notification with a sound, so the wearer can find it")
                HandsetDone("The phone shows a notification with its sound; with the ring switch on silent it only vibrates.")
            }
        }
    }

    override suspend fun location(): HandsetDone {
        val fix = here().getOrElse { return HandsetDone(it.message.orEmpty(), failed = true) }
        val place = geocoded(fix)?.let(::addressOf)
        val minutes = (-fix.timestamp.timeIntervalSinceNow / 60).toLong()
        val (lat, lng) = fix.coordinate.useContents { latitude to longitude }
        val where = "${decimals(lat, 5)}, ${decimals(lng, 5)}, within ${fix.horizontalAccuracy.toLong()} m" + if (minutes > 0) ", $minutes min ago" else ""
        return HandsetDone(if (place != null) "$place ($where)." else "No address is known for it ($where).")
    }

    override fun status(): HandsetDone {
        val device = UIDevice.currentDevice
        device.batteryMonitoringEnabled = true
        val level = device.batteryLevel.takeIf { it >= 0f }?.let { (it * 100).toInt() }
        val charging = device.batteryState == UIDeviceBatteryState.UIDeviceBatteryStateCharging || device.batteryState == UIDeviceBatteryState.UIDeviceBatteryStateFull
        val power = if (level == null) "battery unknown" else "battery $level%${if (charging) ", charging" else ""}"
        val saving = if (NSProcessInfo.processInfo.isLowPowerModeEnabled()) ", Low Power Mode on" else ""
        return HandsetDone("The phone: $power$saving, ${network.words}.")
    }

    override suspend fun calendar(from: Int, days: Int): HandsetDone = withContext(Dispatchers.Default) {
        if (EKEventStore.authorizationStatusForEntityType(EKEntityType.EKEntityTypeEvent) != EKAuthorizationStatusFullAccess) {
            return@withContext HandsetDone("Visor may not read the calendar. Tell the wearer to allow Calendar in Visor, Settings > Phone access.", failed = true)
        }
        val calendar = NSCalendar.currentCalendar
        val today = calendar.startOfDayForDate(NSDate())
        val first = calendar.dateByAddingUnit(NSCalendarUnitDay, from.toLong(), today, 0u) ?: today
        val end = calendar.dateByAddingUnit(NSCalendarUnitDay, days.toLong(), first, 0u) ?: first
        val store = EKEventStore()
        val events = runCatching {
            store.eventsMatchingPredicate(store.predicateForEventsWithStartDate(first, end, null))
                .mapNotNull { it as? EKEvent }
                .filter { e ->
                    e.status != EKEventStatusCanceled && e.startDate != null &&
                        e.attendees?.mapNotNull { it as? EKParticipant }?.firstOrNull { it.isCurrentUser() }?.participantStatus != EKParticipantStatus.EKParticipantStatusDeclined
                }
                .sortedBy { it.startDate?.timeIntervalSince1970 ?: 0.0 }
                .take(MAX_EVENTS)
                .map { e ->
                    val start = e.startDate ?: NSDate()
                    val day = english("EEE d MMM").stringFromDate(start)
                    val time = if (e.allDay) "all day" else english("HH:mm").stringFromDate(start) + "-" + english("HH:mm").stringFromDate(e.endDate ?: start)
                    val title = e.title?.takeIf { it.isNotBlank() } ?: "(no title)"
                    "$day, $time: $title${e.location?.takeIf { it.isNotBlank() }?.let { " at $it" }.orEmpty()}"
                }
        }.getOrElse { return@withContext HandsetDone("The calendar could not be read: ${it.message}.", failed = true) }
        val span = when {
            days == 1 && from == 0 -> "today"
            days == 1 && from == 1 -> "tomorrow"
            else -> "those days"
        }
        HandsetDone(events.joinToString("\n").ifEmpty { "Nothing on the calendar $span." })
    }

    override suspend fun weather(place: String, days: Int): HandsetDone {
        val spot = if (place.isNotEmpty()) {
            val language = (NSLocale.preferredLanguages.firstOrNull() as? String)?.substringBefore('-') ?: "en"
            runCatching { OpenMeteo.place(place, language) }
                .getOrElse { return HandsetDone("The weather service did not answer: ${it.message}.", failed = true) }
                ?: return HandsetDone("No place called $place is known to the weather service. Ask the wearer where they mean.", failed = true)
        } else {
            // The weather needs only the town, so a fix from the last half hour will do.
            val fix = here(RECENT_S).getOrElse { return HandsetDone(it.message.orEmpty(), failed = true) }
            val found = geocoded(fix)
            val (lat, lng) = fix.coordinate.useContents { latitude to longitude }
            // About a kilometre, as the Display itself asks for its weather: the service gets no more than that.
            OpenMeteo.Place(
                found?.locality ?: found?.subAdministrativeArea ?: found?.administrativeArea ?: getString(Res.string.weather_here),
                (lat * 100).roundToLong() / 100.0, (lng * 100).roundToLong() / 100.0,
            )
        }
        val f = runCatching { OpenMeteo.forecast(spot, days) }
            .getOrElse { return HandsetDone("The weather could not be fetched: ${it.message}.", failed = true) }
        log("Phone: the weather for ${spot.name}, from Open-Meteo")
        val wind = NSMeasurementFormatter().apply { numberFormatter.maximumFractionDigits = 0u }
            .stringFromMeasurement(NSMeasurement(f.windKmh, NSUnitSpeed.kilometersPerHour))
        val now = "${f.place}, from Open-Meteo: now ${temperatureWords(f.celsius)}, feels like ${temperatureWords(f.feels)}, ${f.sky}, " +
            "wind $wind, humidity ${f.humidity}%."
        val hours = f.hours.joinToString(", ") { "${it.time.substringAfter('T')} ${temperatureWords(it.celsius)} ${it.sky}" }
        val daily = f.days.mapIndexed { i, d ->
            val day = when (i) {
                0 -> "Today"
                1 -> "Tomorrow"
                else -> OpenMeteo.dayName(d.date)
            }
            "$day: ${d.sky}, high ${temperatureWords(d.high)}, low ${temperatureWords(d.low)}" + d.rain?.let { ", rain chance $it%" }.orEmpty()
        }
        return HandsetDone((listOf(now) + listOfNotNull(hours.ifEmpty { null }?.let { "Next hours: $it." }) + daily.map { "$it." }).joinToString(" "))
    }

    /** Where the phone is now, or why that is not known, in words for the model. A fix younger than [recentS] will do. */
    private suspend fun here(recentS: Double = FRESH_S): Result<CLLocation> {
        if (!CLLocationManager.locationServicesEnabled()) {
            return Result.failure(IllegalStateException("Location Services are off on the phone; the wearer turns them on in Settings > Privacy & Security."))
        }
        val status = withContext(Dispatchers.Main) { whereabouts.manager().authorizationStatus }
        if (status != kCLAuthorizationStatusAuthorizedAlways && status != kCLAuthorizationStatusAuthorizedWhenInUse) {
            return Result.failure(IllegalStateException("Visor may not use the phone's location. Tell the wearer to allow Location in Visor, Settings > Phone access."))
        }
        val fix = withContext(Dispatchers.Main) { whereabouts.fix(recentS, FIX_MS) }
            ?: return Result.failure(
                IllegalStateException(
                    "The phone could not tell where it is just now." + if (status != kCLAuthorizationStatusAuthorizedAlways) {
                        " With Visor in the background, iOS needs Location set to Always, in Visor, Settings > Phone access."
                    } else "",
                ),
            )
        return Result.success(fix)
    }

    /** What the iPhone's geocoder knows of [fix], in the phone's language. */
    private suspend fun geocoded(fix: CLLocation): CLPlacemark? = withTimeoutOrNull(GEOCODE_MS) {
        suspendCancellableCoroutine { done ->
            val geocoder = CLGeocoder()
            geocoder.reverseGeocodeLocation(fix) { found, _ -> if (done.isActive) done.resume(found?.firstOrNull() as? CLPlacemark) }
            done.invokeOnCancellation { geocoder.cancelGeocode() }
        }
    }

    /** [found]'s street address, as one line. */
    private fun addressOf(found: CLPlacemark): String? =
        (found.postalAddress as Any? as? CNPostalAddress)?.let { CNPostalAddressFormatter.stringFromPostalAddress(it, CNPostalAddressFormatterStyle.CNPostalAddressFormatterStyleMailingAddress) }
            ?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.joinToString(", ")?.ifEmpty { null }
            ?: listOfNotNull(found.name, found.locality, found.country).distinct().joinToString(", ").ifEmpty { null }

    // The sheet on screen, and its answer.
    private var composing: CompletableDeferred<Boolean>? = null
    private val composer = object : NSObject(), MFMessageComposeViewControllerDelegateProtocol {
        override fun messageComposeViewController(controller: MFMessageComposeViewController, didFinishWithResult: MessageComposeResult) {
            controller.dismissViewControllerAnimated(true, null)
            composing?.complete(didFinishWithResult == MessageComposeResult.MessageComposeResultSent)
            composing = null
        }
    }

    /** Messages' sheet for [message] to [number], when Visor is on screen, and what the wearer did with it. */
    private suspend fun composeText(number: String, message: String): Sheet {
        if (UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateActive || !MFMessageComposeViewController.canSendText()) return Sheet.NONE
        val top: UIViewController = topController() ?: return Sheet.NONE
        val sheet = MFMessageComposeViewController().apply {
            recipients = listOf(number)
            body = message
            messageComposeDelegate = composer
        }
        val answer = CompletableDeferred<Boolean>()
        composing = answer
        top.presentViewController(sheet, animated = true, completion = null)
        // The turn does not wait on the wearer for long: the sheet stays.
        val sent = withTimeoutOrNull(SHEET_MS) { answer.await() } ?: return Sheet.OPEN
        return if (sent) Sheet.SENT else Sheet.CLOSED
    }

    private companion object {
        const val CALL_ID = "call"
        const val TEXT_ID = "text"
        const val RING_ID = "ring"
        // For the call to show on the phone: the glasses may have to open their phone app first.
        const val DIAL_MS = 6_000L
        const val FIX_MS = 8_000L
        const val FRESH_S = 60.0
        const val RECENT_S = 30 * 60.0
        const val GEOCODE_MS = 5_000L
        const val MAX_EVENTS = 25
        // The whole voice turn has about 16 s (the glasses' 20 less the time to speak), the model's own share included.
        const val SHEET_MS = 6_000L

        fun english(pattern: String) = NSDateFormatter().apply {
            dateFormat = pattern
            locale = NSLocale(localeIdentifier = "en_US_POSIX")
        }

        fun decimals(value: Double, places: Int): String {
            var scale = 1.0
            repeat(places) { scale *= 10 }
            val n = (value * scale).roundToLong()
            val sign = if (n < 0) "-" else ""
            val abs = kotlin.math.abs(n)
            val whole = abs / scale.toLong()
            val part = (abs % scale.toLong()).toString().padStart(places, '0')
            return "$sign$whole.$part"
        }
    }
}

/** One of a contact's numbers. [kind] is mobile, home, work, the contact's own label, or other; [said] the label in the phone's language. */
internal class ContactNumber(val contact: String, val name: String, val number: String, val kind: String, val said: String = "") {
    /** "Anna Rossi, mobile", as the model says it. */
    val label: String get() = if (kind.isEmpty()) name else "$name, $kind"
}

/** The one number a request names, or the words for the model when there is none or several. */
internal sealed interface Pick {
    class One(val number: ContactNumber) : Pick

    /** Nothing to dial or text: [ask] when the wearer only has to choose, [why] for the log, which names nobody. */
    class Not(val text: String, val ask: Boolean, val why: String) : Pick
}

/** The iPhone's contacts: the number the wearer means by a name, as Android's ContactFinder, and the book for the glasses. */
internal class IosContacts {
    private val store = CNContactStore()

    // 4 is iOS 18's limited access: some contacts, which is a yes.
    val allowed: Boolean
        get() = CNContactStore.authorizationStatusForEntityType(CNEntityType.CNEntityTypeContacts).let { it == CNAuthorizationStatusAuthorized || it.toInt() == 4 }

    /** Everyone with a number the glasses can dial; null when Visor may not read them, or could not. */
    fun book(): List<GlassesContact>? {
        if (!allowed) return null
        return read()?.mapNotNull { contact ->
            val name = nameOf(contact).ifBlank { return@mapNotNull null }
            val numbers = numbersOf(contact).mapNotNull { n -> dialable(n.number)?.let { GlassesContact.Number(typeOf(n.kind), n.said.ifBlank { "phone" }, it) } }.distinctBy { it.number }
            if (numbers.isEmpty()) null
            else GlassesContact(contact.identifier, name, numbers, nicknames = listOfNotNull(contact.nickname.trim().ifEmpty { null }))
        }
    }

    // The digits, after a plus if it starts with one: a pause and what follows it stay out, and so does a service code.
    private fun dialable(written: String): String? {
        val main = written.takeWhile { it != ',' && it != ';' }
        if ('*' in main || '#' in main) return null
        val digits = main.mapNotNull { it.digitToIntOrNull() }.joinToString("").ifEmpty { return null }
        return if ('+' in main.takeWhile { !it.isDigit() }) "+$digits" else digits
    }

    private fun typeOf(kind: String) = when (kind) { "work" -> 0; "home" -> 1; MOBILE -> 2; else -> 3 }

    fun pick(who: String, kind: String): Pick {
        if (isPhoneNumber(who)) return Pick.One(ContactNumber("", who, who.filter { it.isDigit() || it == '+' }, ""))
        if (!allowed) return Pick.Not(NO_CONTACTS, false, "contacts not allowed")
        val found = runCatching { byName(who).ifEmpty { byNickname(who) } }.getOrDefault(emptyList()).ifEmpty {
            val heard = runCatching { bySound(who) }.getOrNull()
            if (heard == null || heard.found.isEmpty()) {
                return Pick.Not("No contact matches \"$who\". Ask the wearer for the name as it is saved on the phone, or the number.", false, "no contact has that name")
            }
            if (!heard.sure) return Pick.Not(soundsLike(who, heard.found.take(MAX_LISTED).map(::nameOf)), true, "only names that sound like it")
            heard.found.flatMap(::numbersOf)
        }
        val people = found.groupBy { it.contact }.values
        val person = people.singleOrNull() ?: people.singleOrNull { plain(it.first().name) == plain(who) }
            ?: return Pick.Not(
                "Several contacts match \"$who\": ${people.take(MAX_LISTED).joinToString("; ") { it.first().name }}. " +
                    "Ask the wearer which one, then try again with the full name.",
                true, "several contacts have that name",
            )
        val name = person.first().name
        val numbers = person.distinctBy { digits(it.number) }
        val wanted = if (kind.isEmpty()) numbers else numbers.filter { it.kind.equals(kind, ignoreCase = true) }
        val chosen = wanted.singleOrNull()
            // With no kind said, the one mobile number is the one people mean.
            ?: (if (kind.isEmpty()) numbers.singleOrNull { it.kind == MOBILE } else null)
        if (chosen != null) return Pick.One(chosen)
        val listed = numbers.joinToString("; ") { "${it.kind.ifEmpty { "number" }} ${it.number}" }
        val lead = if (wanted.isEmpty()) "$name has no $kind number" else "$name has several numbers"
        return Pick.Not("$lead: $listed. Ask the wearer which one, then try again with that number.", true, if (wanted.isEmpty()) "no number of that kind" else "several numbers for that name")
    }

    private val keys: List<Any?> get() = listOf(
        CNContactFormatter.descriptorForRequiredKeysForStyle(CNContactFormatterStyle.CNContactFormatterStyleFullName),
        CNContactPhoneNumbersKey, CNContactNicknameKey, CNContactPhoneticGivenNameKey, CNContactPhoneticFamilyNameKey,
    )

    private fun byName(who: String): List<ContactNumber> =
        store.unifiedContactsMatchingPredicate(CNContact.predicateForContactsMatchingName(who), keys, null)
            ?.mapNotNull { it as? CNContact }?.sortedBy { nameOf(it) }?.flatMap(::numbersOf).orEmpty()

    private fun byNickname(who: String): List<ContactNumber> = all().filter { it.nickname.trim().equals(who.trim(), ignoreCase = true) }.flatMap(::numbersOf)

    /** The people whose name may be [who] in another alphabet or spelling. */
    private fun bySound(who: String): Heard<CNContact> =
        heardAs(who, all().filter { it.phoneNumbers.isNotEmpty() }) { listOf(nameOf(it), "${it.phoneticGivenName} ${it.phoneticFamilyName}") }

    private fun all(): List<CNContact> = read().orEmpty()

    /** Every contact; null when iOS stopped before the end. */
    private fun read(): List<CNContact>? {
        val all = mutableListOf<CNContact>()
        return all.takeIf { store.enumerateContactsWithFetchRequest(CNContactFetchRequest(keysToFetch = keys), null) { contact, _ -> if (contact != null) all += contact } }
    }

    private fun numbersOf(contact: CNContact): List<ContactNumber> = contact.phoneNumbers.mapNotNull { it as? CNLabeledValue }.mapNotNull { labeled ->
        val number = (labeled.value as? CNPhoneNumber)?.stringValue?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        ContactNumber(contact.identifier, nameOf(contact), number, kindOf(labeled.label), labeled.label?.let { CNLabeledValue.localizedStringForLabel(it) }.orEmpty())
    }

    private fun nameOf(contact: CNContact) = CNContactFormatter.stringFromContact(contact, CNContactFormatterStyle.CNContactFormatterStyleFullName).orEmpty()

    private companion object {
        const val MOBILE = "mobile"
        const val MAX_LISTED = 6
        const val NO_CONTACTS = "Visor may not read the phone's contacts. Tell the wearer to allow Contacts in Visor, Settings > Phone access, " +
            "or to say the number."

        fun kindOf(label: String?): String = when (label) {
            CNLabelPhoneNumberMobile, CNLabelPhoneNumberiPhone -> MOBILE
            CNLabelHome -> "home"
            CNLabelWork -> "work"
            null -> "other"
            else -> CNLabeledValue.localizedStringForLabel(label).trim().lowercase().ifEmpty { "other" }
        }

        fun digits(s: String) = s.filter { it.isDigit() }.takeLast(9)

        fun plain(s: String) = s.trim().lowercase()
    }
}

private enum class Ring { RINGING, ALREADY, QUIET }

private enum class Sheet { SENT, CLOSED, OPEN, NONE }

/** Rings the iPhone so the wearer can find it: a loud tone that plays on silent, for [RING_MS] or until it is unlocked. Main thread. */
private class IosRinger {
    private var player: AVAudioPlayer? = null
    private val found = listOf(UIApplicationProtectedDataDidBecomeAvailable, UIApplicationDidBecomeActiveNotification).map { name ->
        NSNotificationCenter.defaultCenter.addObserverForName(name, null, NSOperationQueue.mainQueue) { _ -> stop() }
    }

    fun ring(): Ring {
        if (player?.playing == true) return Ring.ALREADY
        val session = AVAudioSession.sharedInstance()
        if (!session.setCategory(AVAudioSessionCategoryPlayback, null) || !PhoneAudio.take()) return Ring.QUIET
        val tone = AVAudioPlayer(data = tone().toData(), error = null)
        tone.numberOfLoops = -1
        tone.volume = 1f
        if (!tone.play()) {
            PhoneAudio.give()
            return Ring.QUIET
        }
        player = tone
        platform.darwin.dispatch_after(
            platform.darwin.dispatch_time(platform.darwin.DISPATCH_TIME_NOW, RING_MS * 1_000_000),
            dispatch_get_main_queue(),
        ) { if (player === tone) stop() }
        return Ring.RINGING
    }

    fun close() {
        stop()
        found.forEach(NSNotificationCenter.defaultCenter::removeObserver)
    }

    /** True when it was ringing. */
    fun stop(): Boolean {
        val tone = player ?: return false
        player = null
        tone.stop()
        PhoneAudio.give()
        return true
    }

    /** Two short beeps and a pause, a ring of its own as WAV, 16 kHz mono. */
    private fun tone(): ByteArray {
        val rate = 16_000
        val samples = ShortArray(rate) { i ->
            val t = i.toDouble() / rate
            val on = t < 0.15 || (t >= 0.25 && t < 0.4)
            if (!on) 0 else (kotlin.math.sin(2 * kotlin.math.PI * 1_400 * t) * 30_000).toInt().toShort()
        }
        val out = ByteArray(44 + samples.size * 2)
        fun put(at: Int, value: Int, bytes: Int) = repeat(bytes) { out[at + it] = (value shr (8 * it)).toByte() }
        "RIFF".encodeToByteArray().copyInto(out, 0)
        put(4, out.size - 8, 4)
        "WAVEfmt ".encodeToByteArray().copyInto(out, 8)
        put(16, 16, 4)
        put(20, 1, 2)
        put(22, 1, 2)
        put(24, rate, 4)
        put(28, rate * 2, 4)
        put(32, 2, 2)
        put(34, 16, 2)
        "data".encodeToByteArray().copyInto(out, 36)
        put(40, samples.size * 2, 4)
        samples.forEachIndexed { i, v -> put(44 + i * 2, v.toInt(), 2) }
        return out
    }

    companion object {
        const val RING_MS = 30_000L
    }
}

/** The internet the iPhone has, as the model reads it, kept up to date by a path monitor held as long as the watch. */
private class NetworkWatch {
    var words = "online"
        private set

    private val monitor = nw_path_monitor_create()

    fun close() = nw_path_monitor_cancel(monitor)

    init {
        nw_path_monitor_set_update_handler(monitor) { path ->
            words = when {
                nw_path_get_status(path) != nw_path_status_satisfied -> "no internet"
                nw_path_uses_interface_type(path, nw_interface_type_wifi) -> "on Wi-Fi"
                nw_path_uses_interface_type(path, nw_interface_type_cellular) -> "on mobile data"
                else -> "online"
            }
        }
        nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
        nw_path_monitor_start(monitor)
    }
}

/** The weather from Open-Meteo (open-meteo.com): free, with no key and no account, as Android asks it. */
private object OpenMeteo {
    class Place(val name: String, val latitude: Double, val longitude: Double)
    class Hour(val time: String, val celsius: Double, val sky: String)
    class Day(val date: String, val high: Double, val low: Double, val sky: String, val rain: Int?)
    class Forecast(val place: String, val celsius: Double, val feels: Double, val sky: String, val windKmh: Double, val humidity: Int, val hours: List<Hour>, val days: List<Day>)

    private const val HOURS = 5

    suspend fun place(name: String, language: String): Place? {
        val json = fetch("https://geocoding-api.open-meteo.com/v1/search?count=1&format=json&language=$language&name=${encoded(name)}")
        val found = (json["results"] as? JsonArray)?.firstOrNull()?.jsonObject ?: return null
        val label = listOf(found.text("name"), found.text("country")).filter { it.isNotBlank() }.distinct().joinToString(", ")
        return Place(label.ifEmpty { name }, found.number("latitude"), found.number("longitude"))
    }

    suspend fun forecast(place: Place, days: Int): Forecast {
        val json = fetch(
            "https://api.open-meteo.com/v1/forecast?latitude=${place.latitude}&longitude=${place.longitude}&timezone=auto" +
                "&forecast_days=$days&forecast_hours=${HOURS + 1}" +
                "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,is_day,wind_speed_10m" +
                "&hourly=temperature_2m,weather_code,is_day" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max",
        )
        val now = json.getValue("current").jsonObject
        val at = now.text("time")
        val hourly = json.getValue("hourly").jsonObject
        val times = hourly.getValue("time").jsonArray
        // The same local time format throughout, so later is greater.
        val hours = times.indices.map { i ->
            Hour(times[i].jsonPrimitive.content, hourly.numberAt("temperature_2m", i), sky(hourly.getValue("weather_code").jsonArray[i].jsonPrimitive.intOrNull ?: 3))
        }.filter { it.time > at }.take(HOURS)
        val daily = json.getValue("daily").jsonObject
        val dates = daily.getValue("time").jsonArray
        val dayList = dates.indices.map { i ->
            Day(
                dates[i].jsonPrimitive.content, daily.numberAt("temperature_2m_max", i), daily.numberAt("temperature_2m_min", i),
                sky(daily.getValue("weather_code").jsonArray[i].jsonPrimitive.intOrNull ?: 3),
                (daily["precipitation_probability_max"] as? JsonArray)?.getOrNull(i)?.let { (it as? JsonPrimitive)?.intOrNull },
            )
        }
        return Forecast(
            place.name, now.number("temperature_2m"), now.number("apparent_temperature"), sky(now.number("weather_code").toInt()),
            now.number("wind_speed_10m"), now.number("relative_humidity_2m").toInt(), hours, dayList,
        )
    }

    /** "Mon 9 Nov" for a date as Open-Meteo writes it. */
    fun dayName(date: String): String {
        val parse = NSDateFormatter().apply {
            dateFormat = "yyyy-MM-dd"
            locale = NSLocale(localeIdentifier = "en_US_POSIX")
            timeZone = NSTimeZone.timeZoneForSecondsFromGMT(0)
        }
        val day = parse.dateFromString(date) ?: return date
        return NSDateFormatter().apply {
            dateFormat = "EEE d MMM"
            locale = NSLocale(localeIdentifier = "en_US_POSIX")
            timeZone = NSTimeZone.timeZoneForSecondsFromGMT(0)
        }.stringFromDate(day)
    }

    // The WMO codes Open-Meteo uses: open-meteo.com/en/docs, "WMO Weather interpretation codes".
    private fun sky(code: Int): String = when (code) {
        0, 1 -> "clear"
        2 -> "partly cloudy"
        45, 48 -> "fog"
        in 51..57 -> "drizzle"
        in 61..67, in 80..82 -> "rain"
        in 71..77, 85, 86 -> "snow"
        in 95..99 -> "thunderstorms"
        else -> "cloudy"
    }

    private suspend fun fetch(url: String): JsonObject {
        val body = get(url, "application/json") ?: error("no answer")
        return Json.parseToJsonElement(body.decodeToString()).jsonObject
    }

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.content.orEmpty()
    private fun JsonObject.number(key: String) = (this[key] as? JsonPrimitive)?.doubleOrNull ?: 0.0
    private fun JsonObject.numberAt(key: String, i: Int) = ((this[key] as? JsonArray)?.getOrNull(i) as? JsonPrimitive)?.doubleOrNull ?: 0.0
}
