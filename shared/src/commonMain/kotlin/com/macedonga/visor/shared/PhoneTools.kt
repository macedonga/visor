package com.macedonga.visor.shared

import androidx.compose.runtime.Composable
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.connection.Captions
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.connection.Teleprompter
import com.macedonga.visor.core.identity.token.WebLoginSource
import com.macedonga.visor.core.settings.SettingsBook
import com.macedonga.visor.display.CaptionPackInstall
import com.macedonga.visor.display.CaptionsModel
import com.macedonga.visor.display.CaptionsScreen
import com.macedonga.visor.display.GesturesModel
import com.macedonga.visor.display.GesturesScreen
import com.macedonga.visor.display.KeptFile
import com.macedonga.visor.display.PrompterModel
import com.macedonga.visor.display.PrompterScreen
import com.macedonga.visor.display.SavedTranscripts
import com.macedonga.visor.features.ConversationFocusScreen
import com.macedonga.visor.features.HearingCorrectionScreen
import com.macedonga.visor.features.HearingModel
import com.macedonga.visor.features.HearingTest
import com.macedonga.visor.features.HearingTestModel
import com.macedonga.visor.features.HearingTestScreen
import com.macedonga.visor.language.GlassesLanguage
import com.macedonga.visor.language.GlassesVoice
import com.macedonga.visor.language.LanguageInstall
import com.macedonga.visor.language.LanguageModel
import com.macedonga.visor.language.LanguageScreen
import com.macedonga.visor.language.PackCarrier
import com.macedonga.visor.language.PackMemory
import com.macedonga.visor.pairs.Kept
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

/** What the glasses' feature screens ask of a phone, a model each. */
interface PhoneTools {
    val prompter: PrompterModel
    val captions: CaptionsModel
    val gestures: GesturesModel
    val hearing: HearingModel
    val hearingTest: HearingTestModel
    val language: LanguageModel
}

/** The feature screens, each with the name a made-up phone's scene opens it by. [onStage] ones show the pair under them. */
enum class PhoneTool(val scene: String, val onStage: Boolean = false) {
    PROMPTER("prompter"),
    CAPTIONS("captions"),
    GESTURES("gestures"),
    FOCUS("focus"),
    CORRECTION("correction"),
    HEARING_TEST("hearing", onStage = true),
    LANGUAGE("language"),
    ;

    companion object {
        fun ofScene(scene: String?): PhoneTool? = entries.firstOrNull { it.scene == scene }
    }
}

/**
 * [tool]'s screen over the phone's [tools]. [open] leads to another of them and [onBand] to the band's settings;
 * [paste] is the clipboard's text and [share] the phone's share sheet.
 */
@Composable
fun ToolPage(tool: PhoneTool, tools: PhoneTools, open: (PhoneTool) -> Unit, onBand: () -> Unit, paste: () -> String?, share: (String) -> Unit) = when (tool) {
    PhoneTool.PROMPTER -> PrompterScreen(tools.prompter, paste)
    PhoneTool.CAPTIONS -> CaptionsScreen(tools.captions, share)
    PhoneTool.GESTURES -> GesturesScreen(tools.gestures, onBand)
    PhoneTool.FOCUS -> ConversationFocusScreen(tools.hearing)
    PhoneTool.CORRECTION -> HearingCorrectionScreen(tools.hearing, onTest = { open(PhoneTool.HEARING_TEST) })
    PhoneTool.HEARING_TEST -> HearingTestScreen(tools.hearingTest)
    PhoneTool.LANGUAGE -> LanguageScreen(tools.language)
}

/**
 * The feature screens' models over the glasses' own services, a phone's notes ([kept], by a prefix) and its [files]
 * folder. [hearing] is the one the link answers svc31337 with; [carrier] is the phone's fast link for a pack.
 */
class GlassesTools(
    connection: GlassesConnection,
    settings: SettingsBook,
    login: WebLoginSource,
    hearing: Hearing,
    kept: (String) -> Kept,
    files: String,
    transcripts: KeptFile,
    scope: CoroutineScope,
    carrier: PackCarrier? = null,
    log: (String) -> Unit = {},
) : PhoneTools {
    internal val languages = LanguageInstall(connection, settings, login, carrier, KeptPackMemory(kept("languages.")), "$files/packs", log)
    private val packs = CaptionPackInstall(languages, connection, carrier, KeptPackMemory(kept("caption_packs.")), "$files/caption_packs", log)
    private val heard = Captions(connection)
    private val pages = PhoneHearing(hearing, settings, connection.state, connection.pair, kept("features."), scope)

    override val prompter: PrompterModel = PhonePrompter(kept("teleprompter."), Teleprompter(connection), connection.state)
    override val captions: CaptionsModel =
        PhoneCaptions(KeptCaptionsChoice(kept("captions.")), heard, connection.state, packs, SavedTranscripts(heard, transcripts), scope)
    override val gestures: GesturesModel = PhoneGestures()
    override val hearing: HearingModel = pages
    override val hearingTest: HearingTestModel = HearingTest(hearing, scope, pages::hearingTested)
    override val language: LanguageModel = PhoneLanguage(languages, connection.state)
}

/** The language page over the packs' install. */
class PhoneLanguage(private val install: LanguageInstall, override val glasses: StateFlow<GlassesState>) : LanguageModel {
    override val work = install.work
    override val installed = install.installed
    override val offers = install.offers
    override val offersProblem = install.offersProblem

    // The question belongs to the assistant's settings, which answer it there.
    override val voicePhotos: Boolean get() = true
    override fun allowVoicePhotos() = Unit
    override fun refreshOffers() = install.refreshOffers()
    override fun install(language: GlassesLanguage) = install.install(language)
    override fun use(voice: GlassesVoice) = install.use(voice)
    override fun cancel() = install.cancel()
    override fun dismiss() = install.dismiss()
}

/** Which packs this phone put on each pair, in its [kept] notes: a line per pair. */
class KeptPackMemory(private val kept: Kept) : PackMemory {
    override fun installed(pair: String?): Set<String> = kept.text(pair.orEmpty())?.split(',')?.filter { it.isNotEmpty() }.orEmpty().toSet()
    override fun keep(pair: String?, installed: Set<String>) = kept.put(pair.orEmpty(), installed.joinToString(","))
}
