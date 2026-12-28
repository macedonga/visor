package com.macedonga.visor.settings

import android.content.Context
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import com.macedonga.visor.login.MetaLogin
import com.macedonga.visor.LoginKey
import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.AssistantConfig
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.ChatGptPlan
import com.macedonga.visor.core.assistant.agents.AgentHub
import com.macedonga.visor.core.assistant.mcp.McpHub
import com.macedonga.visor.core.assistant.muse.MuseAccount
import com.macedonga.visor.core.assistant.previewCloudSpeech as speakCloudPreview
import com.macedonga.visor.core.assistant.previewSpeech as speakPreview
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.settings.asBool
import com.macedonga.visor.features.featureSection
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.metaai.WithAssistantPhone
import com.macedonga.visor.pairs.pairPrefs
import com.macedonga.visor.phone.PhoneDatebook
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@HiltViewModel
class AssistantViewModel @Inject constructor(
    val assistant: Assistant,
    val store: AssistantConfigStore,
    val toggles: VisorToggles,
    val hub: McpHub,
    val chatGpt: ChatGptPlan,
    val agents: AgentHub,
    val muse: MuseAccount,
    val login: MetaLogin,
    val datebook: PhoneDatebook,
) : ViewModel()

/** The assistant's settings over the app's services, with Visor's own switches and the features of the assistant. */
private class AppAssistantSettings(private val model: AssistantViewModel, override val wakeWord: WakeWordModel?) : AssistantSettings {
    override val store get() = model.store
    override val phase get() = model.assistant.phase
    override val chatGpt get() = model.chatGpt
    override val muse get() = model.muse
    override val hub get() = model.hub
    override val agents get() = model.agents
    override val onPhone get() = model.assistant.onPhone
    override val datebook get() = model.datebook

    override suspend fun ask(prompt: String): String = model.assistant.ask(prompt)

    // Under its own name the call would be this property again, without end.
    override val previewSpeech: suspend (AssistantConfig, String) -> Unit = { config, line -> speakPreview(config, line) }

    override val previewCloudSpeech: suspend (AssistantConfig, String) -> Unit = { config, line -> speakCloudPreview(config, line) }

    @Composable
    override fun Toggle(id: String, sub: String?, problem: String?) = VisorToggleRow(model.toggles.byId(id)!!, sub = sub, problem = problem)

    override fun LazyListScope.features(open: (NavKey) -> Unit) = featureSection(Topic.META_AI, open)
}

/**
 * Meta AI: whether Visor answers "Hey Meta", with which provider, key and model (listed live from the provider,
 * which also proves the key), how it answers, and the glasses' own assistant settings under them.
 */
@Composable
fun AssistantSettingsScreen(open: (NavKey) -> Unit, model: AssistantViewModel = hiltViewModel(), wake: WakeWordViewModel = hiltViewModel()) {
    val settings = remember(model, wake) { AppAssistantSettings(model, wake.enrolment) }
    WithAssistantPhone { AssistantSettingsPage(settings, onLogin = { model.login.begin(); open(LoginKey) }, open) }
}

/** The agents the wearer connected, and the ones they can add. */
@Composable
fun AgentsScreen(open: (NavKey) -> Unit, model: AssistantViewModel = hiltViewModel()) {
    val settings = remember(model) { AppAssistantSettings(model, null) }
    WithAssistantPhone { AgentsPage(settings, open) }
}

/** The models that answer on the phone itself. */
@Composable
fun OnPhoneScreen(model: AssistantViewModel = hiltViewModel()) = OnPhonePage(remember(model) { AppAssistantSettings(model, null) })

@Composable
fun AgentScreen(id: String, open: (NavKey) -> Unit, onGone: () -> Unit, model: AssistantViewModel = hiltViewModel()) {
    val settings = remember(model) { AppAssistantSettings(model, null) }
    WithAssistantPhone { AgentPage(settings, id, onLogin = { model.login.begin(); open(LoginKey) }, onGone) }
}

@HiltViewModel
class IntegrationsViewModel @Inject constructor(val hub: McpHub) : ViewModel()

/** The servers whose tools the assistant uses. */
@Composable
fun IntegrationsScreen(open: (NavKey) -> Unit, model: IntegrationsViewModel = hiltViewModel()) = WithAssistantPhone { IntegrationsPage(model.hub, open) }

/** One server and what it needs. */
@Composable
fun IntegrationScreen(id: String, onGone: () -> Unit, model: IntegrationsViewModel = hiltViewModel()) =
    WithAssistantPhone { IntegrationPage(model.hub, id, onGone) }

/** The wake word's enrolment, alive as long as its page; each pair has its own phrase. */
@HiltViewModel
class WakeWordViewModel @Inject constructor(
    assistant: Assistant,
    settings: GlassesSettings,
    connection: GlassesConnection,
    @ApplicationContext context: Context,
) : ViewModel() {
    val enrolment = WakeWordEnrolment(assistant, settings, pairPrefs(context, WAKE_WORD_PREFS, connection.pair.value), viewModelScope)

    override fun onCleared() = enrolment.leave()
}

/** The enrolment on the stage: the phrase, three takes, the glasses' answer. */
@Composable
fun WakeWordScreen(model: WakeWordViewModel = hiltViewModel()) = WithAssistantPhone { WakeWordPage(model.enrolment) }

/** Tells the assistant the phrase enrolled on the connected pair, so the phone hears it as a wake word too. */
fun keepCustomWakePhrase(scope: CoroutineScope, context: Context, connection: GlassesConnection, assistant: Assistant) {
    scope.launch {
        connection.pair.collect { serial ->
            assistant.customWakePhrase = pairPrefs(context, WAKE_WORD_PREFS, serial).getString(WAKE_WORD_ENROLLED, null)
        }
    }
}

/** With a custom phrase on the glasses, turns hatch_enabled on after each read: newer firmware wakes on the phrase only with it. */
fun keepMuseWithWakeWord(scope: CoroutineScope, settings: GlassesSettings, log: EventLog) {
    scope.launch {
        settings.state.map { it.readAt }.distinctUntilChanged().collect { readAt ->
            if (readAt == null || settings.value(CWW_KEY)?.let { asBool(it) } != true) return@collect
            val state = settings.state.value
            if (MUSE_KEY in state.pending || MUSE_KEY in state.kept || settings.value(MUSE_KEY)?.let { asBool(it) } == true) return@collect
            if (settings.writeQuietly(MUSE_KEY, "true")) log.add("Custom wake word: turning on the glasses' Muse switch, which newer firmware wants for it. With it on, the glasses leave notifications to the phone's voice")
        }
    }
}
