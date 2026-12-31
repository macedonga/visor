package com.macedonga.visor.shared

import androidx.compose.runtime.Composable
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.AssistantPhase
import com.macedonga.visor.core.assistant.ChatGptPlan
import com.macedonga.visor.core.assistant.DayLines
import com.macedonga.visor.core.assistant.LiveAiPhase
import com.macedonga.visor.core.assistant.LocalDate
import com.macedonga.visor.core.assistant.Memory
import com.macedonga.visor.core.assistant.Prefs
import com.macedonga.visor.core.assistant.Reminder
import com.macedonga.visor.core.assistant.Repeat
import com.macedonga.visor.core.assistant.ModelState
import com.macedonga.visor.core.assistant.NoPhoneModels
import com.macedonga.visor.core.assistant.OnPhone
import com.macedonga.visor.core.assistant.PhoneModel
import com.macedonga.visor.core.assistant.TurnRecord
import com.macedonga.visor.core.assistant.TurnSource
import com.macedonga.visor.core.assistant.VoiceNote
import com.macedonga.visor.core.assistant.date
import com.macedonga.visor.core.assistant.dayOf
import com.macedonga.visor.core.assistant.service
import com.macedonga.visor.core.assistant.mcp.AuthKind
import com.macedonga.visor.core.assistant.agents.Agent
import com.macedonga.visor.core.assistant.agents.AgentHub
import com.macedonga.visor.core.assistant.agents.AgentKind
import com.macedonga.visor.core.assistant.agents.AgentStore
import com.macedonga.visor.core.assistant.mcp.McpHub
import com.macedonga.visor.core.assistant.mcp.McpServer
import com.macedonga.visor.core.assistant.mcp.McpStore
import com.macedonga.visor.core.assistant.mcp.ToolAction
import com.macedonga.visor.core.assistant.muse.MuseAccount
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.protocol.currentTimeMillis
import com.macedonga.visor.metaai.Access
import com.macedonga.visor.metaai.AssistantPhone
import com.macedonga.visor.metaai.HeldEars
import com.macedonga.visor.metaai.MetaAi
import com.macedonga.visor.metaai.MetaAiDiary
import com.macedonga.visor.settings.AssistantSettings
import com.macedonga.visor.settings.ConfigAssistantSettings
import com.macedonga.visor.settings.WakeStep
import com.macedonga.visor.settings.WakeWordModel
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.demo_answer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The assistant of the phone made of nothing, its settings kept only while the app runs. */
internal fun fakeAssistant(glasses: StateFlow<GlassesState>): PhoneAssistant = FakeAssistant(glasses) { memoryPrefs() }

/** Settings kept only while the app runs. */
internal expect fun memoryPrefs(): Prefs

/**
 * A made-up assistant with a few days of questions, three memories, two reminders and two servers, over [prefs] that keep nothing. Its
 * model is set up with a key that is not one, and a question gets a made-up answer.
 */
internal class FakeAssistant(glasses: StateFlow<GlassesState>, prefs: (String) -> Prefs) : PhoneAssistant {
    // The made-up provider is allowed: nothing leaves a made-up phone.
    override val store = AssistantConfigStore(prefs("assistant")).apply {
        update { it.copy(apiKey = "sk-made-up-0000") }
        answer(config.value.service, true)
    }
    private val phase = MutableStateFlow(AssistantPhase.LISTENING)
    private val chatGpt = ChatGptPlan(prefs("chatgpt_plan"), store)
    private val muse = MuseAccount(prefs("muse"), store)

    // Off, so the made-up servers are never reached.
    override val hub = McpHub(
        McpStore(prefs("mcp")).apply {
            add(McpServer(id = "notes", name = "Notes", url = "https://notes.example.com/mcp", enabled = false, auth = AuthKind.OAUTH))
            add(McpServer(id = "home", name = "Home", url = "http://192.168.1.20:8123/mcp", enabled = false, auth = AuthKind.TOKEN, secret = "made-up"))
        },
        "fake",
    )

    // Off as well, but for the one that never connects by itself.
    override val agents = AgentHub(
        AgentStore(prefs("agents")).apply {
            add(Agent(id = "claw", kind = AgentKind.OPENCLAW, name = "OpenClaw", enabled = false, url = "ws://192.168.1.20:18789"))
            add(Agent(id = "hermes", kind = AgentKind.HERMES, name = "Hermes", url = "http://192.168.1.20:8642", secret = "made-up"))
        },
        "fake", "android",
    )

    override val metaAi: MetaAi = FakeMetaAi(glasses, store, agents)
    override val phone: AssistantPhone = FakeAssistantPhone

    override fun settings(wakeWord: WakeWordModel?): AssistantSettings = ConfigAssistantSettings(store, phase, chatGpt, muse, hub, agents, FakeModels, wakeWord) { "" }

    override fun wakeWord(scope: CoroutineScope): WakeWordModel = FakeWakeWord(phase)
}

/** A made-up model half way here. */
private object FakeModels : OnPhone by NoPhoneModels {
    override val models = listOf(PhoneModel("gemma-4-e2b", "Gemma 4", 2_481_831_936))
    override val state = MutableStateFlow<Map<String, ModelState>>(mapOf("gemma-4-e2b" to ModelState.Coming(930_000_000)))
}

private class FakeMetaAi(override val glasses: StateFlow<GlassesState>, store: AssistantConfigStore, override val agents: AgentHub) : MetaAi {
    private val now = currentTimeMillis()
    private fun ago(minutes: Long) = now - minutes * 60_000

    override val turns = MutableStateFlow(
        listOf(
            TurnRecord("y1", ago(26 * 60), "How do I say where is the station in Italian?", "Dov'è la stazione?", conversation = "y"),
            TurnRecord(
                "y2", ago(26 * 60 - 1), "Add milk and eggs to my shopping list", "Added milk and eggs.", conversation = "y",
                actions = listOf(ToolAction("Notes", "add items", true)),
            ),
            TurnRecord(
                "l1", ago(95), "What plant is this?", "A fiddle-leaf fig. It likes bright, indirect light and water once the top soil is dry.",
                conversation = "live", source = TurnSource.LIVE_AI, session = "live",
            ),
            TurnRecord("l2", ago(94), "Is it safe for cats?", "It is mildly toxic to cats, so keep it out of their reach.", conversation = "live", source = TurnSource.LIVE_AI, session = "live"),
            TurnRecord(
                "n1", ago(48), "Garden plans for spring", "Tomatoes go along the south wall. Order the soil before the 12th and ask Anna for her compost.",
                conversation = "n1",
                note = VoiceNote(
                    "So for the garden, I think the tomatoes should go along the south wall this year. I have to order the soil before the twelfth, " +
                        "and I should ask Anna whether she still has some of that compost.",
                    lengthMs = 21_000,
                ),
            ),
            TurnRecord("t1", ago(22), "What's the weather tomorrow?", "Mostly sunny tomorrow, with a high of 21 and a light breeze in the afternoon.", conversation = "t"),
            TurnRecord("t2", ago(21), "Do I need a jacket in the evening?", "A light one: it drops to 13 after sunset.", conversation = "t"),
            TurnRecord(
                "e1", ago(6), "Order my usual coffee", "I'm ordering it. You'll get a notification.", conversation = "e",
                actions = listOf(
                    ToolAction("Coffee", "place order", true, errand = "e1", ended = ago(5), result = "ready 10:40", said = "Your coffee is ordered and ready at 10:40."),
                ),
            ),
            TurnRecord(
                "e2", ago(1), "Sum up this week's reports", "That takes a while. You'll get a notification.", conversation = "e",
                actions = listOf(ToolAction("Reports", "write summary", false, cut = true, errand = "e2")),
            ),
        ),
    )
    private val lines = MutableStateFlow(
        mapOf(turns.value.last().date to DayLines("A plant checked for the cat, and the weather for tomorrow.", ago(10))),
    )
    override val days = MutableStateFlow(MetaAiDiary.daysOf(turns.value, lines.value))
    override val memories = MutableStateFlow(
        listOf(
            Memory("m1", "Prefers answers in metric units.", ago(10 * 24 * 60)),
            Memory("m2", "Has a cat named Miso.", ago(94)),
            Memory("m3", "Allergic to peanuts.", ago(3 * 24 * 60)),
        ),
    )
    override val reminders = MutableStateFlow(
        listOf(
            Reminder("r1", "Call the vet", at = now + 3 * 60 * 60_000),
            Reminder("r2", "Water the plants", Repeat.WEEKLY, dayOf(now), 18 * 60),
        ),
    )
    override val droppedReminder = MutableStateFlow<Reminder?>(null)
    override val deleted = MutableStateFlow<List<TurnRecord>>(emptyList())
    override val forgotten = MutableStateFlow<Memory?>(null)
    override val asking = MutableStateFlow<Set<String>>(emptySet())
    override val config = store.config
    override val phase = MutableStateFlow(AssistantPhase.LISTENING)
    override val livePhase = MutableStateFlow(LiveAiPhase.OFF)
    override var spokenPace = 0f
    private val answers = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private fun turnsAre(list: List<TurnRecord>) {
        turns.value = list
        days.value = MetaAiDiary.daysOf(list, lines.value)
    }

    override fun openConversation(): String? = "t"

    override fun ask(question: String, conversation: String?) {
        val id = "q${turns.value.size}"
        turnsAre(turns.value + TurnRecord(id, currentTimeMillis(), question, conversation = conversation ?: "t", source = TurnSource.PHONE))
        asking.value += id
        answers.launch {
            val answer = getString(Res.string.demo_answer)
            delay(1_200)
            asking.value -= id
            turnsAre(turns.value.map { if (it.interactionId == id) it.copy(answer = answer) else it })
        }
    }

    override fun askAgain(id: String) = Unit
    override fun writeLines(date: LocalDate) = Unit

    override fun delete(ids: Set<String>) {
        deleted.value = turns.value.filter { it.interactionId in ids }
        turnsAre(turns.value.filterNot { it.interactionId in ids })
    }

    override fun undoDelete() {
        turnsAre((turns.value + deleted.value).sortedBy { it.at })
        deleted.value = emptyList()
    }

    override fun remember(text: String) {
        memories.value += Memory("m${memories.value.size + 1}", text, currentTimeMillis())
    }

    override fun forget(memory: Memory) {
        memories.value -= memory
        forgotten.value = memory
    }

    override fun unforget() {
        forgotten.value?.let { memories.value += it }
        forgotten.value = null
    }

    override fun dropReminder(reminder: Reminder) {
        reminders.value -= reminder
        droppedReminder.value = reminder
    }

    override fun restoreReminder() {
        droppedReminder.value?.let { reminders.value += it }
        droppedReminder.value = null
    }
}

private class FakeWakeWord(override val phase: StateFlow<AssistantPhase>) : WakeWordModel {
    override val enrolled = MutableStateFlow<String?>("Hey Nova")
    override val step = MutableStateFlow<WakeStep>(WakeStep.Phrase)
    override val phrase = MutableStateFlow("Hey Nova")
    override val level = MutableStateFlow(0f)

    override fun delete() {
        enrolled.value = null
        phrase.value = ""
        step.value = WakeStep.Deleted
    }

    override fun enter() {
        step.value = WakeStep.Phrase
    }

    override fun leave() = Unit

    override fun setPhrase(text: String) {
        phrase.value = text
    }

    override fun begin() {
        step.value = WakeStep.Take(0)
    }

    override fun record() {
        val take = step.value as? WakeStep.Take ?: return
        step.value = if (take.index + 1 < WakeWordModel.TAKES) WakeStep.Take(take.index + 1) else WakeStep.Enrolled(phrase.value).also { enrolled.value = phrase.value }
    }

    override fun retry() {
        step.value = WakeStep.Phrase
    }
}

/** A phone that allows everything and does nothing outside the app. */
private object FakeAssistantPhone : AssistantPhone {
    override fun browse(url: String) = Unit
    override fun copy(text: String, label: String) = Unit
    override fun paste(): String? = null
    override fun share(text: String, photo: String?) = Unit
    override fun shareSound(path: String, name: String) = true

    @Composable
    override fun language(): String = "en"

    @Composable
    override fun composerMic(onRefused: () -> Unit) = Access(true) {}

    @Composable
    override fun settingsMic() = Access(true) {}

    @Composable
    override fun askMicThen(then: () -> Unit): () -> Unit = then

    @Composable
    override fun localNetwork(onGranted: () -> Unit) = Access(true) {}

    @Composable
    override fun exactAlarms() = Access(true) {}

    override suspend fun reachesLocalNetwork(url: String): Boolean = false

    @Composable
    override fun CodeScan(onRead: (String) -> Boolean, onClose: () -> Unit) = Unit

    @Composable
    override fun ChatGptSignIn(onSignedIn: () -> Unit, onClose: () -> Unit) = Unit

    @Composable
    override fun rememberEars(listener: HeldEars.Listener): HeldEars? = null
}
