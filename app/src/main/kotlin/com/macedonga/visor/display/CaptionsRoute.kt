package com.macedonga.visor.display

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.core.connection.Captions
import com.macedonga.visor.core.connection.CaptionsMode
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.media.AirshipReceiver
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.language.LanguageInstaller
import com.macedonga.visor.language.PrefsPackMemory
import com.macedonga.visor.language.WifiCarrier
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.shared.PhoneCaptions
import com.macedonga.visor.ui.shareText
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@Singleton
class CaptionsChoices @Inject constructor(@ApplicationContext context: Context) : CaptionsChoiceStore {
    private val prefs = context.getSharedPreferences("captions", Context.MODE_PRIVATE)
    private val _choice = MutableStateFlow(
        CaptionsChoice(
            runCatching { CaptionsMode.valueOf(prefs.getString(MODE, null).orEmpty()) }.getOrDefault(CaptionsMode.CAPTIONS),
            prefs.getString(SELF, null) ?: "en",
            prefs.getString(OTHER, null) ?: "es",
            prefs.getBoolean(SPEAK, true),
        ),
    )
    override val choice: StateFlow<CaptionsChoice> = _choice.asStateFlow()

    override fun choose(choice: CaptionsChoice) {
        _choice.value = choice
        prefs.edit().putString(MODE, choice.mode.name).putString(SELF, choice.self).putString(OTHER, choice.other).putBoolean(SPEAK, choice.speakAloud).apply()
    }

    private companion object {
        const val MODE = "mode"
        const val SELF = "self"
        const val OTHER = "other"
        const val SPEAK = "speak_aloud"
    }
}

/** The captions packs on this phone: its files and its Wi-Fi Direct to the glasses. */
@Singleton
class CaptionPacks @Inject constructor(
    @ApplicationContext context: Context,
    languages: LanguageInstaller,
    connection: GlassesConnection,
    live: LiveStream,
    airship: AirshipReceiver,
    log: EventLog,
) : CaptionPackInstall(
    languages, connection, WifiCarrier(live, airship), PrefsPackMemory(context, "caption_packs"),
    File(context.filesDir, "caption_packs").path, log::add,
)

/** The last sessions' turns, in the app's files. */
@Singleton
class CaptionTranscripts @Inject constructor(@ApplicationContext context: Context, captions: Captions) :
    SavedTranscripts(captions, PartFile(File(context.filesDir, "captions_transcripts.json")))

// Written beside the file, then moved over it.
private class PartFile(private val file: File) : KeptFile {
    override fun read(): String = file.readText()

    override fun write(text: String) {
        val part = File(file.path + ".part")
        part.writeText(text)
        part.renameTo(file)
    }
}

/** The captions page, answered by the choice kept here, the glasses' captions, the packs and the transcripts. */
@HiltViewModel
class CaptionsPageModel @Inject constructor(
    choices: CaptionsChoices,
    captions: Captions,
    connection: GlassesConnection,
    packs: CaptionPacks,
    transcripts: CaptionTranscripts,
) : ViewModel() {
    val page: CaptionsModel = PhoneCaptions(choices, captions, connection.state, packs, transcripts, viewModelScope, speakAloudSupported = true)
}

@Composable
fun CaptionsRoute(model: CaptionsPageModel = hiltViewModel()) {
    val context = LocalContext.current
    CaptionsScreen(model.page, share = { shareText(context, it) })
}
