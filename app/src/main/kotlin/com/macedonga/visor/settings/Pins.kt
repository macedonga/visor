package com.macedonga.visor.settings

import android.content.Context
import com.macedonga.visor.R
import com.macedonga.visor.core.assistant.AssistantConfig
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.Provider
import com.macedonga.visor.core.assistant.TtsPath
import com.macedonga.visor.core.media.LiveSettingsStore
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.notify.NotifyChoice
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The quick tiles, in order: "g:<key>" for a glasses setting, "v:<id>" for one of Visor's own, "f:<id>" for a feature. */
@Singleton
class Pins @Inject constructor(@ApplicationContext context: Context) : PinBook {
    private val prefs = context.getSharedPreferences("pins", Context.MODE_PRIVATE)
    private val _ids = MutableStateFlow(prefs.getString(KEY, null)?.split(',')?.filter { it.isNotEmpty() } ?: DEFAULT)
    val ids: StateFlow<List<String>> = _ids.asStateFlow()

    override fun has(id: String) = id in _ids.value

    override fun toggle(id: String) = save(if (has(id)) _ids.value - id else _ids.value + id)

    fun move(from: Int, to: Int) {
        val list = _ids.value.toMutableList()
        if (from !in list.indices || to !in list.indices) return
        list.add(to, list.removeAt(from))
        save(list)
    }

    fun set(ids: List<String>) = save(ids)

    private fun save(ids: List<String>) {
        _ids.value = ids
        prefs.edit().putString(KEY, ids.joinToString(",")).apply()
    }

    companion object {
        private const val KEY = "ids"
        val DEFAULT = listOf("g:sg_do_not_disturb", "g:wakeword_enabled", "v:notifications", "g:battery_saver_mode_enabled", "g:wear_detection_enabled")

        fun glasses(key: String) = glassesPin(key)
        fun visor(id: String) = "v:$id"
        fun feature(id: String) = "f:$id"
    }
}

/** One of Visor's own switches, as a tile or a search result can show it. */
class VisorToggle(
    val id: String,
    val label: Int,
    val note: Int?,
    val topic: Topic,
    val on: StateFlow<Boolean>,
    val set: (Boolean) -> Unit,
)

/** Whether the phone steadies the videos the glasses did not: the user's choice, else on for Gen 2 and while the product is unknown. */
@Singleton
class PhoneSteady @Inject constructor(@ApplicationContext context: Context, settings: GlassesSettings) {
    private val prefs = context.getSharedPreferences("steady", Context.MODE_PRIVATE)
    private val choice = MutableStateFlow(if (prefs.contains(KEY)) prefs.getBoolean(KEY, true) else null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val on: StateFlow<Boolean> = combine(choice, settings.state) { c, s -> resolve(c, s.product) }
        .stateIn(scope, SharingStarted.Eagerly, resolve(choice.value, settings.state.value.product))

    fun set(on: Boolean) {
        choice.value = on
        prefs.edit().putBoolean(KEY, on).apply()
    }

    private companion object {
        const val KEY = "on"

        // 266 is the Ray-Ban Meta Gen 2, the one the phone stabilizer was calibrated on.
        fun resolve(choice: Boolean?, product: Int?) = choice ?: (product == null || product == 266)
    }
}

/** Whether imported captures stay on the glasses; off by default, as the Meta app deletes them (#153). */
@Singleton
class KeepOnGlasses @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("keep_on_glasses", Context.MODE_PRIVATE)
    private val choice = MutableStateFlow(prefs.getBoolean(KEY, false))
    val on: StateFlow<Boolean> = choice

    fun set(on: Boolean) {
        choice.value = on
        prefs.edit().putBoolean(KEY, on).apply()
    }

    private companion object {
        const val KEY = "on"
    }
}

/** Whether the assistant's calls and texts wait for a tap on the Display first; off by default (#106). */
@Singleton
class ConfirmOnDisplay @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("confirm_on_display", Context.MODE_PRIVATE)
    private val choice = MutableStateFlow(prefs.getBoolean(KEY, false))
    val on: StateFlow<Boolean> = choice

    fun set(on: Boolean) {
        choice.value = on
        prefs.edit().putBoolean(KEY, on).apply()
    }

    private companion object {
        const val KEY = "on"
    }
}

/** Whether the Display shows the calendar and the weather as cards when the assistant reads them (#106). */
@Singleton
class CardsOnDisplay @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("cards_on_display", Context.MODE_PRIVATE)
    private val choice = MutableStateFlow(prefs.getBoolean(KEY, false))
    val on: StateFlow<Boolean> = choice

    fun set(on: Boolean) {
        choice.value = on
        prefs.edit().putBoolean(KEY, on).apply()
    }

    private companion object {
        const val KEY = "on"
    }
}

/** Visor's own switches, the ones that live on the phone and work with the glasses away. */
@Singleton
class VisorToggles @Inject constructor(
    notify: NotifyChoice,
    assistant: AssistantConfigStore,
    live: LiveSettingsStore,
    steady: PhoneSteady,
    keep: KeepOnGlasses,
    confirm: ConfirmOnDisplay,
    cards: CardsOnDisplay,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun <A> StateFlow<A>.on(read: (A) -> Boolean): StateFlow<Boolean> = map(read).stateIn(scope, SharingStarted.Eagerly, read(value))

    val all: List<VisorToggle> = listOf(
        VisorToggle("notifications", R.string.settings_notifications, R.string.settings_notifications_sub, Topic.NOTIFICATIONS, notify.enabled, notify::set),
        VisorToggle(
            "notifications_locked", R.string.settings_notifications_locked, R.string.settings_notifications_locked_sub, Topic.NOTIFICATIONS,
            notify.onlyLocked, notify::setOnlyLocked,
        ),
        VisorToggle(
            "assistant", R.string.ai_answer, R.string.ai_answer_sub, Topic.META_AI,
            assistant.config.on { it.enabled }, { on -> assistant.update { it.copy(enabled = on) } },
        ),
        VisorToggle(
            "audio_input", R.string.ai_audio_input, null, Topic.META_AI,
            assistant.config.on { it.audioInput }, { on -> assistant.update { it.copy(audioInput = on) } },
        ),
        VisorToggle(
            "fast", R.string.ai_fast, null, Topic.META_AI,
            assistant.config.on { it.fast }, { on -> assistant.update { it.withFast(on) } },
        ),
        VisorToggle(
            "vision", R.string.ai_vision, null, Topic.META_AI,
            assistant.config.on { it.vision }, { on -> assistant.update { it.copy(vision = on) } },
        ),
        VisorToggle(
            "always_photo", R.string.ai_always_photo, null, Topic.META_AI,
            assistant.config.on { it.alwaysPhoto }, { on -> assistant.update { it.copy(alwaysPhoto = on) } },
        ),
        VisorToggle(
            "voice_photos", R.string.ai_voice_photos, null, Topic.META_AI,
            assistant.config.on { it.voicePhotos }, { on -> assistant.update { it.copy(voicePhotos = on) } },
        ),
        VisorToggle(
            "glasses_voice", R.string.ai_glasses_voice, R.string.ai_glasses_voice_sub, Topic.META_AI,
            assistant.config.on { it.tts == TtsPath.GLASSES },
            { on -> assistant.update { it.copy(tts = if (on) TtsPath.GLASSES else if (it.tts == TtsPath.GLASSES) TtsPath.PHONE else it.tts) } },
        ),
        VisorToggle(
            "quiet_actions", R.string.ai_quiet_actions, null, Topic.META_AI,
            assistant.config.on { it.quietAfterActions }, { on -> assistant.update { it.copy(quietAfterActions = on) } },
        ),
        VisorToggle(
            "low_vision", R.string.ai_low_vision, null, Topic.META_AI,
            assistant.config.on { it.lowVision }, { on -> assistant.update { it.copy(lowVision = on) } },
        ),
        VisorToggle(
            "muse_one_chat", R.string.ai_muse_one_chat, null, Topic.META_AI,
            assistant.config.on { it.museOneChat }, { on -> assistant.update { it.copy(museOneChat = on) } },
        ),
        VisorToggle(
            "web", R.string.ai_web, null, Topic.META_AI,
            assistant.config.on { it.webSearch }, { on -> assistant.update { it.copy(webSearch = on) } },
        ),
        VisorToggle(
            "live_auto", R.string.live_auto_quality, null, Topic.LIVE,
            live.settings.on { !it.manual }, { auto -> live.update { it.copy(manual = !auto) } },
        ),
        VisorToggle("phone_steady", R.string.phone_steady, null, Topic.CAMERA, steady.on, steady::set),
        VisorToggle("keep_on_glasses", R.string.keep_on_glasses, null, Topic.PHOTOS, keep.on, keep::set),
        VisorToggle("confirm_on_display", R.string.confirm_on_display, R.string.confirm_on_display_sub, Topic.META_AI, confirm.on, confirm::set),
        VisorToggle("cards_on_display", R.string.cards_on_display, R.string.cards_on_display_sub, Topic.META_AI, cards.on, cards::set),
    )

    /** The switches the chosen provider or camera setting has no use for. */
    val unoffered: StateFlow<Set<String>> = assistant.config.map(::unofferedOf).stateIn(scope, SharingStarted.Eagerly, unofferedOf(assistant.config.value))

    private fun unofferedOf(c: AssistantConfig): Set<String> = buildSet {
        if (c.provider.search == null) add("web")
        if (!c.provider.audio) add("audio_input")
        if (!c.provider.fast) add("fast")
        if (!c.vision) add("always_photo")
        if (c.provider != Provider.MUSE || c.muse.isEmpty()) add("muse_one_chat")
    }

    fun byId(id: String): VisorToggle? = all.firstOrNull { it.id == id }
}
