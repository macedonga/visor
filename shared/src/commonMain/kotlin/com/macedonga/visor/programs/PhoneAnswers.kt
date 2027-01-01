@file:OptIn(KitInternal::class)

package com.macedonga.visor.programs

import com.macedonga.visor.computers.Computers
import com.macedonga.visor.computers.GlassesAnswers
import com.macedonga.visor.computers.LiveAnswers
import com.macedonga.visor.computers.SettingsAnswers
import com.macedonga.visor.computers.ToolOffers
import com.macedonga.visor.computers.kitInput
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.PrompterLook
import com.macedonga.visor.core.connection.PrompterPhase
import com.macedonga.visor.core.connection.SVC_STATUS
import com.macedonga.visor.core.connection.Teleprompter
import com.macedonga.visor.core.connection.decodeInputs
import com.macedonga.visor.core.connection.isDeviceStateType
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.core.connection.isDisplayProduct
import com.macedonga.visor.core.connection.productId
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.home.SeenBook
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.Feeds
import com.macedonga.visor.kit.protocol.GlassesInput
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Methods
import com.macedonga.visor.kit.protocol.MotionRequest
import com.macedonga.visor.kit.protocol.PrompterRequest
import com.macedonga.visor.kit.protocol.SpeakRequest
import com.macedonga.visor.kit.protocol.Topics
import com.macedonga.visor.kit.server.Routes
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull

/** What both phones answer programs, apps and linked computers, in one body: each is a thing Visor already does for its own screens. */
class PhoneAnswers(
    private val connection: GlassesConnection,
    private val live: LiveStream,
    private val seen: SeenBook,
    private val glasses: GlassesAnswers,
    private val camera: LiveAnswers,
    private val settings: SettingsAnswers,
    private val band: BandAnswers,
    private val teleprompter: Teleprompter,
    private val motion: GlassesMotion,
    private val conversations: Conversations,
    private val voices: ProgramVoices,
    private val tools: ToolOffers,
) {
    private val touches = GlassesTouches(connection)

    /** Answers them in [routes]. */
    fun into(routes: Routes) = with(routes) {
        answer(Methods.GLASSES_STATUS) { _, _ -> glasses.status(glasses.known()) }
        stream(Topics.GLASSES_STATUS) { _, _ -> glasses.statusChanges() }
        answer(Methods.GLASSES_PAIRS) { _, _ -> glasses.pairsNow() }
        stream(Topics.GLASSES_PAIRS) { _, _ -> glasses.pairChanges() }
        answer(Methods.GLASSES_SELECT) { _, selection -> glasses.select(selection.serial) }
        // From the glasses' data collection daemon, with nothing on their screen.
        stream(Topics.GLASSES_MOTION) { _, request ->
            if (request.rateHz !in MotionRequest.RATES) {
                throw KitException(ErrorCode.INVALID_PARAMS, "The glasses sample at ${MotionRequest.RATES.joinToString()} Hz.")
            }
            motion.samples(request.rateHz)
        }

        answer(Methods.CAMERA_PHOTO) { caller, request -> glasses.photo(caller, request.import) }
        answer(Methods.CAMERA_VIDEO_START) { _, request -> glasses.videoStart(request.kind) }
        answer(Methods.CAMERA_VIDEO_STOP) { _, _ -> glasses.videoStop() }
        feed(Feeds.CAMERA_LIVE) { caller, config -> camera.watch(caller, config) }
        answer(Methods.CAMERA_LIVE_PHOTO) { caller, _ -> camera.photo(caller) }

        answer(Methods.CAPTURES_LIST) { caller, _ -> glasses.captures(caller) }
        answer(Methods.CAPTURES_IMPORT) { caller, request -> glasses.import(caller, request.id) }
        stream(Topics.CAPTURES_AVAILABLE) { caller, _ -> glasses.available(caller) }
        stream(Topics.CAPTURES_PROGRESS) { _, _ -> glasses.progress() }
        stream(Topics.CAPTURES_IMPORTED) { caller, _ -> glasses.imported(caller) }
        stream(Topics.CAPTURES_FAILED) { _, _ -> glasses.failures() }

        answer(Methods.BAND_STATUS) { _, _ -> band.status() }
        stream(Topics.BAND_STATUS) { _, _ -> band.statusChanges() }
        stream(Topics.BAND_GESTURES) { caller, _ -> band.gestures(caller.packageName) }
        stream(Topics.BAND_MOTION) { _, request -> band.motion(request) }
        answer(Methods.BAND_BUZZ) { _, request -> band.buzz(request) }

        answer(Methods.DISPLAY_PROMPTER_SHOW) { _, request -> prompt(request) }
        answer(Methods.DISPLAY_PROMPTER_CLOSE) { _, _ ->
            requireDisplay()
            teleprompter.close()
        }

        stream(Topics.VOICE_REQUESTS) { caller, offer -> voices.offer(caller.packageName, offer.phrases) }
        answer(Methods.VOICE_REPLY) { caller, reply -> voices.reply(caller.packageName, reply) }
        answer(Methods.VOICE_SPEAK) { _, request ->
            val text = request.text.trim()
            if (text.isEmpty() || text.length > SpeakRequest.MAX_LENGTH) {
                throw KitException(ErrorCode.INVALID_PARAMS, "The text must hold 1 to ${SpeakRequest.MAX_LENGTH} characters.")
            }
            glasses.ready()
            motion.say(text)
        }

        stream(Topics.ASSISTANT_TOOLS) { caller, offer -> tools.offer(caller.packageName, offer.tools, caller.uid == Computers.UID) }
        answer(Methods.ASSISTANT_TOOLS_ANSWER) { caller, answer -> tools.answer(caller.packageName, answer) }
        answer(Methods.ASSISTANT_HISTORY) { _, query -> conversations.history(query) }
        stream(Topics.ASSISTANT_TURNS) { _, _ -> conversations.turns() }
        stream(Topics.ASSISTANT_LISTENING) { _, _ -> conversations.listening() }

        answer(Methods.SETTINGS_LIST) { _, query -> settings.list(query) }
        answer(Methods.SETTINGS_GET) { _, request -> settings.get(request.key) }
        answer(Methods.SETTINGS_SET) { _, write -> settings.set(write.key, write.value) }
        stream(Topics.SETTINGS_CHANGES) { _, query -> settings.changes(query) }
    }

    /** The touches and buttons the glasses tell of themselves: over Wi-Fi while the Live runs, over Bluetooth otherwise. */
    fun inputs(): Flow<GlassesInput> = flow {
        touches.during {
            merge(connection.serviceData, live.wifiData)
                .filter { it.serviceId == SVC_STATUS && isDeviceStateType(it.messageType) }
                .collect { push ->
                    val display = isDisplayBuild(connection.state.value.info?.build)
                    runCatching { decodeInputs(push.messageType, push.payload, display) }.getOrDefault(emptyList()).forEach { emit(kitInput(it)) }
                }
        }
    }

    fun requireDisplay() {
        val product = productId(connection.state.value.info?.build) ?: seen.product.value
        if (product != null && !isDisplayProduct(product)) throw KitException(ErrorCode.UNSUPPORTED, "These glasses have no display.")
        if (connection.state.value.link != LinkState.READY) throw KitException(ErrorCode.NOT_CONNECTED, "The glasses are not connected.")
    }

    private suspend fun prompt(request: PrompterRequest) {
        requireDisplay()
        val style = request.style
        teleprompter.show(request.text, PrompterLook(style.sizeSp, style.speed, style.paged, style.followVoice))
        val now = withTimeoutOrNull(ANSWER_MS) { teleprompter.state.first { it.phase != PrompterPhase.STARTING } }
            ?: throw KitException(ErrorCode.TIMEOUT, "The Display did not open the teleprompter.")
        now.refusal?.let { throw KitException(ErrorCode.REFUSED, "The Display refused the teleprompter (code $it).") }
    }

    private companion object {
        const val ANSWER_MS = 8_000L
    }
}
