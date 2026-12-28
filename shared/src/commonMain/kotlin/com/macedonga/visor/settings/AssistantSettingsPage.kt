package com.macedonga.visor.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.macedonga.visor.ui.pluralStringResource
import com.macedonga.visor.ui.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.AgentsKey
import com.macedonga.visor.OnPhoneKey
import com.macedonga.visor.IntegrationsKey
import com.macedonga.visor.PlaceKey
import com.macedonga.visor.MemoriesKey
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.WakeWordKey
import com.macedonga.visor.core.assistant.liveService
import com.macedonga.visor.core.assistant.offline
import com.macedonga.visor.core.assistant.service
import com.macedonga.visor.core.assistant.ANSWER_WAITS
import com.macedonga.visor.core.assistant.AssistantConfig
import com.macedonga.visor.core.assistant.AssistantPhase
import com.macedonga.visor.core.assistant.CHATGPT_USAGE
import com.macedonga.visor.core.assistant.ChatGptPlan
import com.macedonga.visor.core.assistant.ModelInfo
import com.macedonga.visor.core.assistant.ModelRefused
import com.macedonga.visor.core.assistant.ModelsError
import com.macedonga.visor.core.assistant.PhoneCalendar
import com.macedonga.visor.core.assistant.Provider
import com.macedonga.visor.core.assistant.Refusal
import com.macedonga.visor.core.assistant.SPEECH_LANGUAGES
import com.macedonga.visor.core.assistant.AnswerSpeechMode
import com.macedonga.visor.core.assistant.SpeechConfig
import com.macedonga.visor.core.assistant.SpeechModel
import com.macedonga.visor.core.assistant.TtsPath
import com.macedonga.visor.core.assistant.isLiveModelId
import com.macedonga.visor.core.assistant.listModels
import com.macedonga.visor.core.assistant.liveVoicesFor
import com.macedonga.visor.core.assistant.muse.MuseAccount
import com.macedonga.visor.core.assistant.speechCatalogKey
import com.macedonga.visor.core.assistant.speechConfig
import com.macedonga.visor.core.assistant.speechModels
import com.macedonga.visor.core.assistant.speechProblem
import com.macedonga.visor.core.assistant.speechVoices
import com.macedonga.visor.core.assistant.speechKeyFor
import com.macedonga.visor.core.assistant.probeSpeechService
import com.macedonga.visor.core.assistant.speechPairAllowed
import com.macedonga.visor.core.assistant.answerSpeechActive
import com.macedonga.visor.core.assistant.cancelSpeechPreview
import com.macedonga.visor.core.assistant.speechModeOf
import com.macedonga.visor.core.assistant.normalizeSpeechUrl
import com.macedonga.visor.core.assistant.isOpenAiSpeechUrl
import com.macedonga.visor.core.assistant.SPEECH_NEED_PAIR
import com.macedonga.visor.core.assistant.SPEECH_NO_KEY
import com.macedonga.visor.core.assistant.SPEECH_LIVE_LIMIT
import com.macedonga.visor.core.assistant.SPEECH_NEED_OPENAI
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.language.VOICE_KEY
import com.macedonga.visor.language.isPhoneVoice
import com.macedonga.visor.language.ownLocaleName
import com.macedonga.visor.metaai.LocalAssistantPhone
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.nowMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource

/** What came of asking the provider for its models, which is also the test of the key. */
internal sealed interface KeyCheck {
    data object None : KeyCheck
    data object Checking : KeyCheck
    data class Works(val models: List<ModelInfo>) : KeyCheck
    data class Refused(val words: String, val why: Refusal? = null) : KeyCheck
    data class Failed(val words: String, val why: Refusal? = null) : KeyCheck
}

/** What a refusal means, in the app's words, and the button that fixes it, when there is one. */
private class Fix(val words: String, val action: String?, val run: () -> Unit)

/**
 * Meta AI: whether Visor answers "Hey Meta", with which provider, key and model (listed live from the provider,
 * which also proves the key), how it answers, and the glasses' own assistant settings under them.
 */
@Composable
fun AssistantSettingsPage(model: AssistantSettings, onLogin: () -> Unit, open: (PlaceKey) -> Unit) {
    val phone = LocalAssistantPhone.current
    val settings = LocalSettingsDeck.current.settings
    val config by model.store.config.collectAsStateWithLifecycle()
    // Nothing, not even a key's test, goes to a service the person has not allowed.
    val consent by model.store.consent.collectAsStateWithLifecycle()
    val allowed = consent[config.service.id] == true
    val settingsState by settings.state.collectAsStateWithLifecycle()
    val voice = settingsState.stored[VOICE_KEY] ?: settings.value(VOICE_KEY)
    val partner = isPhoneVoice(voice)
    val sessionVoices by model.store.sessionVoices.collectAsStateWithLifecycle()
    val phase by model.phase.collectAsStateWithLifecycle()
    val mic = phone.settingsMic()
    val hearing = mic.allowed
    // Home-network addresses can need the phone's leave (#184).
    val lan = phone.localNetwork()
    val lanAllowed = lan.allowed
    val lanUrls = listOfNotNull(
        config.baseUrl.takeIf { config.provider == Provider.OPENAI_COMPATIBLE },
        config.liveBaseUrl.takeIf { config.liveProvider == Provider.OPENAI_COMPATIBLE && !config.liveSameProvider },
        config.phraseBaseUrl.takeIf { it.isNotBlank() },
        config.ttsBaseUrl.takeIf { config.tts == TtsPath.CLOUD || config.answerSpeech },
    )
    val needsLan by produceState(false, lanAllowed, lanUrls) { value = !lanAllowed && lanUrls.any { phone.reachesLocalNetwork(it) } }

    // The one new events go to comes first; read again when the page comes back, for a permission given or an account added.
    var calendarRead by rememberOnResume { nowMillis() }
    val calendars by produceState(emptyList<PhoneCalendar>(), calendarRead) { value = model.datebook?.calendars().orEmpty() }

    var check by remember { mutableStateOf<KeyCheck>(KeyCheck.None) }
    val loginEnded by model.muse.loginEnded.collectAsStateWithLifecycle()
    LaunchedEffect(config.provider, config.apiKey, config.baseUrl, config.chatGpt, config.muse, loginEnded, lanAllowed, allowed) {
        // A made-up phone's key is not one, and nothing is asked of a model there. Meta is not asked again with a dead login.
        if (!config.hasModel || offline || !allowed || config.provider == Provider.PHONE || config.provider == Provider.MUSE && loginEnded) {
            check = KeyCheck.None
            return@LaunchedEffect
        }
        check = KeyCheck.Checking
        delay(350)
        check = try {
            val models = listModels(config, model.chatGpt, model.muse)
            // The plan lists only models it answers with, in its own order: the first is the one to start from.
            if (config.provider == Provider.CHATGPT && config.model.isBlank()) {
                models.firstOrNull()?.let { m -> model.store.update { it.copy(model = m.id) } }
            }
            KeyCheck.Works(models)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Gemini refuses a wrong key with 400, not 401.
            val why = (e as? ModelsError)?.why
            if ((e as? ModelsError)?.refused == true || why == Refusal.KEY) KeyCheck.Refused(e.message.orEmpty(), why)
            else KeyCheck.Failed(e.message ?: e::class.simpleName.orEmpty(), why)
        }
    }

    // Listing the speech service's models checks its key and fills the model list.
    var ttsCheck by remember { mutableStateOf<KeyCheck>(KeyCheck.None) }
    LaunchedEffect(config.tts, config.answerSpeech, config.ttsBaseUrl, config.ttsApiKey, lanAllowed) {
        val boundKey = config.speechKeyFor(config.ttsBaseUrl)
        if ((config.tts != TtsPath.CLOUD && !config.answerSpeech) || boundKey.isBlank()) {
            ttsCheck = KeyCheck.None
            return@LaunchedEffect
        }
        ttsCheck = KeyCheck.Checking
        delay(350)
        ttsCheck = try {
            KeyCheck.Works(probeSpeechService(config))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.message == SPEECH_NO_KEY) KeyCheck.Refused("") else KeyCheck.Failed("")
        }
    }

    // Listing the wake phrase server's models checks its address and key and fills its model list.
    var phraseCheck by remember { mutableStateOf<KeyCheck>(KeyCheck.None) }
    LaunchedEffect(config.phraseBaseUrl, config.phraseApiKey, lanAllowed, consent) {
        val probe = config.phraseConfig
        if (probe == null || !model.store.allows(probe.service)) {
            phraseCheck = KeyCheck.None
            return@LaunchedEffect
        }
        phraseCheck = KeyCheck.Checking
        delay(350)
        phraseCheck = try {
            KeyCheck.Works(listModels(probe))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if ((e as? ModelsError)?.refused == true) KeyCheck.Refused(e.message.orEmpty()) else KeyCheck.Failed(e.message ?: e::class.simpleName.orEmpty())
        }
    }

    var liveCheck by remember { mutableStateOf<KeyCheck>(KeyCheck.None) }
    LaunchedEffect(config.liveProvider, config.liveSameProvider, config.liveApiKey, config.liveBaseUrl, lanAllowed, consent) {
        val p = config.liveProvider
        if (p == null || config.liveSameProvider || config.liveService?.let(model.store::allows) != true ||
            (p != Provider.OPENAI_COMPATIBLE && config.liveApiKey.isBlank()) ||
            (p == Provider.OPENAI_COMPATIBLE && config.liveBaseUrl.isBlank())
        ) {
            liveCheck = KeyCheck.None
            return@LaunchedEffect
        }
        liveCheck = KeyCheck.Checking
        delay(350)
        val probe = config.copy(provider = p, apiKey = config.liveApiKey, baseUrl = config.liveBaseUrl)
        liveCheck = try {
            KeyCheck.Works(listModels(probe))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val why = (e as? ModelsError)?.why
            if ((e as? ModelsError)?.refused == true || why == Refusal.KEY) KeyCheck.Refused(e.message.orEmpty(), why)
            else KeyCheck.Failed(e.message ?: e::class.simpleName.orEmpty(), why)
        }
    }

    var sheet by remember { mutableStateOf<String?>(null) }

    // Sign in with ChatGPT: the page opens once; back in Visor the plan's first use is said once.
    val signIn by model.chatGpt.signIn.collectAsStateWithLifecycle()
    val registered by model.chatGpt.registered.collectAsStateWithLifecycle()
    val limited by model.chatGpt.limited.collectAsStateWithLifecycle()
    val notShared by model.chatGpt.notShared.collectAsStateWithLifecycle()
    val noteShown by model.chatGpt.noteShown.collectAsStateWithLifecycle()
    var opened by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(signIn) {
        val s = signIn
        if (s is ChatGptPlan.SignIn.Waiting && s.url != opened) {
            opened = s.url
            model.chatGpt.pageOpened(s.url)
            phone.browse(s.url)
        }
    }
    // Back from the browser without signing in: the row stops waiting.
    LifecycleResumeEffect(Unit) {
        model.chatGpt.leftBrowser()
        onPauseOrDispose { }
    }
    val plan = config.provider == Provider.CHATGPT
    LaunchedEffect(plan, config.chatGpt, noteShown) {
        if (plan && config.chatGpt.isNotEmpty() && !noteShown) sheet = "plan_note"
    }
    val ownMuse = config.provider == Provider.MUSE
    val ownAgent = config.provider == Provider.AGENT
    val ownPhone = config.provider == Provider.PHONE
    val agents by model.agents.store.agents.collectAsStateWithLifecycle()
    val museLink by model.muse.link.collectAsStateWithLifecycle()
    var atLogin by rememberSaveable { mutableStateOf(false) }
    // Picked, or back from the login: a Muse needs nothing else of the person.
    LifecycleResumeEffect(ownMuse) {
        if (atLogin) model.muse.backFromLogin()
        atLogin = false
        if (ownMuse && !offline && config.muse.isEmpty() && model.muse.canConnect && model.muse.link.value == MuseAccount.Link.Idle) model.muse.connect()
        onPauseOrDispose { }
    }
    val noSearch by model.store.noSearch.collectAsStateWithLifecycle()
    val noAudio by model.store.noAudio.collectAsStateWithLifecycle()

    var trial by remember { mutableStateOf("") }
    var trialError by remember { mutableStateOf<Throwable?>(null) }
    var trying by remember { mutableStateOf(false) }
    var ttsTrying by remember { mutableStateOf(false) }
    var ttsProblem by remember { mutableStateOf<String?>(null) }
    var answerTrying by remember { mutableStateOf(false) }
    var answerProblem by remember { mutableStateOf<String?>(null) }
    var previewEpoch by remember { mutableStateOf(0) }
    LaunchedEffect(config.answerSpeechModel, config.answerSpeechVoice, config.answerSpeechMode, config.ttsModel, config.ttsVoice, config.answerSpeech, config.tts, config.ttsBaseUrl, config.ttsApiKey, config.ttsKeyUrl) {
        previewEpoch += 1
        cancelSpeechPreview()
        ttsTrying = false
        ttsProblem = null
        answerTrying = false
        answerProblem = null
    }
    var listedSpeechModels by remember { mutableStateOf<List<SpeechModel>>(emptyList()) }
    var speechCatalogProblem by remember { mutableStateOf<String?>(null) }
    var pendingSpeechModel by remember { mutableStateOf("") }
    var pendingReserveModel by remember { mutableStateOf("") }
    LaunchedEffect(config.answerSpeech, config.ttsBaseUrl, config.ttsApiKey, config.ttsKeyUrl) {
        if (!config.answerSpeech || !isOpenAiSpeechUrl(config.ttsBaseUrl)) {
            listedSpeechModels = emptyList()
            speechCatalogProblem = null
            return@LaunchedEffect
        }
        val key = config.speechCatalogKey()
        try {
            val listed = speechModels(config.speechConfig())
            if (config.speechCatalogKey() != key) return@LaunchedEffect
            listedSpeechModels = listed
            speechCatalogProblem = if (listed.isEmpty()) SPEECH_NEED_PAIR else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (config.speechCatalogKey() == key) speechCatalogProblem = SPEECH_NEED_PAIR
        }
    }
    val scope = rememberCoroutineScope()
    val phoneSpeaks = phoneSpeaksVoice(voice, sessionVoices) || config.speechLanguage.isNotEmpty()
    val openAiSpeech = isOpenAiSpeechUrl(config.ttsBaseUrl)
    val newSpeechMode = answerSpeechActive(config)
    val keyHeldElsewhere = config.ttsApiKey.isNotBlank() && config.speechKeyFor(config.ttsBaseUrl).isBlank()
    val known = settings.specs.keys

    SettingsPage(stringResource(Res.string.topic_meta_ai)) {
        item(key = "main") {
            Rows(
                { model.Toggle("assistant", sub = phase.words()) },
                if (!hearing) row {
                    RowFrame(stringResource(Res.string.access_mic), onClick = null) {
                        ActionPill(stringResource(Res.string.allow), mic.ask, modifier = Modifier.padding(start = 12.dp))
                    }
                } else null,
                if (needsLan) row {
                    RowFrame(stringResource(Res.string.mcp_local_network), onClick = null) {
                        ActionPill(stringResource(Res.string.allow), lan.ask, modifier = Modifier.padding(start = 12.dp))
                    }
                } else null,
            )
        }
        item(key = "model") {
            Column {
                SectionLabel(stringResource(Res.string.ai_section_model))
                Rows(
                    { ValueRow(stringResource(Res.string.ai_provider), if (ownAgent) config.agentName else providerName(config.provider), onClick = { sheet = "provider" }) },
                    if (config.provider == Provider.OPENAI_COMPATIBLE) row {
                        ValueRow(stringResource(Res.string.ai_base_url), config.baseUrl, onClick = { sheet = "url" })
                    } else null,
                    if (plan) row {
                        ChatGptRow(config.chatGpt, signIn, limited, notShared, check, onStart = model.chatGpt::start, onOpen = { sheet = "chatgpt" })
                    } else if (ownMuse) row {
                        MuseRow(
                            config.muse, museLink, check, needsLogin = loginEnded || !model.muse.canConnect,
                            onConnect = model.muse::connect, onLogin = { atLogin = true; onLogin() },
                        )
                    } else if (ownAgent) null else if (ownPhone) row {
                        ValueRow(stringResource(Res.string.ai_model), onPhoneSummary(model), onClick = { open(OnPhoneKey) })
                    } else row {
                        val (sub, problem) = keyWords(check)
                        val why = (check as? KeyCheck.Refused)?.why ?: (check as? KeyCheck.Failed)?.why
                        val fix = why?.let { fixFor(it, config.provider) { sheet = "model" } }
                        RowFrame(
                            stringResource(Res.string.ai_key),
                            onClick = { sheet = "key" },
                            value = masked(config.apiKey) ?: stringResource(Res.string.settings_not_set),
                            sub = sub, problem = fix?.words ?: problem, busy = check == KeyCheck.Checking,
                            below = fix?.action?.let { label -> { ActionPill(label, fix.run, Modifier.padding(top = 8.dp), quiet = true) } },
                        ) {
                            Icon(VisorIcons.Chevron, null, Modifier.padding(start = 8.dp).size(16.dp), tint = Visor.colors.textTertiary)
                        }
                    },
                    // Shown while the browser is out too: a refused page tells Visor nothing.
                    if (plan && config.chatGpt.isEmpty() && registered && signIn !is ChatGptPlan.SignIn.Finishing) row {
                        ValueRow(
                            stringResource(Res.string.onboard_login_other), null, onClick = model.chatGpt::startAnew,
                            sub = stringResource(Res.string.ai_chatgpt_other_sub),
                        )
                    } else null,
                    // A Muse has no models to pick from.
                    if (!ownMuse && !ownAgent && !ownPhone) row {
                        ValueRow(
                            stringResource(Res.string.ai_model),
                            modelWords(config.answerModel).ifEmpty { stringResource(Res.string.settings_not_set) },
                            onClick = { sheet = "model" },
                        )
                    } else null,
                    if (!ownMuse && !ownAgent && !ownPhone) row {
                        ValueRow(
                            stringResource(Res.string.ai_lines_model),
                            if (config.linesModel.isBlank()) stringResource(Res.string.ai_same_model) else modelWords(config.linesModel),
                            onClick = { sheet = "lines" },
                        )
                    } else null,
                    {
                        // Tests the key and the model: the answer, or why there is none, comes under the row.
                        val ready = check !is KeyCheck.Refused && config.hasModel && allowed
                        val prompt = stringResource(Res.string.ai_try_prompt)
                        val fix = (trialError as? ModelRefused)?.why?.let { fixFor(it, config.provider) { sheet = "model" } }
                        RowFrame(
                            stringResource(Res.string.ai_try),
                            dim = !ready,
                            onClick = if (ready && !trying) ({
                                trial = ""
                                trialError = null
                                trying = true
                                scope.launch {
                                    runCatching { model.ask(prompt) }
                                        .onSuccess { trial = it }
                                        .onFailure { trialError = it }
                                    trying = false
                                }
                            }) else null,
                            sub = trial.ifEmpty { null },
                            problem = fix?.words ?: trialError?.let { stringResource(Res.string.ai_try_failed, it.message.orEmpty()) },
                            below = fix?.action?.let { label -> { ActionPill(label, fix.run, Modifier.padding(top = 8.dp), quiet = true) } },
                            busy = trying,
                        )
                    },
                    if (config.hasModel && !ownPhone) row { ConsentRow(model.store, config.service) } else null,
                    if (!ownPhone) onPhoneSummary(model)?.let { row { ValueRow(stringResource(Res.string.on_phone_without), it, onClick = { open(OnPhoneKey) }) } } else null,
                )
            }
        }
        item(key = "live_ai") {
            val liveProvider = config.liveProvider
            Column {
                SectionLabel(stringResource(Res.string.meta_ai_live_ai))
                Rows(
                    {
                        ValueRow(
                            stringResource(Res.string.ai_provider),
                            liveProvider?.let { providerName(it) } ?: stringResource(Res.string.ai_same_model),
                            sub = if (liveProvider == null) stringResource(Res.string.ai_live_same_sub) else null,
                            onClick = { sheet = "live_provider" },
                        )
                    },
                    if (liveProvider == Provider.OPENAI_COMPATIBLE && !config.liveSameProvider) row {
                        ValueRow(stringResource(Res.string.ai_base_url), config.liveBaseUrl, onClick = { sheet = "live_url" })
                    } else null,
                    if (liveProvider != null && !config.liveSameProvider) row {
                        val (sub, problem) = keyWords(liveCheck)
                        val why = (liveCheck as? KeyCheck.Refused)?.why ?: (liveCheck as? KeyCheck.Failed)?.why
                        val fix = why?.let { fixFor(it, liveProvider) { sheet = "live_model" } }
                        RowFrame(
                            stringResource(Res.string.ai_key),
                            onClick = { sheet = "live_key" },
                            value = masked(config.liveApiKey) ?: stringResource(Res.string.settings_not_set),
                            sub = sub, problem = fix?.words ?: problem, busy = liveCheck == KeyCheck.Checking,
                            below = fix?.action?.let { label -> { ActionPill(label, fix.run, Modifier.padding(top = 8.dp), quiet = true) } },
                        ) {
                            Icon(VisorIcons.Chevron, null, Modifier.padding(start = 8.dp).size(16.dp), tint = Visor.colors.textTertiary)
                        }
                    } else null,
                    if (liveProvider != null) row {
                        ValueRow(
                            stringResource(Res.string.ai_model),
                            modelWords(config.effectiveLiveModel.removePrefix("models/")).ifEmpty { stringResource(Res.string.settings_not_set) },
                            onClick = { sheet = "live_model" },
                        )
                    } else null,
                    if (liveProvider != null) row {
                        ValueRow(
                            stringResource(Res.string.ai_tts_voice),
                            config.liveVoice.ifEmpty {
                                liveProvider.liveDefaultVoice.takeIf { it.isNotEmpty() }?.let { stringResource(Res.string.ai_default_model, it) }
                                    ?: stringResource(Res.string.ai_tts_voice_default)
                            },
                            onClick = { sheet = "live_voice" },
                        )
                    } else null,
                    if (liveProvider in Provider.liveSearchers) row {
                        ToggleRow(stringResource(Res.string.ai_web), config.liveWebSearch, { on -> model.store.update { it.copy(liveWebSearch = on) } })
                    } else null,
                    config.liveService?.takeIf { !config.liveSameProvider && config.hasLiveModel }?.let { live -> row { ConsentRow(model.store, live) } },
                )
            }
        }
        item(key = "wake_phrase") {
            Column {
                SectionLabel(stringResource(Res.string.ai_section_phrase))
                Rows(
                    row {
                        ValueRow(
                            stringResource(Res.string.ai_phrase_url),
                            config.phraseBaseUrl.ifEmpty { stringResource(Res.string.ai_same_model) },
                            sub = stringResource(Res.string.ai_phrase_url_sub),
                            onClick = { sheet = "phrase_url" },
                        )
                    },
                    if (config.phraseBaseUrl.isNotBlank()) row {
                        val (sub, problem) = when (val c = phraseCheck) {
                            KeyCheck.None -> null to null
                            KeyCheck.Checking -> stringResource(Res.string.ai_key_checking) to null
                            is KeyCheck.Works -> pluralStringResource(Res.plurals.ai_key_works, c.models.size, c.models.size) to null
                            is KeyCheck.Refused -> null to stringResource(Res.string.ai_key_refused, c.words)
                            is KeyCheck.Failed -> null to stringResource(Res.string.ai_key_failed, c.words)
                        }
                        ValueRow(
                            stringResource(Res.string.ai_phrase_key),
                            masked(config.phraseApiKey) ?: stringResource(Res.string.settings_not_set),
                            onClick = { sheet = "phrase_key" }, sub = sub, problem = problem, busy = phraseCheck == KeyCheck.Checking,
                        )
                    } else null,
                    if (config.phraseBaseUrl.isNotBlank()) row {
                        ValueRow(
                            stringResource(Res.string.ai_model),
                            modelWords(config.phraseModel).ifEmpty { stringResource(Res.string.settings_not_set) },
                            onClick = { sheet = "phrase_model" },
                        )
                    } else null,
                    config.phraseConfig?.let { phrase -> row { ConsentRow(model.store, phrase.service) } },
                )
            }
        }
        item(key = "behaviour") {
            Column {
                SectionLabel(stringResource(Res.string.ai_section_answers))
                Rows(
                    if (!partner) row {
                        ValueRow(
                            stringResource(Res.string.ai_speech_language),
                            config.speechLanguage.takeIf { it.isNotEmpty() }?.let(::languageName) ?: stringResource(Res.string.ai_speech_language_glasses),
                            onClick = { sheet = "speech" },
                        )
                    } else null,
                    {
                        // When the glasses can't speak a turn, their own voice is no choice; the cloud still is.
                        PillsRow(
                            stringResource(Res.string.ai_voice),
                            listOf(
                                TtsPath.GLASSES to stringResource(Res.string.ai_voice_glasses),
                                TtsPath.PHONE to stringResource(Res.string.ai_voice_phone),
                                TtsPath.CLOUD to stringResource(Res.string.ai_tts_cloud),
                            ).filter { (path, _) -> !phoneSpeaks || path != TtsPath.GLASSES },
                            if (phoneSpeaks && config.tts == TtsPath.GLASSES) TtsPath.PHONE else config.tts,
                            onPick = { path -> model.store.update { it.copy(tts = path) } },
                        )
                    },
                    if (config.tts == TtsPath.CLOUD || config.answerSpeech) row {
                        ValueRow(stringResource(Res.string.ai_tts_url), config.ttsBaseUrl, onClick = { sheet = "tts_url" })
                    } else null,
                    if (config.tts == TtsPath.CLOUD || config.answerSpeech) row {
                        val (sub, problem) = when (val c = ttsCheck) {
                            KeyCheck.None -> null to null
                            KeyCheck.Checking -> stringResource(Res.string.ai_key_checking) to null
                            is KeyCheck.Works -> pluralStringResource(Res.plurals.ai_key_works, c.models.size, c.models.size) to null
                            is KeyCheck.Refused -> null to stringResource(Res.string.ai_key_refused, c.words)
                            is KeyCheck.Failed -> null to stringResource(Res.string.ai_key_failed, c.words)
                        }
                        ValueRow(
                            stringResource(Res.string.ai_tts_key),
                            if (config.speechKeyFor(config.ttsBaseUrl).isBlank()) stringResource(Res.string.settings_not_set) else masked(config.ttsApiKey) ?: stringResource(Res.string.settings_not_set),
                            onClick = { sheet = "tts_key" },
                            sub = if (keyHeldElsewhere) stringResource(Res.string.ai_answer_speech_key_kept) else sub,
                            problem = problem, busy = ttsCheck == KeyCheck.Checking,
                        )
                    } else null,
                    if (config.tts == TtsPath.CLOUD && !newSpeechMode) row {
                        ValueRow(
                            stringResource(Res.string.ai_tts_model),
                            modelWords(config.ttsModel).ifEmpty { stringResource(Res.string.settings_not_set) },
                            onClick = { sheet = "tts_model" },
                        )
                    } else null,
                    if (config.tts == TtsPath.CLOUD && !newSpeechMode) row {
                        ValueRow(
                            stringResource(Res.string.ai_tts_voice),
                            config.ttsVoice.ifEmpty { stringResource(Res.string.ai_tts_voice_default) },
                            onClick = { sheet = "tts_voice" },
                        )
                    } else null,
                    row {
                        ToggleRow(
                            stringResource(Res.string.ai_answer_speech),
                            config.answerSpeech,
                            { on -> model.store.update { it.copy(answerSpeech = on) } },
                            sub = stringResource(Res.string.ai_answer_speech_sub),
                            problem = if (config.answerSpeech && !newSpeechMode) speechProblemText(SPEECH_NEED_OPENAI) else if (config.answerSpeech) speechProblemText(speechProblem(config)).ifEmpty { speechCatalogProblem?.let { speechProblemText(it) } } else null,
                        )
                    },
                    if (newSpeechMode) row {
                        val pair = listOf(config.answerSpeechModel, config.answerSpeechVoice).filter { it.isNotBlank() }.joinToString(" · ")
                        ValueRow(
                            stringResource(Res.string.ai_answer_speech_model),
                            pair.ifEmpty { stringResource(Res.string.settings_not_set) },
                            onClick = { sheet = "answer_speech_model" },
                            problem = speechProblemText(speechProblem(config)).ifEmpty { speechCatalogProblem?.let { speechProblemText(it) } },
                        )
                    } else null,
                    if (newSpeechMode) row {
                        ValueRow(
                            stringResource(Res.string.ai_answer_speech_reserve),
                            listOf(config.answerSpeechReserveModel, config.answerSpeechReserveVoice).filter { it.isNotBlank() }.joinToString(" · ")
                                .ifEmpty { stringResource(Res.string.ai_answer_speech_none) },
                            onClick = { sheet = "answer_speech_reserve" },
                        )
                    } else null,
                    if (newSpeechMode) row {
                        ToggleRow(
                            stringResource(Res.string.ai_answer_speech_phone),
                            config.answerSpeechPhone,
                            { on -> model.store.update { it.copy(answerSpeechPhone = on) } },
                            sub = stringResource(Res.string.ai_answer_speech_phone_sub),
                        )
                    } else null,
                    if (newSpeechMode && model.previewSpeech != null) row {
                        val sample = stringResource(Res.string.ai_tts_sample)
                        val previewFailed = stringResource(Res.string.ai_answer_speech_failed)
                        RowFrame(
                            stringResource(Res.string.ai_answer_speech_try),
                            onClick = if (!answerTrying) ({
                                answerProblem = null
                                answerTrying = true
                                val epoch = previewEpoch
                                scope.launch {
                                    try {
                                        model.previewSpeech?.invoke(config, sample)
                                    } catch (_: CancellationException) {
                                    } catch (_: Exception) {
                                        if (epoch == previewEpoch) answerProblem = previewFailed
                                    } finally {
                                        if (epoch == previewEpoch) answerTrying = false
                                    }
                                }
                            }) else null,
                            sub = if (answerTrying) stringResource(Res.string.ai_tts_trying) else null,
                            problem = answerProblem,
                            busy = answerTrying,
                        )
                    } else null,
                    if (!newSpeechMode && config.tts == TtsPath.CLOUD && model.previewCloudSpeech != null) row {
                        val sample = stringResource(Res.string.ai_tts_sample)
                        val previewFailed = stringResource(Res.string.ai_answer_speech_failed)
                        RowFrame(
                            stringResource(Res.string.ai_tts_try),
                            onClick = if (!ttsTrying) ({
                                ttsProblem = null
                                ttsTrying = true
                                val epoch = previewEpoch
                                scope.launch {
                                    try {
                                        model.previewCloudSpeech?.invoke(config, sample)
                                    } catch (_: CancellationException) {
                                    } catch (_: Exception) {
                                        if (epoch == previewEpoch) ttsProblem = previewFailed
                                    } finally {
                                        if (epoch == previewEpoch) ttsTrying = false
                                    }
                                }
                            }) else null,
                            sub = if (ttsTrying) stringResource(Res.string.ai_tts_trying) else null,
                            problem = ttsProblem,
                            busy = ttsTrying,
                        )
                    } else null,
                    if (config.provider.audio) row {
                        val refused = config.audioInput && "${config.provider.name} ${config.answerModel}" in noAudio
                        model.Toggle("audio_input", problem = if (refused) stringResource(Res.string.ai_audio_unavailable) else null)
                    } else null,
                    { model.Toggle("vision") },
                    if (config.vision) row { model.Toggle("always_photo") } else null,
                    if (partner || config.voicePhotos) row { model.Toggle("voice_photos") } else null,
                    if (config.provider.search != null) row {
                        val refused = config.webSearch && "${config.provider.name} ${config.answerModel}" in noSearch
                        model.Toggle("web", problem = if (refused) stringResource(Res.string.ai_web_unavailable) else null)
                    } else null,
                    if (calendars.size > 1) row {
                        ValueRow(stringResource(Res.string.ai_calendar), calendars.first().name, onClick = { sheet = "calendar" })
                    } else null,
                    { model.Toggle("quiet_actions") },
                    { model.Toggle("low_vision") },
                    if (model.shows("confirm_on_display")) row { model.Toggle("confirm_on_display") } else null,
                    if (model.shows("cards_on_display")) row { model.Toggle("cards_on_display") } else null,
                    {
                        PillsRow(
                            stringResource(Res.string.ai_memory_window),
                            listOf(5, 10, 20, 30).map { it to stringResource(Res.string.ai_minutes, it) },
                            config.memoryMinutes,
                            onPick = { m -> model.store.update { it.copy(memoryMinutes = m) } },
                        )
                    },
                    {
                        PillsRow(
                            stringResource(Res.string.ai_answer_wait),
                            ANSWER_WAITS.map { it to stringResource(Res.string.ai_seconds, it) },
                            config.answerWaitSeconds,
                            onPick = { s -> model.store.update { it.copy(answerWaitSeconds = s) } },
                        )
                    },
                    {
                        ValueRow(
                            stringResource(Res.string.ai_instructions),
                            config.instructions.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.ai_instructions_none),
                            onClick = { sheet = "instructions" },
                        )
                    },
                )
            }
        }
        item(key = "places") {
            Column(Modifier.padding(top = 28.dp)) {
                Rows(
                    { NavRow(VisorIcons.Plug, stringResource(Res.string.mcp_title), integrationsSummary(model.hub), onClick = { open(IntegrationsKey) }, onCard = true) },
                    { NavRow(VisorIcons.People, stringResource(Res.string.agents_title), agentsSummary(model), onClick = { open(AgentsKey) }, onCard = true) },
                    { NavRow(VisorIcons.Memory, stringResource(Res.string.meta_ai_memories), null, onClick = { open(MemoriesKey) }, onCard = true) },
                    model.wakeWord?.let { wake -> row { WakeWordRow(wake, onClick = { open(WakeWordKey) }) } },
                )
            }
        }
        item(key = "glasses") {
            Column {
                SectionLabel(stringResource(Res.string.section_on_glasses))
                Rows(*Topic.META_AI.keys.filter { it in known }.map { key -> @Composable { GlassesRow(key) } }.toTypedArray())
            }
        }
        with(model) { features(open) }
    }

    when (sheet) {
        "provider" -> ChoiceSheet(
            stringResource(Res.string.ai_provider),
            Provider.entries.filter { it != Provider.AGENT && (it != Provider.PHONE || model.onPhone.models.isNotEmpty()) }.map { Triple<Any, String, String?>(it, providerName(it), providerDetail(it)) } +
                agents.filter { it.enabled }.map { Triple(it.id, it.name, null) },
            if (ownAgent) config.agent else config.provider,
            onPick = { picked ->
                if (picked is Provider) {
                    model.store.switchProvider(picked)
                    if (picked == Provider.PHONE && !model.store.config.value.hasModel) open(OnPhoneKey)
                }
                else agents.firstOrNull { it.id == picked }?.let { model.store.answerWith(it.id, it.name) }
            },
            onDismiss = { sheet = null },
        )
        "key" -> TextSheet(
            providerName(config.provider) + " · " + stringResource(Res.string.ai_key), config.apiKey,
            onSave = { key -> model.store.update { it.copy(apiKey = key.trim()) } },
            onDismiss = { sheet = null }, secret = true, keyboard = KeyboardType.Password,
            sub = config.provider.keys.takeIf { it.isNotEmpty() }?.let { stringResource(Res.string.ai_key_where, webHost(it)) },
            extra = { set ->
                ActionPill(stringResource(Res.string.ai_paste), { phone.paste()?.let { set(it.trim()) } }, quiet = true)
                if (config.provider.keys.isNotEmpty()) {
                    ActionPill(stringResource(Res.string.ai_get_key), { phone.browse(config.provider.keys) }, quiet = true)
                }
            },
        )
        "chatgpt" -> VisorSheet({ sheet = null }) {
            SheetBody {
                SheetTitle(
                    when {
                        limited -> stringResource(Res.string.ai_chatgpt_limit)
                        notShared -> stringResource(Res.string.ai_chatgpt_not_shared)
                        else -> config.chatGpt
                    },
                    stringResource(
                        when {
                            limited -> Res.string.ai_chatgpt_limit_text
                            notShared -> Res.string.ai_chatgpt_not_eligible
                            else -> Res.string.ai_chatgpt_using
                        },
                    ),
                )
            }
            SheetAnswers(
                stringResource(Res.string.ai_chatgpt_manage), { phone.browse(CHATGPT_USAGE) },
                stringResource(Res.string.mcp_sign_out), {
                    sheet = null
                    model.chatGpt.signOut()
                },
            )
        }
        "plan_note" -> VisorSheet({ model.chatGpt.noteSeen(); sheet = null }) {
            SheetBody { SheetTitle(stringResource(Res.string.ai_chatgpt_plan_title), stringResource(Res.string.ai_chatgpt_plan_text)) }
            SheetAnswers(
                stringResource(Res.string.ai_chatgpt_got_it), { model.chatGpt.noteSeen(); sheet = null },
                stringResource(Res.string.ai_chatgpt_manage), { phone.browse(CHATGPT_USAGE) },
            )
        }
        "url" -> TextSheet(
            stringResource(Res.string.ai_base_url), config.baseUrl, onSave = { url -> model.store.update { it.copy(baseUrl = url.trim()) } },
            onDismiss = { sheet = null }, keyboard = KeyboardType.Uri, valid = ::isWebAddress,
        )
        "instructions" -> TextSheet(
            stringResource(Res.string.ai_instructions), config.instructions, onSave = { text -> model.store.update { it.copy(instructions = text) } },
            onDismiss = { sheet = null }, singleLine = false,
        )
        "calendar" -> ChoiceSheet(
            stringResource(Res.string.ai_calendar),
            calendars.map { c -> Triple(c.id, c.name, c.account.takeIf { it.isNotEmpty() && it != c.name }) },
            calendars.firstOrNull()?.id,
            onPick = { id ->
                model.datebook?.choose(id)
                calendarRead = nowMillis()
            },
            onDismiss = { sheet = null },
        )
        "speech" -> ChoiceSheet(
            stringResource(Res.string.ai_speech_language),
            listOf(Triple("", stringResource(Res.string.ai_speech_language_glasses), null)) + SPEECH_LANGUAGES.map { Triple(it, languageName(it), null) },
            config.speechLanguage,
            onPick = { tag -> model.store.update { it.copy(speechLanguage = tag) } },
            onDismiss = { sheet = null },
        )
        "tts_url" -> TextSheet(
            stringResource(Res.string.ai_tts_url), config.ttsBaseUrl, onSave = { url -> model.store.update { it.copy(ttsBaseUrl = url.trim()) } },
            onDismiss = { sheet = null }, keyboard = KeyboardType.Uri, valid = ::isWebAddress,
        )
        "tts_key" -> TextSheet(
            stringResource(Res.string.ai_tts_key), "", onSave = { key -> model.store.update { it.copy(ttsApiKey = key.trim(), ttsKeyUrl = normalizeSpeechUrl(it.ttsBaseUrl)) } },
            onDismiss = { sheet = null }, secret = true, keyboard = KeyboardType.Password,
            extra = { set -> ActionPill(stringResource(Res.string.ai_paste), { phone.paste()?.let { set(it.trim()) } }, quiet = true) },
        )
        "phrase_url" -> TextSheet(
            stringResource(Res.string.ai_phrase_url), config.phraseBaseUrl,
            onSave = { url -> model.store.update { it.copy(phraseBaseUrl = url.trim()) } },
            onDismiss = { sheet = null }, keyboard = KeyboardType.Uri, valid = { it.isBlank() || isWebAddress(it) },
        )
        "phrase_key" -> TextSheet(
            stringResource(Res.string.ai_phrase_key), config.phraseApiKey, onSave = { key -> model.store.update { it.copy(phraseApiKey = key.trim()) } },
            onDismiss = { sheet = null }, secret = true, keyboard = KeyboardType.Password,
            extra = { set -> ActionPill(stringResource(Res.string.ai_paste), { phone.paste()?.let { set(it.trim()) } }, quiet = true) },
        )
        "phrase_model" -> ModelSheet(
            title = stringResource(Res.string.ai_model),
            check = phraseCheck,
            current = config.phraseModel,
            emptyLabel = null,
            onPick = { id -> model.store.update { it.copy(phraseModel = id) } },
            onDismiss = { sheet = null },
        )
        "tts_model" -> ModelSheet(
            title = stringResource(Res.string.ai_tts_model),
            check = ttsCheck,
            current = config.ttsModel,
            emptyLabel = null,
            onPick = { id -> model.store.update { it.copy(ttsModel = id) } },
            onDismiss = { sheet = null },
        )
        "tts_voice" -> VoiceSheet(
            config.ttsBaseUrl, config.speechKeyFor(config.ttsBaseUrl), config.ttsModel, config.ttsVoice,
            onPick = { name -> model.store.update { it.copy(ttsVoice = name) } }, onDismiss = { sheet = null },
        )
        "model", "lines" -> {
            val lines = sheet == "lines"
            ModelSheet(
                title = stringResource(if (lines) Res.string.ai_lines_model else Res.string.ai_model),
                check = check,
                current = if (lines) config.linesModel else config.model,
                emptyLabel = if (lines) stringResource(Res.string.ai_same_model)
                    else config.provider.defaultModel.takeIf { it.isNotEmpty() }?.let { stringResource(Res.string.ai_default_model, modelWords(it)) },
                onPick = { id -> model.store.update { if (lines) it.copy(linesModel = id) else it.copy(model = id) } },
                onDismiss = { sheet = null },
            )
        }
        "live_provider" -> ChoiceSheet<Provider?>(
            stringResource(Res.string.meta_ai_live_ai) + " · " + stringResource(Res.string.ai_provider),
            listOf(Triple<Provider?, String, String?>(null, stringResource(Res.string.ai_same_model), stringResource(Res.string.ai_live_same_sub))) +
                Provider.liveProviders.map { p ->
                    val detail = if (p == Provider.OPENAI_COMPATIBLE) stringResource(Res.string.ai_openai_compatible) else stringResource(Res.string.ai_live_audio_sub)
                    Triple(p as Provider?, providerName(p), detail)
                },
            config.liveProvider,
            onPick = model.store::switchLiveProvider,
            onDismiss = { sheet = null },
        )
        "live_url" -> TextSheet(
            stringResource(Res.string.meta_ai_live_ai) + " · " + stringResource(Res.string.ai_base_url),
            config.liveBaseUrl,
            onSave = { url -> model.store.update { it.copy(liveBaseUrl = url.trim()) } },
            onDismiss = { sheet = null }, keyboard = KeyboardType.Uri, valid = ::isWebAddress,
        )
        "live_key" -> {
            val liveProvider = config.liveProvider
            if (liveProvider != null) {
                TextSheet(
                    providerName(liveProvider) + " · " + stringResource(Res.string.ai_key), config.liveApiKey,
                    onSave = { key -> model.store.update { it.copy(liveApiKey = key.trim()) } },
                    onDismiss = { sheet = null }, secret = true, keyboard = KeyboardType.Password,
                    sub = liveProvider.keys.takeIf { it.isNotEmpty() }?.let { stringResource(Res.string.ai_key_where, webHost(it)) },
                    extra = { set ->
                        ActionPill(stringResource(Res.string.ai_paste), { phone.paste()?.let { set(it.trim()) } }, quiet = true)
                        if (liveProvider.keys.isNotEmpty()) {
                            ActionPill(stringResource(Res.string.ai_get_key), { phone.browse(liveProvider.keys) }, quiet = true)
                        }
                    },
                )
            }
        }
        "live_model" -> {
            val liveProvider = config.liveProvider
            if (liveProvider != null) {
                ModelSheet(
                    title = stringResource(Res.string.meta_ai_live_ai) + " · " + stringResource(Res.string.ai_model),
                    check = liveModelCheck(if (config.liveSameProvider) check else liveCheck, liveProvider),
                    current = config.liveModel.removePrefix("models/"),
                    emptyLabel = liveProvider.liveDefaultModel.takeIf { it.isNotEmpty() }?.let { stringResource(Res.string.ai_default_model, it) },
                    onPick = { id -> model.store.update { it.copy(liveModel = id.removePrefix("models/")) } },
                    onDismiss = { sheet = null },
                )
            }
        }
        "live_voice" -> {
            val listedLive = liveVoicesFor(config.effectiveLiveModel)
            val savedLive = config.liveVoice.ifBlank { config.liveProvider?.liveDefaultVoice.orEmpty() }
            val voices = if (savedLive.isNotBlank() && savedLive !in listedLive) listedLive + savedLive else listedLive
            if (voices.isNotEmpty()) {
                ChoiceSheet(
                    stringResource(Res.string.meta_ai_live_ai) + " · " + stringResource(Res.string.ai_tts_voice),
                    voices.map { Triple(it, it, null as String?) },
                    savedLive,
                    onPick = { name -> model.store.update { it.copy(liveVoice = name) } },
                    onDismiss = { sheet = null },
                )
            } else {
                TextSheet(
                    stringResource(Res.string.meta_ai_live_ai) + " · " + stringResource(Res.string.ai_tts_voice),
                    config.liveVoice,
                    onSave = { name -> model.store.update { it.copy(liveVoice = name.trim()) } },
                    onDismiss = { sheet = null },
                    hint = config.liveProvider?.liveDefaultVoice?.takeIf { it.isNotEmpty() } ?: "voice-id",
                )
            }
        }
        "answer_speech_model" -> ChoiceSheet(
            stringResource(Res.string.ai_tts_model),
            listedSpeechModels.map { Triple(it.id, it.id, null) },
            config.answerSpeechModel,
            onPick = { id ->
                if (listedSpeechModels.any { it.id == id }) {
                    pendingSpeechModel = id
                    sheet = "answer_speech_voice"
                }
            },
            onDismiss = { if (sheet == "answer_speech_model") { pendingSpeechModel = ""; sheet = null } },
        )
        "answer_speech_voice" -> AnswerSpeechVoiceSheet(
            config,
            pendingSpeechModel.ifBlank { config.answerSpeechModel },
            onPick = { name ->
                val modelId = pendingSpeechModel.ifBlank { config.answerSpeechModel }
                model.store.update { cur ->
                    if (!speechPairAllowed(cur, modelId, name)) cur
                    else cur.copy(
                        answerSpeechModel = modelId,
                        answerSpeechVoice = name,
                        answerSpeechMode = speechModeOf(modelId) ?: AnswerSpeechMode.SPEECH,
                    )
                }
                pendingSpeechModel = ""
            },
            onDismiss = { pendingSpeechModel = ""; sheet = null },
        )
        "answer_speech_reserve" -> ChoiceSheet(
            stringResource(Res.string.ai_answer_speech_reserve),
            listOf(Triple("", stringResource(Res.string.ai_answer_speech_none), null)) +
                listedSpeechModels.filter { it.mode == AnswerSpeechMode.SPEECH }.map { Triple(it.id, it.id, null) },
            config.answerSpeechReserveModel,
            onPick = { id ->
                if (id.isEmpty()) {
                    model.store.update { it.copy(answerSpeechReserveModel = "", answerSpeechReserveVoice = "") }
                    sheet = null
                } else {
                    pendingReserveModel = id
                    sheet = "answer_speech_reserve_voice"
                }
            },
            onDismiss = { if (sheet == "answer_speech_reserve") { pendingReserveModel = ""; sheet = null } },
        )
        "answer_speech_reserve_voice" -> AnswerSpeechVoiceSheet(
            config,
            pendingReserveModel.ifBlank { config.answerSpeechReserveModel },
            onPick = { name ->
                val modelId = pendingReserveModel
                model.store.update { cur ->
                    if (modelId.isBlank() || speechModeOf(modelId) == AnswerSpeechMode.REALTIME || !speechPairAllowed(cur, modelId, name)) cur
                    else cur.copy(answerSpeechReserveModel = modelId, answerSpeechReserveVoice = name)
                }
                pendingReserveModel = ""
            },
            onDismiss = { pendingReserveModel = ""; sheet = null },
        )
    }
}

@Composable
private fun speechProblemText(code: String): String = when (code) {
    "" -> ""
    SPEECH_NEED_PAIR -> stringResource(Res.string.ai_answer_speech_need_pair)
    SPEECH_NO_KEY -> stringResource(Res.string.ai_answer_speech_no_key)
    SPEECH_LIVE_LIMIT -> stringResource(Res.string.ai_answer_speech_live_limit)
    SPEECH_NEED_OPENAI -> stringResource(Res.string.ai_answer_speech_need_openai)
    else -> stringResource(Res.string.ai_answer_speech_failed)
}

private fun liveModelCheck(base: KeyCheck, provider: Provider): KeyCheck {
    val known = provider.knownLiveModels.map { ModelInfo(it, it, 0L) }
    return when (base) {
        is KeyCheck.Works -> {
            val seen = HashSet<String>()
            val merged = ArrayList<ModelInfo>()
            for (m in known) {
                seen += m.id.removePrefix("models/")
                merged += m
            }
            for (m in base.models.filter { isLiveModelId(it.id) }) {
                val clean = m.id.removePrefix("models/")
                if (seen.add(clean)) merged += ModelInfo(clean, clean, m.created)
            }
            if (merged.isEmpty()) KeyCheck.Works(base.models) else KeyCheck.Works(merged)
        }
        KeyCheck.None -> if (known.isNotEmpty()) KeyCheck.Works(known) else KeyCheck.None
        else -> base
    }
}

@Composable
private fun keyWords(check: KeyCheck): Pair<String?, String?> = when (check) {
    KeyCheck.None -> null to null
    KeyCheck.Checking -> stringResource(Res.string.ai_key_checking) to null
    is KeyCheck.Works -> pluralStringResource(Res.plurals.ai_key_works, check.models.size, check.models.size) to null
    is KeyCheck.Refused -> null to stringResource(Res.string.ai_key_refused, check.words)
    is KeyCheck.Failed -> null to stringResource(Res.string.ai_key_failed, check.words)
}

/** The words for [why] and the page or sheet that fixes it, with [provider]'s pages; [pickModel] opens the model list. */
@Composable
private fun fixFor(why: Refusal, provider: Provider, pickModel: () -> Unit): Fix {
    val phone = LocalAssistantPhone.current
    fun page(url: String): () -> Unit = { phone.browse(url) }

    @Composable
    fun link(words: StringResource, action: StringResource, url: String) =
        Fix(stringResource(words), stringResource(action).takeIf { url.isNotEmpty() }, page(url))
    return when (why) {
        Refusal.KEY -> link(Res.string.ai_refused_key, Res.string.ai_get_key, provider.keys)
        Refusal.CREDIT -> link(Res.string.ai_refused_credit, Res.string.ai_add_credit, provider.billing)
        Refusal.LIMIT -> if (provider == Provider.CHATGPT) {
            link(Res.string.ai_chatgpt_limit_text, Res.string.ai_chatgpt_manage, CHATGPT_USAGE)
        } else {
            link(Res.string.ai_refused_limit, Res.string.ai_see_limits, provider.limits)
        }
        Refusal.MODEL -> Fix(stringResource(Res.string.ai_refused_model), stringResource(Res.string.ai_pick_model), pickModel)
        Refusal.PLAN -> link(Res.string.ai_chatgpt_not_eligible, Res.string.ai_chatgpt_manage, CHATGPT_USAGE)
    }
}

@Composable
private fun providerName(p: Provider): String = when (p) {
    Provider.OPENAI_COMPATIBLE -> stringResource(Res.string.ai_provider_other)
    Provider.PHONE -> stringResource(Res.string.on_phone_title)
    else -> p.title
}

/** A line under a provider only where its name does not say how it is paid or reached. */
@Composable
private fun providerDetail(p: Provider): String? = when (p) {
    Provider.CHATGPT -> stringResource(Res.string.ai_provider_chatgpt_sub)
    Provider.MUSE -> stringResource(Res.string.ai_provider_muse_sub)
    Provider.OPENAI -> stringResource(Res.string.ai_provider_openai_sub)
    Provider.OPENAI_COMPATIBLE -> stringResource(Res.string.ai_openai_compatible)
    else -> null
}

/**
 * The ChatGPT account: Continue with ChatGPT while signed out, with how the sign-in goes; signed in, the account,
 * that answers use its plan, and a reached limit.
 */
@Composable
private fun ChatGptRow(
    account: String, signIn: ChatGptPlan.SignIn, limited: Boolean, notShared: Boolean, check: KeyCheck, onStart: () -> Unit, onOpen: () -> Unit,
) {
    val title = stringResource(Res.string.ai_chatgpt_account)
    if (account.isNotEmpty()) {
        val problem = keyWords(check).second
        ValueRow(
            title, account, onClick = onOpen,
            sub = stringResource(Res.string.ai_chatgpt_using).takeIf { !limited && !notShared && problem == null },
            problem = when {
                limited -> stringResource(Res.string.ai_chatgpt_limit)
                notShared -> stringResource(Res.string.ai_chatgpt_not_shared)
                else -> problem
            },
            busy = check == KeyCheck.Checking,
        )
        return
    }
    val failed = signIn as? ChatGptPlan.SignIn.Failed
    RowFrame(
        title, onClick = null, busy = signIn is ChatGptPlan.SignIn.Finishing,
        sub = if (signIn is ChatGptPlan.SignIn.Waiting) stringResource(Res.string.mcp_finish_in_browser) else null,
        problem = failed?.let {
            when (it.why) {
                ChatGptPlan.Why.DECLINED -> stringResource(Res.string.ai_chatgpt_declined)
                ChatGptPlan.Why.NOT_ELIGIBLE -> stringResource(Res.string.ai_chatgpt_not_eligible)
                ChatGptPlan.Why.EXPIRED -> stringResource(Res.string.ai_chatgpt_expired)
                ChatGptPlan.Why.OTHER -> stringResource(Res.string.ai_chatgpt_failed, it.words)
            }
        },
    ) {
        // Tapped again while the browser is out, it starts over: a closed tab is not a dead end.
        ActionPill(stringResource(Res.string.ai_chatgpt_continue), onStart, Modifier.padding(start = 12.dp), enabled = signIn !is ChatGptPlan.SignIn.Finishing)
    }
}

/** The person's Muse: its name once reached, else what is in the way, with the login where that is what it needs. */
@Composable
internal fun MuseRow(
    name: String, link: MuseAccount.Link, check: KeyCheck, needsLogin: Boolean, onConnect: () -> Unit, onLogin: () -> Unit,
) {
    val connecting = link is MuseAccount.Link.Connecting
    val failed = link as? MuseAccount.Link.Failed
    val problem = when {
        needsLogin -> stringResource(Res.string.ai_muse_login_ended)
        name.isNotEmpty() -> keyWords(check).second
        failed?.why == MuseAccount.Why.NO_MUSE -> stringResource(Res.string.ai_muse_none)
        failed?.why == MuseAccount.Why.REMOVED -> stringResource(Res.string.ai_muse_removed)
        failed != null -> stringResource(Res.string.ai_muse_failed, failed.words)
        else -> null
    }
    val action: Pair<String, () -> Unit>? = when {
        needsLogin -> stringResource(Res.string.onboard_login_button) to onLogin
        name.isEmpty() && !connecting -> stringResource(Res.string.glasses_connect) to onConnect
        else -> null
    }
    RowFrame(
        stringResource(Res.string.ai_muse_account), onClick = null, value = name.ifEmpty { null }, problem = problem,
        busy = connecting || check == KeyCheck.Checking,
    ) {
        action?.let { (label, run) -> ActionPill(label, run, Modifier.padding(start = 12.dp)) }
    }
}

/** "claude-sonnet-5-5" as "Sonnet 5.5"; anything else as it is. */
fun modelWords(id: String): String {
    if (!id.startsWith("claude-")) return id
    val parts = id.removePrefix("claude-").split('-')
    val name = parts.firstOrNull { it.any(Char::isLetter) }?.replaceFirstChar { it.uppercase() } ?: return id
    val version = parts.filter { p -> p.all(Char::isDigit) && p.length <= 2 }.joinToString(".")
    return if (version.isEmpty()) name else "$name $version"
}

/** The phone speaks a partner-language voice, and a glasses voice that runs session turns (sessionVoices). */
fun phoneSpeaksVoice(voice: String?, sessionVoices: Set<String>): Boolean =
    isPhoneVoice(voice) || (voice != null && voice in sessionVoices)

/** The provider's models, newest first, with the empty choice on top and a way to type an id it does not list. */
@Composable
private fun ModelSheet(title: String, check: KeyCheck, current: String, emptyLabel: String?, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var typing by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    if (typing) {
        TextSheet(title, current, onSave = { onPick(it.trim()) }, onDismiss = onDismiss, hint = "model-id")
        return
    }
    VisorSheet(onDismiss) {
        SheetTitle(title)
        val models = (check as? KeyCheck.Works)?.models.orEmpty()
        if (models.size > 10) SearchField(query, { query = it }, stringResource(Res.string.settings_filter), Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
        when (check) {
            KeyCheck.Checking -> Row(Modifier.padding(horizontal = SIDE, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Spinner()
                Text(stringResource(Res.string.ai_key_checking), style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 12.dp))
            }
            is KeyCheck.Refused -> Text(stringResource(Res.string.ai_key_refused, check.words), style = Visor.type.body, color = Visor.colors.signal, modifier = Modifier.padding(horizontal = SIDE, vertical = 8.dp))
            is KeyCheck.Failed -> Text(stringResource(Res.string.ai_key_failed, check.words), style = Visor.type.body, color = Visor.colors.signal, modifier = Modifier.padding(horizontal = SIDE, vertical = 8.dp))
            else -> Unit
        }
        val needle = query.trim().lowercase()
        val shown = models.filter { needle.isEmpty() || needle in it.id.lowercase() || needle in it.name.lowercase() }
        LazyColumn(Modifier.heightIn(max = 560.dp)) {
            if (emptyLabel != null && needle.isEmpty()) item { ModelRow(emptyLabel, null, current.isBlank()) { onPick(""); onDismiss() } }
            items(shown.size) { i ->
                val m = shown[i]
                ModelRow(m.name, m.id.takeIf { it != m.name }, m.id == current) { onPick(m.id); onDismiss() }
            }
            item { ModelRow(stringResource(Res.string.ai_other_model), null, false) { typing = true } }
        }
    }
}

@Composable
private fun AnswerSpeechVoiceSheet(config: AssistantConfig, modelId: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val title = stringResource(Res.string.ai_tts_voice)
    var voices by remember { mutableStateOf<List<String>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(modelId, config.ttsBaseUrl, config.ttsApiKey, config.ttsKeyUrl) {
        voices = null
        problem = null
        val mode = speechModeOf(modelId) ?: AnswerSpeechMode.SPEECH
        val model = SpeechModel(modelId, mode)
        try {
            val listed = com.macedonga.visor.core.assistant.speechVoices(config.speechConfig().copy(model = modelId, mode = mode), model).map { it.id }
            voices = listed
            if (listed.isEmpty()) problem = SPEECH_NEED_PAIR
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            problem = SPEECH_NEED_PAIR
            voices = emptyList()
        }
    }
    VisorSheet(onDismiss) {
        SheetTitle(title)
        val list = voices
        if (list == null) {
            Row(Modifier.padding(horizontal = SIDE, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Spinner()
                Text(stringResource(Res.string.ai_key_checking), style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 12.dp))
            }
            return@VisorSheet
        }
        if (problem != null || list.isEmpty()) {
            Text(stringResource(Res.string.ai_answer_speech_keep), style = Visor.type.body, color = Visor.colors.signal, modifier = Modifier.padding(horizontal = SIDE, vertical = 8.dp))
        } else {
            LazyColumn(Modifier.heightIn(max = 560.dp)) {
                items(list.size) { i -> ModelRow(list[i], null, list[i] == config.answerSpeechVoice) { onPick(list[i]); onDismiss() } }
            }
        }
    }
}

/** The speech service's own voices when it lists them, else a typed voice ID (#154). */
@Composable
private fun VoiceSheet(baseUrl: String, apiKey: String, ttsModel: String, current: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val title = stringResource(Res.string.ai_tts_voice)
    var voices by remember { mutableStateOf<List<String>?>(null) }
    var typing by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(baseUrl, apiKey, ttsModel) {
        voices = speechVoices(AssistantConfig(ttsBaseUrl = baseUrl, ttsApiKey = apiKey, ttsModel = ttsModel))
    }
    if (typing || voices?.isEmpty() == true) {
        TextSheet(title, current, onSave = { onPick(it.trim()) }, onDismiss = onDismiss, hint = "voice-id")
        return
    }
    VisorSheet(onDismiss) {
        SheetTitle(title)
        val list = voices
        if (list == null) {
            Row(Modifier.padding(horizontal = SIDE, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Spinner()
                Text(stringResource(Res.string.ai_key_checking), style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 12.dp))
            }
            return@VisorSheet
        }
        if (list.size > 10) SearchField(query, { query = it }, stringResource(Res.string.settings_filter), Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
        val needle = query.trim().lowercase()
        val shown = list.filter { needle.isEmpty() || needle in it.lowercase() }
        LazyColumn(Modifier.heightIn(max = 560.dp)) {
            if (needle.isEmpty()) item { ModelRow(stringResource(Res.string.ai_tts_voice_default), null, current.isBlank()) { onPick(""); onDismiss() } }
            items(shown.size) { i -> ModelRow(shown[i], null, shown[i] == current) { onPick(shown[i]); onDismiss() } }
            item { ModelRow(stringResource(Res.string.ai_other_voice), null, false) { typing = true } }
        }
    }
}

@Composable
private fun ModelRow(name: String, id: String?, on: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().semantics { selected = on }.clickable(onClick = onClick).padding(horizontal = SIDE, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = Visor.type.body, color = Visor.colors.textPrimary)
            if (id != null) KeyLine(id)
        }
        if (on) Icon(VisorIcons.Check, null, Modifier.padding(start = 12.dp).size(22.dp), tint = Color.White)
    }
}

/** A language's own name: "Русский (Россия)". */
private fun languageName(tag: String): String = ownLocaleName(tag)

@Composable
private fun AssistantPhase.words(): String? = when (this) {
    AssistantPhase.OFF -> null
    AssistantPhase.WAITING -> stringResource(Res.string.ai_phase_waiting)
    AssistantPhase.REGISTERING -> stringResource(Res.string.ai_phase_registering)
    AssistantPhase.LISTENING -> stringResource(Res.string.ai_phase_listening)
    AssistantPhase.THINKING -> stringResource(Res.string.ai_phase_thinking)
    AssistantPhase.SPEAKING -> stringResource(Res.string.ai_phase_speaking)
}
