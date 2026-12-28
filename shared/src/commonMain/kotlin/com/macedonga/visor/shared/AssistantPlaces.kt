package com.macedonga.visor.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.macedonga.visor.AgentKey
import com.macedonga.visor.AgentsKey
import com.macedonga.visor.OnPhoneKey
import com.macedonga.visor.AssistantSettingsKey
import com.macedonga.visor.IntegrationKey
import com.macedonga.visor.IntegrationsKey
import com.macedonga.visor.LiveSessionKey
import com.macedonga.visor.MemoriesKey
import com.macedonga.visor.MetaAiKey
import com.macedonga.visor.PlaceKey
import com.macedonga.visor.WakeWordKey
import com.macedonga.visor.metaai.LiveSessionPage
import com.macedonga.visor.metaai.LocalAssistantPhone
import com.macedonga.visor.metaai.MemoriesPage
import com.macedonga.visor.metaai.MetaAiPage
import com.macedonga.visor.settings.AgentPage
import com.macedonga.visor.settings.AgentsPage
import com.macedonga.visor.settings.AssistantSettingsPage
import com.macedonga.visor.settings.IntegrationPage
import com.macedonga.visor.settings.IntegrationsPage
import com.macedonga.visor.settings.LocalBack
import com.macedonga.visor.settings.OnPhonePage
import com.macedonga.visor.settings.WakeWordModel
import com.macedonga.visor.settings.WakeWordPage

/** The places of the assistant's pages. */
internal fun isAssistantPlace(key: PlaceKey): Boolean =
    key is IntegrationKey || key is AgentKey || key is LiveSessionKey || key in setOf(MetaAiKey, MemoriesKey, AssistantSettingsKey, IntegrationsKey, AgentsKey, OnPhoneKey, WakeWordKey)

/** One of the assistant's pages, over [assistant] and with its phone's hands. */
@Composable
internal fun AssistantPlace(place: PlaceKey, assistant: PhoneAssistant, onLogin: () -> Unit, open: (PlaceKey) -> Unit) {
    val back = LocalBack.current
    CompositionLocalProvider(LocalAssistantPhone provides assistant.phone) {
        when (place) {
            MetaAiKey -> MetaAiPage(
                assistant.metaAi,
                onSettings = { open(AssistantSettingsKey) },
                onMemories = { open(MemoriesKey) },
                onSession = { open(LiveSessionKey(it)) },
            )
            MemoriesKey -> MemoriesPage(assistant.metaAi)
            is LiveSessionKey -> LiveSessionPage(assistant.metaAi, place.conversation, onMemories = { open(MemoriesKey) })
            AssistantSettingsKey -> {
                val wake = rememberWakeWord(assistant)
                AssistantSettingsPage(remember(wake) { assistant.settings(wake) }, onLogin, open)
            }
            IntegrationsKey -> IntegrationsPage(assistant.hub, open)
            is IntegrationKey -> IntegrationPage(assistant.hub, place.id, onGone = back)
            AgentsKey -> AgentsPage(remember(assistant) { assistant.settings(null) }, open)
            is AgentKey -> AgentPage(remember(assistant) { assistant.settings(null) }, place.id, onLogin, onGone = back)
            OnPhoneKey -> OnPhonePage(remember(assistant) { assistant.settings(null) })
            WakeWordKey -> rememberWakeWord(assistant)?.let { WakeWordPage(it) }
        }
    }
}

/** A wake word enrolment for as long as the page that shows it, as Android keeps one in the page's view model. */
@Composable
private fun rememberWakeWord(assistant: PhoneAssistant): WakeWordModel? {
    val scope = rememberCoroutineScope()
    val wake = remember { assistant.wakeWord(scope) }
    DisposableEffect(wake) { onDispose { wake?.leave() } }
    return wake
}
