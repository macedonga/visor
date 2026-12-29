package com.macedonga.visor.settings

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** The map apps on the phone by name, and the one routes open in. */
class RouteMaps(val installed: suspend () -> List<String>, val chosen: Flow<String>, val choose: (String) -> Unit)

/** What the assistant's settings page reads and sets: the config, the ChatGPT plan, the Muse, the MCP servers. */
interface AssistantSettings {
    val store: AssistantConfigStore
    val phase: StateFlow<AssistantPhase>
    val chatGpt: ChatGptPlan
    val muse: MuseAccount
    val hub: McpHub
    val agents: AgentHub
    val onPhone: OnPhone

    /** The custom wake word's row reads the phrase enrolled from here; null leaves the row out. */
    val wakeWord: WakeWordModel?

    /** Where the assistant puts new events; null leaves its row out. */
    val datebook: Datebook? get() = null

    /** The map app routes open in; null where the phone itself picks it. */
    val maps: RouteMaps? get() = null

    /** One question to the model, as a test of the key and the model. */
    suspend fun ask(prompt: String): String

    /** A sample of the cloud voice on the phone's speaker, until it has played; null where the page offers none. */
    val previewSpeech: (suspend (AssistantConfig, String) -> Unit)?

    /** The row of one of Visor's own switches, by its id ("assistant", "vision", "web" and the like). */
    @Composable
    fun Toggle(id: String, sub: String? = null, problem: String? = null)

    /** Whether the page has a row for the switch [id]. */
    fun shows(id: String): Boolean = true

    /** The phone's features of the assistant, after the settings. */
    fun LazyListScope.features(open: (PlaceKey) -> Unit)
}
