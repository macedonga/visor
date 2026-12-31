@file:OptIn(KitInternal::class)

package com.macedonga.visor.outside

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.macedonga.visor.band.BandLink
import com.macedonga.visor.band.Bands
import com.macedonga.visor.computers.GlassesAnswers
import com.macedonga.visor.computers.PairShelf
import com.macedonga.visor.connection.GlassesService
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.Shutter
import com.macedonga.visor.core.connection.Teleprompter
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.core.media.Kept
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.core.media.MediaImport
import com.macedonga.visor.core.protocol.Dat
import com.macedonga.visor.core.protocol.ServiceId
import com.macedonga.visor.dat.BriefingCards
import com.macedonga.visor.dat.ToolkitSession
import com.macedonga.visor.home.LastSeen
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.CardClick
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.Finger
import com.macedonga.visor.kit.protocol.Gesture
import com.macedonga.visor.kit.protocol.GestureAction
import com.macedonga.visor.kit.protocol.GlassesInput
import com.macedonga.visor.kit.protocol.InputAction
import com.macedonga.visor.kit.protocol.InputSource
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Methods
import com.macedonga.visor.kit.protocol.RawMessage
import com.macedonga.visor.kit.protocol.Topics
import com.macedonga.visor.kit.protocol.problem
import com.macedonga.visor.kit.server.Caller
import com.macedonga.visor.kit.server.Routes
import com.macedonga.visor.pairs.Looks
import com.macedonga.visor.pairs.Pairs
import com.macedonga.visor.programs.BandAnswers
import com.macedonga.visor.programs.Conversations
import com.macedonga.visor.programs.GlassesMotion
import com.macedonga.visor.programs.PhoneAnswers
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull

/** What the VDK's methods and topics do in Visor: each one is a thing Visor already does for its own screens. */
@Singleton
class KitRoutes @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: GlassesConnection,
    private val shutter: Shutter,
    private val media: MediaImport,
    private val teleprompter: Teleprompter,
    private val band: BandLink,
    private val bands: Bands,
    private val lastSeen: LastSeen,
    private val voices: KitVoices,
    private val tools: KitTools,
    private val notices: KitNotices,
    private val developer: DeveloperMode,
    private val pairs: Pairs,
    private val looks: Looks,
    private val live: LiveStream,
    private val kitLive: KitLive,
    private val transcripts: KitTranscripts,
    private val settings: KitSettings,
    private val conversations: Conversations,
    private val toolkit: ToolkitSession,
    private val motion: GlassesMotion,
    private val briefing: BriefingCards,
) {
    // What a computer asks too, in one body for both phones.
    private val glasses = object : GlassesAnswers(
        connection, shutter, media, live, lastSeen,
        object : PairShelf {
            override val all get() = pairs.all

            // Visor reads its pairs from the identity store when its home first asks; after a fresh start, the kit asks.
            override suspend fun read() {
                if (pairs.stored.value != null) return
                pairs.refresh()
                withTimeoutOrNull(READ_MS) { pairs.stored.first { it != null } }
            }

            override fun connect(serial: String) {
                if (GlassesService.isOff(context)) throw KitException(ErrorCode.NOT_CONNECTED, "Visor is off on the phone. The person turns it on there.")
                pairs.connect(serial)
            }
        },
        looks, bands, { media.index.entries.value[it] }, { GlassesService.reconnect(context) },
    ) {
        /** A capture in the gallery, which the caller may now read without a media permission. */
        override fun share(caller: Caller, kept: Kept) {
            // A network client's or web app's name is no package, though it could match one.
            if (caller.shell || caller.network) return
            try {
                context.grantUriPermission(caller.packageName, Uri.parse(kept.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: SecurityException) {
                // The app then needs its own permission to read photos and videos.
            }
        }
    }

    // The Display forwards the gestures of a band it keeps through a toolkit session, which needs no toolkit app.
    private val answers = PhoneAnswers(
        connection, live, lastSeen, glasses, kitLive, settings,
        BandAnswers(connection, band, bands) { app -> toolkit.inputs(app).filter { it.source == Dat.INPUT_EMG }.map(::kitGesture) },
        teleprompter, motion, conversations, voices, tools,
    )

    fun routes(): Routes = Routes().apply {
        answers.into(this)
        // On a Display the touchpad and the band come through a toolkit session, which needs no toolkit app: the Display
        // does not push their gestures on svc28.
        stream(Topics.GLASSES_INPUTS) { caller, request ->
            val wanted = request.sources
            val session = isDisplayBuild(connection.state.value.info?.build) &&
                (wanted == null || InputSource.TOUCHPAD in wanted || InputSource.BAND in wanted)
            // While a layout shows, the toolkit app's navigation gives the swipes as nav, so the session's go.
            val gestures = toolkit.inputs(caller.packageName).mapNotNull(::sessionInput)
                .filter { !(toolkit.navigating && it.action in NAV_ACTIONS) }
            (if (session) merge(answers.inputs(), gestures, toolkit.navigation(request.keepBack).mapNotNull(::navigationInput)) else answers.inputs())
                .filter { wanted?.contains(it.source) ?: true }
        }
        stream(Topics.VOICE_TRANSCRIPTS) { caller, request -> transcripts.transcripts(caller, request) }
        // Layouts come from Meta's toolkit app, through a toolkit session of Visor's own.
        answer(Methods.DISPLAY_LAYOUT_SHOW) { caller, layout -> answers.requireDisplay(); toolkit.show(caller.packageName, layout) }
        answer(Methods.DISPLAY_LAYOUT_CLOSE) { caller, _ -> toolkit.close(caller.packageName) }
        answer(Methods.DISPLAY_CARDS_SET) { caller, card ->
            answers.requireDisplay()
            card.problem()?.let { throw KitException(ErrorCode.INVALID_PARAMS, it) }
            briefing.set(caller.packageName, card.id, card.name, card.icon.id, card.layout, card.detail)
        }
        answer(Methods.DISPLAY_CARDS_REMOVE) { caller, removal -> briefing.remove(caller.packageName, removal.id) }
        stream(Topics.DISPLAY_LAYOUT_CLICKS) { caller, _ -> toolkit.clicks(caller.packageName) }
        stream(Topics.DISPLAY_CARDS_CLICKS) { caller, _ ->
            briefing.clicks.filter { it.card.app == caller.packageName }.map { CardClick(it.card.id, it.id, it.time) }
        }
        stream(Topics.DISPLAY_LAYOUT_STATE) { caller, _ -> toolkit.state(caller.packageName) }
        stream(Topics.DISPLAY_VIDEO) { caller, _ -> toolkit.video(caller.packageName) }
        answer(Methods.NOTIFY_POST) { caller, notice -> notices.post(caller.packageName, notice) }
        answer(Methods.NOTIFY_REMOVE) { caller, removal -> notices.remove(caller.packageName, removal.id) }
        answer(Methods.RAW_SEND) { _, send ->
            requireRaw(send.service)
            glasses.ready()
            val payload = try {
                Base64.getDecoder().decode(send.payload)
            } catch (e: IllegalArgumentException) {
                throw KitException(ErrorCode.INVALID_PARAMS, "The payload is not Base64.")
            }
            connection.submit { it.sendOnService(send.service, send.type, payload) }
        }
        stream(Topics.RAW_MESSAGES) { _, filter ->
            requireRaw(filter.service)
            connection.serviceData.filter { it.serviceId == filter.service }.map {
                RawMessage(it.serviceId, it.messageType, Base64.getEncoder().encodeToString(it.payload), System.currentTimeMillis())
            }
        }
    }

    /** Raw access is for research: only while Developer mode is on, and never to the services Visor keeps to itself. */
    private fun requireRaw(service: Int) {
        if (!developer.on.value) throw KitException(ErrorCode.UNSUPPORTED, "Raw access needs Developer mode on in Visor.")
        if (service in KEPT_SERVICES) throw KitException(ErrorCode.REFUSED, "Visor keeps service $service to itself.")
    }

    // A touchpad or band gesture forwarded by a toolkit session, as DAT names them.
    private fun sessionInput(input: Dat.SessionInput): GlassesInput? = GlassesInput(
        source = when (input.source) {
            Dat.INPUT_CAPTOUCH -> InputSource.TOUCHPAD
            Dat.INPUT_EMG -> InputSource.BAND
            else -> return null
        },
        action = SESSION_INPUTS[input.gesture] ?: InputAction("unknown"),
        time = System.currentTimeMillis(),
    )

    // The toolkit app's navigation, as DAT gives it.
    private fun navigationInput(n: Dat.Navigation): GlassesInput? {
        val source = when (n.source) {
            Dat.NAV_TOUCHPAD -> InputSource.TOUCHPAD
            Dat.NAV_BAND, Dat.NAV_BAND_DRAG -> InputSource.BAND
            else -> return null
        }
        val action = when (n.kind) {
            Dat.NAV -> NAV_DIRECTIONS[n.direction]
            Dat.SELECT -> InputAction.SELECT
            Dat.BACK -> InputAction.BACK
            Dat.DRAG -> DRAG_ACTIONS[n.dragAction]
            else -> null
        } ?: return null
        val drag = n.kind == Dat.DRAG
        return GlassesInput(
            source = source,
            action = action,
            time = System.currentTimeMillis(),
            x = n.x.toDouble().takeIf { drag },
            y = n.y.toDouble().takeIf { drag },
            dx = n.dx.toDouble().takeIf { drag },
            dy = n.dy.toDouble().takeIf { drag },
        )
    }

    private fun kitGesture(input: Dat.SessionInput) = Gesture(
        finger = when (input.actuator) {
            3 -> Finger.THUMB
            4 -> Finger.INDEX
            5 -> Finger.MIDDLE
            else -> Finger("unknown")
        },
        action = SESSION_GESTURES[input.gesture] ?: GestureAction.UNKNOWN,
        // The glasses forward the gesture as the band made it out: an app reading [Gesture.derived] gets it too.
        derived = SESSION_GESTURES[input.gesture] ?: GestureAction.UNKNOWN,
        time = System.currentTimeMillis(),
    )

    private companion object {
        // A raw message there can lock the pair out: identity and ownership (36), the link's authentication (54
        // AirShield, 79 constellation), and firmware updates (29).
        val KEPT_SERVICES = setOf(ServiceId.IDENTITY.value, 54, 79, 29)
        const val READ_MS = 3_000L

        val SESSION_INPUTS = mapOf(
            1 to InputAction.TAP, 2 to InputAction.DOUBLE_TAP, 3 to InputAction.TRIPLE_TAP, 4 to InputAction.TAP_HOLD,
            5 to InputAction.NAV_UP, 6 to InputAction.NAV_DOWN, 7 to InputAction.NAV_LEFT, 8 to InputAction.NAV_RIGHT,
        )
        val NAV_ACTIONS = setOf(InputAction.NAV_UP, InputAction.NAV_DOWN, InputAction.NAV_LEFT, InputAction.NAV_RIGHT)
        val NAV_DIRECTIONS = mapOf(1 to InputAction.NAV_UP, 2 to InputAction.NAV_DOWN, 3 to InputAction.NAV_LEFT, 4 to InputAction.NAV_RIGHT)
        val DRAG_ACTIONS = mapOf(1 to InputAction.DRAG_START, 2 to InputAction.DRAG_MOVE, 3 to InputAction.DRAG_END)
        val SESSION_GESTURES = mapOf(
            1 to GestureAction.TAP, 2 to GestureAction.DOUBLE_TAP, 3 to GestureAction("triple_tap"), 4 to GestureAction.HOLD,
            5 to GestureAction.UP, 6 to GestureAction.DOWN, 7 to GestureAction.LEFT, 8 to GestureAction.RIGHT,
        )
    }
}
