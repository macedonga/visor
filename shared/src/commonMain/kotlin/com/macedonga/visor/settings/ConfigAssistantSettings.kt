package com.macedonga.visor.settings

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.PlaceKey
import com.macedonga.visor.core.assistant.AssistantConfig
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.AssistantPhase
import com.macedonga.visor.core.assistant.ChatGptPlan
import com.macedonga.visor.core.assistant.Datebook
import com.macedonga.visor.core.assistant.OnPhone
import com.macedonga.visor.core.assistant.agents.AgentHub
import com.macedonga.visor.core.assistant.mcp.McpHub
import com.macedonga.visor.core.assistant.muse.MuseAccount
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.ai_always_photo
import com.macedonga.visor.res.ai_answer
import com.macedonga.visor.res.ai_audio_input
import com.macedonga.visor.res.ai_fast
import com.macedonga.visor.res.ai_low_vision
import com.macedonga.visor.res.ai_muse_one_chat
import com.macedonga.visor.res.ai_quiet_actions
import com.macedonga.visor.res.ai_vision
import com.macedonga.visor.res.ai_voice_photos
import com.macedonga.visor.res.ai_web
import com.macedonga.visor.ui.stringResource
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.StringResource

/** The assistant's settings over the switches of its config. */
class ConfigAssistantSettings(
    override val store: AssistantConfigStore,
    override val phase: StateFlow<AssistantPhase>,
    override val chatGpt: ChatGptPlan,
    override val muse: MuseAccount,
    override val hub: McpHub,
    override val agents: AgentHub,
    override val onPhone: OnPhone,
    override val wakeWord: WakeWordModel?,
    override val datebook: Datebook? = null,
    override val maps: RouteMaps? = null,
    private val asked: suspend (String) -> String,
) : AssistantSettings {

    override suspend fun ask(prompt: String): String = asked(prompt)

    override val previewSpeech: (suspend (AssistantConfig, String) -> Unit)? = null

    @Composable
    override fun Toggle(id: String, sub: String?, problem: String?) {
        val (label, get, set) = SWITCHES[id] ?: return
        val config by store.config.collectAsStateWithLifecycle()
        ToggleRow(stringResource(label), get(config), { on -> store.update { set(it, on) } }, sub = sub, problem = problem)
    }

    override fun shows(id: String): Boolean = id in SWITCHES

    override fun LazyListScope.features(open: (PlaceKey) -> Unit) = Unit

    private companion object {
        val SWITCHES: Map<String, Triple<StringResource, (AssistantConfig) -> Boolean, (AssistantConfig, Boolean) -> AssistantConfig>> = mapOf(
            "assistant" to Triple(Res.string.ai_answer, { c -> c.enabled }, { c, on -> c.copy(enabled = on) }),
            "audio_input" to Triple(Res.string.ai_audio_input, { c -> c.audioInput }, { c, on -> c.copy(audioInput = on) }),
            "fast" to Triple(Res.string.ai_fast, { c -> c.fast }, { c, on -> c.withFast(on) }),
            "vision" to Triple(Res.string.ai_vision, { c -> c.vision }, { c, on -> c.copy(vision = on) }),
            "always_photo" to Triple(Res.string.ai_always_photo, { c -> c.alwaysPhoto }, { c, on -> c.copy(alwaysPhoto = on) }),
            "voice_photos" to Triple(Res.string.ai_voice_photos, { c -> c.voicePhotos }, { c, on -> c.copy(voicePhotos = on) }),
            "quiet_actions" to Triple(Res.string.ai_quiet_actions, { c -> c.quietAfterActions }, { c, on -> c.copy(quietAfterActions = on) }),
            "low_vision" to Triple(Res.string.ai_low_vision, { c -> c.lowVision }, { c, on -> c.copy(lowVision = on) }),
            "muse_one_chat" to Triple(Res.string.ai_muse_one_chat, { c -> c.museOneChat }, { c, on -> c.copy(museOneChat = on) }),
            "web" to Triple(Res.string.ai_web, { c -> c.webSearch }, { c, on -> c.copy(webSearch = on) }),
        )
    }
}
