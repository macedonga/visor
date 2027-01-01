package com.macedonga.visor.phone

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ContentUris
import android.content.Context
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.os.Build
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.CallLog
import android.provider.Telephony
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.telecom.TelecomManager
import androidx.core.text.util.LocalePreferences
import androidx.core.text.util.LocalePreferences.TemperatureUnit
import com.macedonga.visor.connection.PhoneCallControl
import com.macedonga.visor.connection.PhoneMessages
import com.macedonga.visor.connection.PhonePosition
import com.macedonga.visor.core.assistant.Handset
import com.macedonga.visor.R
import com.macedonga.visor.core.assistant.HandsetDone
import com.macedonga.visor.core.assistant.PhoneChat
import com.macedonga.visor.core.assistant.Reminders
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.notify.NotifyApps
import com.macedonga.visor.ui.allows
import com.macedonga.visor.ui.phoneLocale
import com.macedonga.visor.ui.temperatureWords
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The phone's own things for the model, in words it reads back to the wearer. */
@Singleton
class PhoneLine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val contacts: ContactFinder,
    private val calls: PhoneCallControl,
    private val messages: PhoneMessages,
    private val ringer: PhoneRinger,
    private val position: PhonePosition,
    private val log: EventLog,
    private val confirm: DisplayConfirm,
    private val cards: DisplayCards,
    private val apps: NotifyApps,
    override val reminders: Reminders,
    override val datebook: PhoneDatebook,
) : Handset {

    override suspend fun call(who: String, kind: String, whatsApp: Boolean): HandsetDone = withContext(Dispatchers.IO) {
        if (!whatsApp && !context.allows(Manifest.permission.CALL_PHONE)) {
            return@withContext HandsetDone(
                "Visor may not place calls. Tell the wearer to allow Place and answer calls in Visor, Settings > Phone access.", failed = true,
            )
        }
        if (inCall()) return@withContext HandsetDone("A call is already under way on the phone.", failed = true)
        val number = when (val pick = contacts.pick(who, kind)) {
            is Pick.Not -> return@withContext unpicked(pick)
            is Pick.One -> pick.number
        }
        confirm.ask(context.getString(R.string.confirm_call_title, number.name.ifEmpty { number.number }), number.number,
            context.getString(R.string.confirm_call), number.name)?.let { return@withContext it }
        val why = if (whatsApp) calls.whatsAppCall(number.number) else calls.call(number.number)
        log.add("Phone: ${if (why == null) "calling" else "could not call"} ${number.label}${if (whatsApp) " on WhatsApp" else ""}${why?.let { ": $it" }.orEmpty()}")
        // For a contact found by name only: a number the wearer said brings back none of its owner's others.
        val others = if (why == PhoneCallControl.NOT_ON_WHATSAPP && number.contact != 0L) calls.whatsAppNumbers(number.number) else emptyList()
        val instead = if (others.isEmpty()) "" else " WhatsApp has ${others.joinToString(" and ")} for them: ask the wearer before calling another number."
        if (why != null) HandsetDone("The call to ${number.label} did not start: $why.$instead", failed = true, subject = number.name)
        else HandsetDone("Calling ${number.label}${if (whatsApp) " on WhatsApp" else ""}. Say only that, in a few words.", subject = number.name)
    }

    private fun unpicked(pick: Pick.Not): HandsetDone {
        log.add("Phone: nobody to call or text yet: ${pick.why}")
        return HandsetDone(pick.text, failed = !pick.ask, asked = pick.ask)
    }

    override suspend fun text(who: String, kind: String, message: String): HandsetDone = withContext(Dispatchers.IO) {
        if (!context.allows(Manifest.permission.SEND_SMS)) {
            return@withContext HandsetDone(
                "Visor may not send texts. Tell the wearer to allow Text messages in Visor, Settings > Phone access.", failed = true,
            )
        }
        val number = when (val pick = contacts.pick(who, kind)) {
            is Pick.Not -> return@withContext unpicked(pick)
            is Pick.One -> pick.number
        }
        confirm.ask(context.getString(R.string.confirm_text_title, number.name.ifEmpty { number.number }), message,
            context.getString(R.string.confirm_send), number.name)?.let { return@withContext it }
        val why = messages.text(number.number, message)
        log.add("Phone: ${if (why == null) "texted" else "could not text"} ${number.label}${why?.let { ": $it" }.orEmpty()}")
        if (why != null) HandsetDone("The text to ${number.label} did not go: $why.", failed = true, subject = number.name)
        else HandsetDone("Sent to ${number.label}: \"$message\".", subject = number.name)
    }

    override suspend fun texts(names: Boolean, wanted: (name: String, app: String) -> Boolean): List<PhoneChat>? = withContext(Dispatchers.IO) {
        val pkg = Telephony.Sms.getDefaultSmsPackage(context)
        if (!context.allows(Manifest.permission.READ_SMS) || pkg in apps.muted.value) return@withContext null
        val app = runCatching { context.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() } }.getOrDefault("Text messages")
        runCatching { messages.lately(app, names, wanted) }.onFailure { log.add("Phone: the texts could not be read: ${it.message}") }.getOrNull()
    }

    override suspend fun recentCalls(count: Int, missed: Boolean, names: Boolean): HandsetDone = withContext(Dispatchers.IO) {
        if (!context.allows(Manifest.permission.READ_CALL_LOG)) {
            return@withContext HandsetDone(
                "Visor may not read the call history. Tell the wearer to allow Call history in Visor, Settings > Phone access.", failed = true,
            )
        }
        val lines = runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
                if (missed) "${CallLog.Calls.TYPE} = ${CallLog.Calls.MISSED_TYPE}" else null, null, "${CallLog.Calls.DATE} DESC",
            )?.use { c ->
                buildList {
                    while (size < count && c.moveToNext()) {
                        val name = c.getString(0)?.takeIf { names && it.isNotBlank() }
                        val number = c.getString(1)?.takeIf { it.isNotBlank() } ?: "a hidden number"
                        val who = if (name != null) "$name ($number)" else number
                        val what = when (c.getInt(2)) {
                            CallLog.Calls.MISSED_TYPE -> "missed call from $who"
                            CallLog.Calls.OUTGOING_TYPE -> "call to $who"
                            CallLog.Calls.REJECTED_TYPE -> "declined call from $who"
                            CallLog.Calls.BLOCKED_TYPE -> "blocked call from $who"
                            CallLog.Calls.VOICEMAIL_TYPE -> "voicemail from $who"
                            else -> "call from $who"
                        }
                        val minutes = c.getLong(4) / 60
                        add("$what, ${clock(c.getLong(3))}${if (minutes > 0) ", $minutes min" else ""}")
                    }
                }
            }.orEmpty()
        }.getOrElse { return@withContext HandsetDone("The call history could not be read: ${it.message}.", failed = true) }
        HandsetDone(lines.joinToString("\n").ifEmpty { if (missed) "No missed calls." else "The call history is empty." })
    }

    override suspend fun findPhone(stop: Boolean): HandsetDone {
        if (stop) return HandsetDone(if (ringer.stop()) "The phone stopped ringing." else "The phone was not ringing.")
        val (started, why) = ringer.ring()
        if (!started) return HandsetDone("The phone is ringing already.")
        log.add("Phone: ringing so the wearer can find it")
        val seconds = PhoneRinger.RING_MS / 1000
        return HandsetDone("The phone rings for $seconds seconds, or until its screen turns on${why?.let { "; $it" }.orEmpty()}.")
    }

    override suspend fun location(): HandsetDone {
        val fix = here().getOrElse { return HandsetDone(it.message.orEmpty(), failed = true) }
        val place = geocoded(fix)?.let(::addressOf)
        val minutes = (System.currentTimeMillis() - fix.time) / 60_000
        val where = "%.5f, %.5f, within %d m".format(Locale.ROOT, fix.latitude, fix.longitude, fix.accuracy.toInt()) +
            if (minutes > 0) ", $minutes min ago" else ""
        return HandsetDone(if (place != null) "$place ($where)." else "No address is known for it ($where).")
    }

    override suspend fun weather(place: String, days: Int): HandsetDone = withContext(Dispatchers.IO) {
        val spot = if (place.isNotEmpty()) {
            runCatching { OpenMeteo.place(place, Locale.getDefault().language) }
                .getOrElse { return@withContext HandsetDone("The weather service did not answer: ${it.message}.", failed = true) }
                ?: return@withContext HandsetDone("No place called $place is known to the weather service. Ask the wearer where they mean.", failed = true)
        } else {
            // The weather needs only the town, so a fix from the last half hour beats waiting up to 8 s for a new one indoors.
            val fix = here(recentMs = RECENT_MS).getOrElse { return@withContext HandsetDone(it.message.orEmpty(), failed = true) }
            val found = geocoded(fix)
            // About a kilometre, as the Display itself asks for its weather: the service gets no more than that.
            OpenMeteo.Place(
                found?.locality ?: found?.subAdminArea ?: found?.adminArea ?: context.getString(R.string.weather_here),
                Math.round(fix.latitude * 100) / 100.0, Math.round(fix.longitude * 100) / 100.0,
            )
        }
        val f = runCatching { OpenMeteo.forecast(spot, days) }
            .getOrElse { return@withContext HandsetDone("The weather could not be fetched: ${it.message}.", failed = true) }
        log.add("Phone: the weather for ${spot.name}, from Open-Meteo")
        cards.weather(f)
        val wind = if (LocalePreferences.getTemperatureUnit(phoneLocale()) == TemperatureUnit.FAHRENHEIT) "%.0f mph".format(Locale.ROOT, f.windKmh * 0.621371)
            else "%.0f km/h".format(Locale.ROOT, f.windKmh)
        val now = "${f.place}, from Open-Meteo: now ${temperatureWords(f.celsius)}, feels like ${temperatureWords(f.feels)}, ${f.sky.words}, " +
            "wind $wind, humidity ${f.humidity}%."
        val hours = f.hours.joinToString(", ") { "${it.time.format(HOUR)} ${temperatureWords(it.celsius)} ${it.sky.words}" }
        val daily = f.days.mapIndexed { i, d ->
            val day = when (i) {
                0 -> "Today"
                1 -> "Tomorrow"
                else -> d.date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))
            }
            "$day: ${d.sky.words}, high ${temperatureWords(d.high)}, low ${temperatureWords(d.low)}" + d.rain?.let { ", rain chance $it%" }.orEmpty()
        }
        HandsetDone((listOf(now) + listOfNotNull(hours.ifEmpty { null }?.let { "Next hours: $it." }) + daily.map { "$it." }).joinToString(" "))
    }

    /** Where the phone is now, or why that is not known, in words for the model. A known fix younger than [recentMs] skips the wait. */
    private suspend fun here(recentMs: Long = 0): Result<Location> {
        if (!context.allows(Manifest.permission.ACCESS_FINE_LOCATION) && !context.allows(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            return Result.failure(IllegalStateException("Visor may not use the phone's location. Tell the wearer to allow Location in Visor, Settings > Phone access."))
        }
        if (!position.enabled()) return Result.failure(IllegalStateException("Location is off on the phone; the wearer turns it on in the phone's quick settings."))
        val now = System.currentTimeMillis()
        val fix = position.fix()?.takeIf { now - it.time < recentMs } ?: position.freshFix(FIX_MS) ?: position.fix()?.takeIf { now - it.time < STALE_MS }
            ?: return Result.failure(
                IllegalStateException(
                    "The phone could not tell where it is just now." + if (!context.allows(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
                        " With Visor in the background, Android needs Location set to Allow all the time, in Visor, Settings > Phone access."
                    } else "",
                ),
            )
        return Result.success(fix)
    }

    override fun status(): HandsetDone {
        val battery = context.getSystemService(BatteryManager::class.java)
        val level = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        val charging = battery?.isCharging == true
        val net = context.getSystemService(ConnectivityManager::class.java)?.let { it.getNetworkCapabilities(it.activeNetwork) }
        val online = when {
            net == null || !net.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> "no internet"
            net.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "on Wi-Fi"
            net.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "on mobile data"
            else -> "online"
        }
        val sound = when (context.getSystemService(AudioManager::class.java)?.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "silent"
            AudioManager.RINGER_MODE_VIBRATE -> "on vibrate"
            else -> "ringing"
        }
        val quiet = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter
            ?.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN } == true
        val power = if (level == null) "battery unknown" else "battery $level%${if (charging) ", charging" else ""}"
        return HandsetDone("The phone: $power, $online, $sound${if (quiet) ", Do not disturb on" else ""}.")
    }

    override suspend fun calendar(from: Int, days: Int): HandsetDone = withContext(Dispatchers.IO) {
        if (!context.allows(Manifest.permission.READ_CALENDAR)) {
            return@withContext HandsetDone("Visor may not read the calendar. Tell the wearer to allow Calendar in Visor, Settings > Phone access.", failed = true)
        }
        val zone = ZoneId.systemDefault()
        val first = LocalDate.now().plusDays(from.toLong())
        val start = first.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = first.plusDays(days.toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
        val uri = Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, start); ContentUris.appendId(it, end) }.build()
        val clock = DateFormat.getTimeFormat(context)
        val shown = mutableListOf<CardEvent>()
        val events = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY, Instances.EVENT_LOCATION),
                "${Instances.VISIBLE} = 1 AND (${Instances.STATUS} IS NULL OR ${Instances.STATUS} != ${Events.STATUS_CANCELED})" +
                    " AND (${Instances.SELF_ATTENDEE_STATUS} IS NULL OR ${Instances.SELF_ATTENDEE_STATUS} != ${Attendees.ATTENDEE_STATUS_DECLINED})",
                null, "${Instances.BEGIN} ASC",
            )?.use { c ->
                buildList {
                    while (size < MAX_EVENTS && c.moveToNext()) {
                        val title = c.getString(0)?.takeIf { it.isNotBlank() } ?: "(no title)"
                        val allDay = c.getInt(3) != 0
                        // An all-day event is stored at midnight UTC.
                        val at = Instant.ofEpochMilli(c.getLong(1)).atZone(if (allDay) ZoneOffset.UTC else zone)
                        val until = Instant.ofEpochMilli(c.getLong(2)).atZone(zone)
                        val day = at.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))
                        val time = if (allDay) "all day" else at.format(HOUR) + "-" + until.format(HOUR)
                        val where = c.getString(4)?.takeIf { it.isNotBlank() }
                        add("$day, $time: $title${where?.let { " at $it" }.orEmpty()}")
                        // The card's line, in the wearer's language: the day only when it covers several.
                        val dayMs = at.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
                        val hours = if (allDay) context.getString(R.string.card_all_day) else clock.format(Date(c.getLong(1))) + " - " + clock.format(Date(c.getLong(2)))
                        val cardDay = if (days > 1) DateUtils.formatDateTime(context, dayMs, CARD_DAY) + ", " else ""
                        shown += CardEvent(title, cardDay + hours, where)
                    }
                }
            }.orEmpty()
        }.getOrElse { return@withContext HandsetDone("The calendar could not be read: ${it.message}.", failed = true) }
        val span = when {
            days == 1 && from == 0 -> "today"
            days == 1 && from == 1 -> "tomorrow"
            else -> "those days"
        }
        cards.calendar(
            when (span) {
                "today" -> context.getString(R.string.card_today)
                "tomorrow" -> context.getString(R.string.card_tomorrow)
                else -> DateUtils.formatDateRange(context, start, end, CARD_DAY)
            },
            shown,
        )
        HandsetDone(events.joinToString("\n").ifEmpty { "Nothing on the calendar $span." })
    }

    /** [found]'s street address, as one line. */
    private fun addressOf(found: Address): String? =
        found.getAddressLine(0) ?: listOfNotNull(found.thoroughfare, found.locality, found.countryName).joinToString(", ").ifEmpty { null }

    /** What the phone's geocoder knows of [fix], in the phone's language. */
    private suspend fun geocoded(fix: Location): Address? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.getDefault())
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            withTimeoutOrNull(GEOCODE_MS) {
                suspendCancellableCoroutine { done ->
                    geocoder.getFromLocation(fix.latitude, fix.longitude, 1, object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) { if (done.isActive) done.resume(addresses.firstOrNull()) }
                        override fun onError(errorMessage: String?) { if (done.isActive) done.resume(null) }
                    })
                }
            }
        } else {
            @Suppress("DEPRECATION")
            withContext(Dispatchers.IO) { runCatching { geocoder.getFromLocation(fix.latitude, fix.longitude, 1)?.firstOrNull() }.getOrNull() }
        }
    }

    @SuppressLint("MissingPermission") // checked with allows()
    private fun inCall(): Boolean = context.allows(Manifest.permission.READ_PHONE_STATE) &&
        runCatching { context.getSystemService(TelecomManager::class.java)?.isInCall == true }.getOrDefault(false)

    private companion object {
        const val FIX_MS = 8_000L
        const val STALE_MS = 15 * 60_000L
        const val RECENT_MS = 30 * 60_000L
        const val GEOCODE_MS = 5_000L
        const val MAX_EVENTS = 25
        const val CARD_DAY = DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or
            DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR
        val HOUR: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

        /** "today 14:02", "yesterday 9:30" or "Mon 9 Nov 14:02", as the model reads a time. */
        fun clock(time: Long): String {
            val at = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
            val day = at.toLocalDate()
            val today = LocalDate.now()
            val hour = at.format(DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH))
            return when (day) {
                today -> "today $hour"
                today.minusDays(1) -> "yesterday $hour"
                else -> at.format(DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH))
            }
        }
    }
}
