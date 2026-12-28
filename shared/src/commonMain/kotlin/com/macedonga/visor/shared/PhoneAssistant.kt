package com.macedonga.visor.shared

import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.agents.AgentHub
import com.macedonga.visor.core.assistant.mcp.McpHub
import com.macedonga.visor.metaai.AssistantPhone
import com.macedonga.visor.metaai.MetaAi
import com.macedonga.visor.settings.AssistantSettings
import com.macedonga.visor.settings.WakeWordModel
import kotlinx.coroutines.CoroutineScope

/** What the assistant's pages ask of a phone: a model each, and the phone's hands for them. */
interface PhoneAssistant {
    val metaAi: MetaAi
    val hub: McpHub
    val agents: AgentHub
    val phone: AssistantPhone

    /** How the assistant answers, and which services the person lets it send questions to. */
    val store: AssistantConfigStore

    /** The settings page's model, its wake word row over [wakeWord]. */
    fun settings(wakeWord: WakeWordModel?): AssistantSettings

    /** A wake word enrolment that lives in [scope], one page's; null where the phone has none. */
    fun wakeWord(scope: CoroutineScope): WakeWordModel?
}

