package com.macedonga.visor.language

import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.parseBuild
import com.macedonga.visor.core.identity.language.DownloadError
import com.macedonga.visor.core.identity.language.LANGUAGE_FEATURE
import com.macedonga.visor.core.identity.language.NoSpace
import com.macedonga.visor.core.identity.language.PackFiles
import com.macedonga.visor.core.identity.language.PackOffer
import com.macedonga.visor.core.identity.language.downloadPack
import com.macedonga.visor.core.identity.language.fetchPackOffers
import com.macedonga.visor.core.identity.language.sizeText
import com.macedonga.visor.core.identity.token.TokenError
import com.macedonga.visor.core.identity.token.WebLoginSource
import com.macedonga.visor.core.identity.token.withToken
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.session.ServiceData
import com.macedonga.visor.core.settings.SettingsBook
import com.macedonga.visor.core.transport.IOException
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.StringResource

/** Where an install is. [done] and [total] are bytes for the download and the transfer. */
sealed interface LanguageWork {
    data object Idle : LanguageWork
    data class Working(val language: GlassesLanguage, val step: Step, val done: Long = 0, val total: Long = 0) : LanguageWork
    data class Finished(val language: GlassesLanguage, val recognitionChecked: Boolean = true) : LanguageWork
    /** [words] say why on the screen when the failure is one the screen knows, else the English [why]. */
    data class Failed(val language: GlassesLanguage, val words: StringResource? = null, val args: List<Any> = emptyList(), val why: String = "") : LanguageWork

    enum class Step { CHECKING_PHONE, ASKING, DOWNLOADING, SENDING, SWITCHING }
}

/** A failure with its English [message] for the log and its [words] for the screen. */
class LanguageError(message: String, val words: StringResource, vararg val args: Any) : IllegalStateException(message)

/** A size among a failure's words, written the phone's way when shown. */
data class ByteCount(val bytes: Long)

/** The fast link a pack crosses on: Wi-Fi to the glasses, with Bluetooth paused meanwhile. */
interface PackCarrier {
    /** What the glasses say on that link. */
    val data: SharedFlow<ServiceData>

    /** [work] on a session over the link. Null when it ran, else why not. */
    suspend fun overWifi(work: suspend (DataXConnection) -> String?): String?

    /**
     * The file at [path] to the glasses on airship [namespace] as [name], under [uuid] when the glasses asked for it
     * by one. Null when it went, else why not.
     */
    suspend fun send(session: DataXConnection, namespace: String, name: String, path: String, uuid: ByteArray? = null, onProgress: (Long) -> Unit): String?
}

/** What Meta has for the pair: not asked, being asked, its packs by suffix, or the English why it could not be asked. */
sealed interface PackOffers {
    data object Unknown : PackOffers
    data object Asking : PackOffers
    data class Found(val packs: Map<String, PackOffer>) : PackOffers
    data class Failed(val why: String, val unreachable: Boolean) : PackOffers
}

/** Which packs this phone put on each pair, kept across launches. */
interface PackMemory {
    fun installed(pair: String?): Set<String>
    fun keep(pair: String?, installed: Set<String>)
}

/**
 * Language packs for the glasses: Meta's zip for a language, fetched with the user's login, sent to the glasses
 * over Wi-Fi Direct on airship `language_resource`, then the assistant voice switched to it. The glasses unpack
 * it themselves. The zips wait in [dir].
 */
open class LanguageInstall(
    private val connection: GlassesConnection,
    private val settings: SettingsBook,
    private val login: WebLoginSource,
    private val carrier: PackCarrier?,
    private val memory: PackMemory,
    private val dir: String,
    private val log: (String) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Installed on the glasses: each pair has its own.
    @Volatile
    private var memoryPair = connection.pair.value

    private val _work = MutableStateFlow<LanguageWork>(LanguageWork.Idle)
    val work: StateFlow<LanguageWork> = _work.asStateFlow()

    /** The languages on the glasses, as far as this phone knows: the built-in one, those installed from here, the one in use. */
    private val _installed = MutableStateFlow(memory.installed(memoryPair) + "en_US")
    val installed: StateFlow<Set<String>> = _installed.asStateFlow()

    init {
        scope.launch {
            connection.pair.filterNotNull().distinctUntilChanged().collect { serial ->
                if (serial == memoryPair) return@collect
                memoryPair = serial
                _installed.value = memory.installed(serial) + "en_US"
            }
        }
    }

    private val _offers = MutableStateFlow<PackOffers>(PackOffers.Unknown)
    val offers: StateFlow<PackOffers> = _offers.asStateFlow()

    private var asking: Job? = null

    private var job: Job? = null

    init {
        // Meta answers for one pair on one firmware.
        scope.launch {
            connection.state.mapNotNull { it.info }.map { it.serial to it.build }.distinctUntilChanged().drop(1).collect {
                asking?.cancel()
                _offers.value = PackOffers.Unknown
            }
        }
        // The voice in use says its language is there.
        scope.launch { settings.state.collect { languageOfVoice(settings.value(VOICE_KEY))?.takeUnless { it.partner }?.let { markInstalled(it.locale) } } }
    }

    /** Ask Meta which languages it has a pack of. */
    fun refreshOffers() {
        asking?.cancel()
        _offers.value = PackOffers.Asking
        asking = scope.launch {
            val answer = runCatching { ask(GLASSES_LANGUAGES.mapNotNull { it.pack }) }.fold(
                { found -> PackOffers.Found(found.associateBy { it.feature.removePrefix(LANGUAGE_FEATURE) }) },
                { PackOffers.Failed(it.message.orEmpty(), it is IOException || (it as? TokenError)?.unreachable == true) },
            )
            ensureActive()
            _offers.value = answer
        }
    }

    fun install(language: GlassesLanguage) {
        val pack = language.pack ?: return
        if (job?.isActive == true) return
        launchWork(language) {
            step(language, LanguageWork.Step.ASKING)
            val offer = ask(listOf(pack)).firstOrNull() ?: throw LanguageError("Meta has no pack of this language for these glasses", Res.string.language_err_no_pack)
            val carrier = carrier ?: throw LanguageError("no Wi-Fi link to the glasses", Res.string.language_err_wifi)
            PackFiles.makeDir(dir)
            // Named by version: a zip left by a failed send is not sent for a newer one, and older ones go.
            val name = "${offer.resource}-${offer.version}.zip"
            val zip = "$dir/$name"
            PackFiles.names(dir).filter { (it.startsWith(offer.resource + "-") || it.startsWith(offer.resource + ".zip")) && !it.startsWith(name) }
                .forEach { PackFiles.delete("$dir/$it") }
            if (PackFiles.length(zip) == null) {
                log("Language: downloading ${offer.resource} ${offer.version}, ${sizeText(offer.size)}")
                downloadPack(offer, zip, SPARE_BYTES) { done -> _work.value = LanguageWork.Working(language, LanguageWork.Step.DOWNLOADING, done, offer.size) }
            }
            if (connection.state.value.link != LinkState.READY) throw LanguageError("the glasses are not connected", Res.string.language_err_offline)
            val size = PackFiles.length(zip) ?: 0L
            step(language, LanguageWork.Step.SENDING, 0, size)
            log("Language: sending $name to the glasses over Wi-Fi")
            // The name as the Meta app sends it: it-language_resource becomes it_language_resource.zip.
            val why = carrier.overWifi { mux ->
                carrier.send(mux, NAMESPACE, offer.resource.replace('-', '_') + ".zip", zip) { done ->
                    _work.value = LanguageWork.Working(language, LanguageWork.Step.SENDING, done, size)
                }
            }
            if (why != null) throw LanguageError(why, Res.string.language_err_wifi)
            markInstalled(language.locale)
            PackFiles.delete(zip)
            step(language, LanguageWork.Step.SWITCHING)
            switchVoice(language.defaultVoice)
            log("Language: ${language.locale} is on the glasses")
            _work.value = LanguageWork.Finished(language)
        }
    }

    /** Runs [block] as the one job: cancelled, the card goes; failed, it says why. */
    private fun launchWork(language: GlassesLanguage, block: suspend () -> Unit) {
        job = scope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                _work.value = LanguageWork.Idle
                throw error
            } catch (error: Exception) {
                log("Language: ${language.locale} failed: ${error.message}")
                val step = (_work.value as? LanguageWork.Working)?.step
                val offline = error is IOException || (error as? TokenError)?.unreachable == true
                val known: LanguageError? = when {
                    error is LanguageError -> error
                    error is DownloadError -> when (error.problem) {
                        DownloadError.Problem.RESTART -> LanguageError(error.message.orEmpty(), Res.string.language_err_restart)
                        DownloadError.Problem.STATUS -> LanguageError(error.message.orEmpty(), Res.string.language_err_download, error.status)
                        DownloadError.Problem.CHECKSUM -> LanguageError(error.message.orEmpty(), Res.string.language_err_checksum)
                    }
                    error is NoSpace -> LanguageError(error.message.orEmpty(), Res.string.language_err_space, ByteCount(error.bytes))
                    step == LanguageWork.Step.SENDING -> LanguageError(error.message.orEmpty(), Res.string.language_err_wifi)
                    offline && (step == LanguageWork.Step.ASKING || step == LanguageWork.Step.DOWNLOADING) -> LanguageError(error.message.orEmpty(), Res.string.language_err_network)
                    else -> null
                }
                _work.value = LanguageWork.Failed(language, known?.words, known?.args?.toList().orEmpty(), error.message.orEmpty())
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    fun dismiss() {
        if (job?.isActive != true) _work.value = LanguageWork.Idle
    }

    /** Switch to [voice]; a phone language is checked on the phone first, then confirmed by the glasses. */
    fun use(voice: GlassesVoice) {
        if (job?.isActive == true) return
        val language = languageOfVoice(voice.id) ?: return
        // A voice on the glasses: its row shows the switch and a refusal, as the glasses report them.
        if (!language.partner) {
            settings.write(VOICE_KEY, voice.id)
            return
        }
        launchWork(language) {
            if (connection.state.value.link != LinkState.READY) throw LanguageError("the glasses are not connected", Res.string.language_err_offline)
            step(language, LanguageWork.Step.CHECKING_PHONE)
            val recognitionChecked = checkPhone(voice.id)
            step(language, LanguageWork.Step.SWITCHING)
            switchVoice(voice.id)
            prepare(language)
            _work.value = LanguageWork.Finished(language, recognitionChecked)
        }
    }

    /**
     * Whether the phone can hear and speak a phone voice's language; throws a [LanguageError] when it cannot. False
     * when the phone did not say it recognises the language.
     */
    open suspend fun checkPhone(voiceId: String): Boolean = !isPhoneVoice(voiceId)

    /** What the phone readies for a phone language just switched to. */
    protected open fun prepare(language: GlassesLanguage) {}

    suspend fun switchVoice(voiceId: String) {
        if (!settings.write(VOICE_KEY, voiceId)) throw LanguageError("the voice could not be sent to the glasses", Res.string.language_err_send)
        val defaultVoice = settings.catalogue[VOICE_KEY]?.default
        val confirmed = withTimeoutOrNull(20_000) {
            settings.state.first { state ->
                VOICE_KEY !in state.pending && (state.stored[VOICE_KEY] ?: defaultVoice) == voiceId
            }
        }
        if (confirmed == null) {
            throw if (VOICE_KEY in settings.state.value.kept) LanguageError("the glasses kept their previous voice", Res.string.language_err_kept)
            else LanguageError("the glasses did not confirm the voice", Res.string.language_err_unconfirmed)
        }
    }

    private fun step(language: GlassesLanguage, step: LanguageWork.Step, done: Long = 0, total: Long = 0) {
        _work.value = LanguageWork.Working(language, step, done, total)
    }

    private fun markInstalled(locale: String) {
        if (locale in _installed.value) return
        _installed.update { it + locale }
        memory.keep(memoryPair, _installed.value - "en_US")
    }

    private fun ask(packs: List<String>): List<PackOffer> = offersFor(packs.map { LANGUAGE_FEATURE + it })

    /** What Meta has for these glasses under the constellation [features], named in full. */
    fun offersFor(features: List<String>): List<PackOffer> {
        val info = connection.state.value.info ?: error("connect the glasses once, so they say which they are")
        val build = parseBuild(info.build)?.takeIf { it.firmware.isNotEmpty() } ?: error("the glasses' build is unknown")
        return login.withToken { token -> fetchPackOffers(token, info.serial, build.firmware, features, build.otaType) }
    }

    private companion object {
        const val NAMESPACE = "language_resource"
        const val SPARE_BYTES = 50_000_000L
    }
}
