@file:OptIn(KitInternal::class)

package com.macedonga.visor.phone

import android.content.Context
import android.text.format.DateFormat
import androidx.core.text.util.LocalePreferences
import androidx.core.text.util.LocalePreferences.TemperatureUnit
import com.macedonga.visor.R
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.dat.ToolkitSession
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Layout
import com.macedonga.visor.kit.protocol.LayoutAlign
import com.macedonga.visor.kit.protocol.LayoutBox
import com.macedonga.visor.kit.protocol.LayoutIconName
import com.macedonga.visor.kit.protocol.LayoutStyle
import com.macedonga.visor.kit.protocol.header
import com.macedonga.visor.kit.protocol.stat
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.settings.CardsOnDisplay
import com.macedonga.visor.ui.phoneLocale
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One event on the calendar card, its time and place already in the wearer's words. */
class CardEvent(val title: String, val time: String, val place: String?)

/**
 * The calendar and the weather as cards on the Display when the assistant reads them, if the wearer chose that (#106).
 * A card stays until the wearer taps Close or goes back, or for [SHOW_MS].
 */
@Singleton
class DisplayCards @Inject constructor(
    @ApplicationContext private val context: Context,
    private val choice: CardsOnDisplay,
    private val toolkit: Provider<ToolkitSession>,
    private val glasses: Provider<GlassesConnection>,
    private val log: EventLog,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    private var shown: Job? = null

    private val wanted: Boolean get() = choice.on.value && isDisplayBuild(glasses.get().state.value.info?.build)

    internal fun weather(f: OpenMeteo.Forecast) {
        if (wanted) show("weather", weatherCard(f))
    }

    fun calendar(title: String, events: List<CardEvent>) {
        if (wanted) show("calendar", calendarCard(title, events))
    }

    /** Takes the card down now, so another of Visor's layouts can show. */
    suspend fun dismiss() = lock.withLock {
        shown?.cancelAndJoin()
        shown = null
    }

    private fun show(what: String, card: Layout) {
        scope.launch {
            lock.withLock {
                shown?.cancelAndJoin()
                shown = scope.launch { hold(what, card) }
            }
        }
    }

    private suspend fun hold(what: String, card: Layout) {
        val session = toolkit.get()
        try {
            withTimeoutOrNull(SHOW_MS) {
                coroutineScope {
                    // Listening before the card shows, so a quick tap is not missed. The state's first value is the one before.
                    val ended = async(start = CoroutineStart.UNDISPATCHED) {
                        merge(session.clicks(APP).filter { it.id == CLOSE }.map { }, session.state(APP).drop(1).filter { !it.showing }.map { }).first()
                    }
                    session.show(APP, card)
                    ended.await()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.add("Phone: the $what card did not show on the Display: ${e.message}")
        } finally {
            withContext(NonCancellable) { runCatching { session.close(APP) } }
        }
    }

    private fun weatherCard(f: OpenMeteo.Forecast) = Layout {
        padding = 40
        gap = 20
        header(LayoutIconName.CLOUD, f.place)
        row {
            gap = 16
            crossAlign = LayoutAlign.CENTER
            column {
                grow = 1.0
                gap = 4
                val today = f.days.firstOrNull()
                if (today != null) stat(degrees(f.celsius), context.getString(R.string.weather_high_low, degrees(today.high), degrees(today.low)))
                else stat(degrees(f.celsius))
                text(context.getString(f.sky.label)) { maxLines = 1 }
            }
            icon(f.sky.icon(f.day)) { size = 112 }
        }
        if (f.days.size > 1) {
            val day = DateTimeFormatter.ofPattern("EEE", Locale.getDefault())
            f.days.drop(1).take(DAYS_SHOWN).forEach { d ->
                row {
                    gap = 16
                    crossAlign = LayoutAlign.CENTER
                    text(d.date.format(day)) { grow = 1.0; maxLines = 1 }
                    icon(d.sky.icon(true)) { size = 40 }
                    text("${degrees(d.high)}  ${degrees(d.low)}") { style = LayoutStyle.META; maxLines = 1 }
                }
            }
        } else if (f.hours.isNotEmpty()) {
            val hour = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "H:mm" else "h a", Locale.getDefault())
            row {
                align = LayoutAlign.SPACE_BETWEEN
                f.hours.forEach { h ->
                    column {
                        gap = 8
                        text(h.time.format(hour)) { style = LayoutStyle.META; align = LayoutAlign.CENTER; maxLines = 1 }
                        icon(h.sky.icon(h.day)) { size = 48; alignSelf = LayoutAlign.CENTER }
                        text(degrees(h.celsius)) { align = LayoutAlign.CENTER; maxLines = 1 }
                    }
                }
            }
        }
        close()
    }

    private fun calendarCard(title: String, events: List<CardEvent>) = Layout {
        padding = 40
        gap = 16
        header(LayoutIconName.CALENDAR, title)
        if (events.isEmpty()) text(context.getString(R.string.card_calendar_empty)) { style = LayoutStyle.META }
        events.take(EVENTS_SHOWN).forEach { e ->
            column {
                gap = 2
                text(e.title) { maxLines = 1 }
                text(listOfNotNull(e.time, e.place).joinToString(", ")) { style = LayoutStyle.META; maxLines = 1 }
            }
        }
        val more = events.size - EVENTS_SHOWN
        if (more > 0) text(context.resources.getQuantityString(R.plurals.card_calendar_more, more, more)) { style = LayoutStyle.META }
        close()
    }

    private fun LayoutBox.close() = buttons {
        align = LayoutAlign.CENTER
        button(CLOSE, context.getString(R.string.card_close)) { style = LayoutStyle.SECONDARY }
    }

    /** [celsius] as a card shows it, "18°", in the phone's unit. */
    private fun degrees(celsius: Double): String =
        Math.round(if (LocalePreferences.getTemperatureUnit(phoneLocale()) == TemperatureUnit.FAHRENHEIT) celsius * 9 / 5 + 32 else celsius).toString() + "°"

    private companion object {
        const val APP = "com.macedonga.visor"
        const val CLOSE = "close"
        const val SHOW_MS = 30_000L
        const val DAYS_SHOWN = 3
        const val EVENTS_SHOWN = 4
    }
}
