package com.macedonga.visor.shared

import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import com.macedonga.visor.settings.NoticePill
import com.macedonga.visor.settings.PageNotice
import com.macedonga.visor.res.onboard_login_failed
import kotlinx.coroutines.flow.drop
import com.macedonga.visor.setup.LoginState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.macedonga.visor.AboutKey
import com.macedonga.visor.AccountsKey
import com.macedonga.visor.AdvancedKey
import com.macedonga.visor.AssistantSettingsKey
import com.macedonga.visor.BackupKey
import com.macedonga.visor.CaptionsKey
import com.macedonga.visor.ComputersKey
import com.macedonga.visor.ProgramsKey
import com.macedonga.visor.programs.DoorState
import com.macedonga.visor.programs.ProgramsPage
import com.macedonga.visor.ConversationFocusKey
import com.macedonga.visor.DeviceKey
import com.macedonga.visor.EventLogKey
import com.macedonga.visor.FlagsKey
import com.macedonga.visor.GesturesKey
import com.macedonga.visor.GlassesKey
import com.macedonga.visor.HearingCorrectionKey
import com.macedonga.visor.HearingTestKey
import com.macedonga.visor.HomeKey
import com.macedonga.visor.AgentKey
import com.macedonga.visor.AgentsKey
import com.macedonga.visor.OnPhoneKey
import com.macedonga.visor.IntegrationKey
import com.macedonga.visor.IntegrationsKey
import com.macedonga.visor.LanguageKey
import com.macedonga.visor.LiveKey
import com.macedonga.visor.LiveSessionKey
import com.macedonga.visor.LiveSettingsKey
import com.macedonga.visor.MediaKey
import com.macedonga.visor.MemoriesKey
import com.macedonga.visor.MetaAiKey
import com.macedonga.visor.MirrorKey
import com.macedonga.visor.PhoneAccessKey
import com.macedonga.visor.PlaceKey
import com.macedonga.visor.PrompterKey
import com.macedonga.visor.RequestLogKey
import com.macedonga.visor.SettingsGroupKey
import com.macedonga.visor.SettingsKey
import com.macedonga.visor.SwitchesKey
import com.macedonga.visor.TopicKey
import com.macedonga.visor.WakeWordKey
import com.macedonga.visor.WifiNetworksKey
import com.macedonga.visor.computers.ComputerDoor
import com.macedonga.visor.computers.ComputersPage
import com.macedonga.visor.computers.ComputersPageModel
import com.macedonga.visor.core.assistant.offline
import com.macedonga.visor.core.connection.isDisplayProduct
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.design.VisorTheme
import com.macedonga.visor.core.settings.Control
import com.macedonga.visor.core.settings.localeName
import com.macedonga.visor.device.DiagnosticsPage
import com.macedonga.visor.display.DisplayTool
import com.macedonga.visor.home.HomeHost
import com.macedonga.visor.home.HomeReturn
import com.macedonga.visor.home.HomeScreen
import com.macedonga.visor.log.EventLogPage
import com.macedonga.visor.log.RequestLogPage
import com.macedonga.visor.login.MetaLoginPage
import com.macedonga.visor.media.ImportAloneRows
import com.macedonga.visor.media.ImportSteps
import com.macedonga.visor.media.LiveScreen
import com.macedonga.visor.media.LiveSettingsScreen
import com.macedonga.visor.media.MirrorPage
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.adv_this_phone
import com.macedonga.visor.res.bug_report_asked_share
import com.macedonga.visor.res.demo_unavailable
import com.macedonga.visor.res.event_log_bug_report
import com.macedonga.visor.res.feature_cf
import com.macedonga.visor.res.feature_hc
import com.macedonga.visor.res.requests_title
import com.macedonga.visor.res.settings_diagnostics
import com.macedonga.visor.res.settings_event_log
import com.macedonga.visor.res.settings_flags
import com.macedonga.visor.settings.AiConsentAsk
import com.macedonga.visor.settings.AccountsPage
import com.macedonga.visor.settings.AdvancedPage
import com.macedonga.visor.settings.BackupPage
import com.macedonga.visor.settings.BandPart
import com.macedonga.visor.settings.CommonEditor
import com.macedonga.visor.settings.FlagsPage
import com.macedonga.visor.settings.GlassesPage
import com.macedonga.visor.settings.LocalBack
import com.macedonga.visor.settings.LocalHost
import com.macedonga.visor.settings.LocalSettingsDeck
import com.macedonga.visor.settings.NavRow
import com.macedonga.visor.settings.Rows
import com.macedonga.visor.settings.SettingsDeck
import com.macedonga.visor.settings.SettingsGroupPage
import com.macedonga.visor.settings.Topic
import com.macedonga.visor.settings.TopicPage
import com.macedonga.visor.settings.WifiNetworksPage
import com.macedonga.visor.settings.openSheets
import com.macedonga.visor.settings.rememberProduct
import com.macedonga.visor.settings.row
import com.macedonga.visor.setup.BandStep
import com.macedonga.visor.setup.OnboardingScreen
import com.macedonga.visor.setup.Page
import com.macedonga.visor.setup.PhoneSwitches
import com.macedonga.visor.setup.PhoneSwitchesPage
import com.macedonga.visor.setup.ProvisionStatus
import com.macedonga.visor.setup.SetupHost
import com.macedonga.visor.stage.LocalStage
import com.macedonga.visor.stage.MarkOverlay
import com.macedonga.visor.stage.SharedStage
import com.macedonga.visor.stage.rememberStageHolder
import com.macedonga.visor.ui.BackHandler
import com.macedonga.visor.ui.LocalBackTaker
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.rememberHaptics
import com.macedonga.visor.ui.stringResource
import com.macedonga.visor.update.AboutUpdates
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.StringResource

/** What the app's root asks of the phone it runs on: its words for dates, its own pages and sheets, its ways out. */
class PhoneHost(
    val version: String,
    /** The version with its build number, as About shows it. */
    val build: String,
    val debug: Boolean,
    val credits: List<Pair<String, String>>,
    val language: String,
    /** Opens where the phone picks the app's language; null where the app does not offer it. */
    val onLanguage: (() -> Unit)?,
    val openSettings: () -> Unit,
    val openLink: (String) -> Unit,
    val copy: (String) -> Unit,
    val paste: () -> String?,
    val share: (String) -> Unit,
    val shareFile: (String) -> Unit,
    val dateWords: (Long) -> String,
    val dateTimeWords: (Long) -> String,
    /** When a moment was, as the home says it: "Yesterday, 18:42". */
    val momentDay: (at: Long, now: Long) -> String,
    /** Today as a file's name gives it, 2026-12-22. */
    val today: () -> String,
    /** The phone's locale, as a setting takes it, and every locale it knows, its own first and called [thisPhone]. */
    val locale: String,
    val localeOptions: (thisPhone: String) -> List<Control.Option>,
    val keysWarning: StringResource,
    val homeHost: @Composable (shelf: (@Composable (Modifier, Boolean) -> Unit)?) -> HomeHost = { HomeHost(shelf = it) },
    val computers: @Composable (ComputerDoor) -> Unit = {},
    val phoneAccess: (@Composable (Phone) -> Unit)? = null,
    val livePicture: @Composable (PhoneLive) -> LivePicture? = { null },
    /** Keeps the screen on while [on]. */
    val keepAwake: @Composable (on: Boolean) -> Unit = {},
    /** Takes the phone's own bars off the screen while [on]. */
    val hideBars: @Composable (on: Boolean) -> Unit = {},
    val loginSheet: @Composable (page: String, redirect: String, onCode: (String?) -> Unit) -> Unit = { _, _, _ -> },
    /** Computers' codes the phone opened as links, and places a tapped notice asks for. */
    val links: MutableStateFlow<String?> = MutableStateFlow(null),
    val opens: MutableStateFlow<String?> = MutableStateFlow(null),
    /** Runs as the switches for calls and texts show. */
    val onSwitches: (Phone) -> Unit = {},
    val backTaker: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit,
    /** What the phone draws over every screen for its way back. */
    val backEdge: @Composable () -> Unit = {},
)

/** A setup asked for: from the welcome, from the login to change owner, or only to say which glasses a known pair is. */
private data class SetupAsk(val welcome: Boolean = false, val login: Boolean = false, val known: String? = null)

/** The place a tapped notice names for the accounts. */
internal const val PLACE_ACCOUNTS = "accounts"
internal const val PLACE_REMINDERS = "reminders"
internal const val PLACE_META_AI = "metaai"

/** The places this phone shows; a row that leads anywhere else is not drawn. */
private fun Phone.has(key: PlaceKey, host: PhoneHost): Boolean = when (key) {
    FlagsKey -> flags != null
    is BackupKey -> backup != null
    LiveKey, LiveSettingsKey -> live != null
    MirrorKey -> mirror != null
    ComputersKey -> computers != null
    ProgramsKey -> programs != null && !isDemo
    // The demo asks nothing of the phone and opens none of its Settings.
    PhoneAccessKey -> host.phoneAccess != null && !isDemo
    SwitchesKey -> !isDemo
    else -> if (isAssistantPlace(key)) assistant != null else onThisPhone(key)
}

private val Phone.isDemo: Boolean get() = (this as? FakePhone)?.demo == true

private fun onThisPhone(key: PlaceKey): Boolean = key is TopicKey || key is SettingsGroupKey || toolOf(key) != null || key in setOf(
    HomeKey, MediaKey, SettingsKey, GlassesKey, AdvancedKey, DeviceKey, EventLogKey, RequestLogKey, AboutKey, AccountsKey, WifiNetworksKey,
)

/** The feature page a place is, where it is one. */
private fun toolOf(key: PlaceKey): PhoneTool? = when (key) {
    PrompterKey -> PhoneTool.PROMPTER
    CaptionsKey -> PhoneTool.CAPTIONS
    GesturesKey -> PhoneTool.GESTURES
    ConversationFocusKey -> PhoneTool.FOCUS
    HearingCorrectionKey -> PhoneTool.CORRECTION
    HearingTestKey -> PhoneTool.HEARING_TEST
    LanguageKey -> PhoneTool.LANGUAGE
    else -> null
}

private fun placeOf(tool: PhoneTool): PlaceKey = when (tool) {
    PhoneTool.PROMPTER -> PrompterKey
    PhoneTool.CAPTIONS -> CaptionsKey
    PhoneTool.GESTURES -> GesturesKey
    PhoneTool.FOCUS -> ConversationFocusKey
    PhoneTool.CORRECTION -> HearingCorrectionKey
    PhoneTool.HEARING_TEST -> HearingTestKey
    PhoneTool.LANGUAGE -> LanguageKey
}

/** The places a made-up phone's scene opens, over the home. */
private fun sceneOf(scene: String?): List<PlaceKey> = when (scene) {
    "settings" -> listOf(SettingsKey)
    "topic" -> listOf(SettingsKey, TopicKey(Topic.CAMERA.name))
    "band", "bandpair" -> listOf(SettingsKey, TopicKey(Topic.BAND.name))
    "gallery", "viewer", "editor" -> listOf(MediaKey)
    "live" -> listOf(LiveKey)
    "livesettings" -> listOf(LiveKey, LiveSettingsKey)
    "glasses" -> listOf(SettingsKey, GlassesKey)
    "switches" -> listOf(SettingsKey, SwitchesKey)
    "log" -> listOf(SettingsKey, AdvancedKey, EventLogKey)
    "requests" -> listOf(SettingsKey, AdvancedKey, RequestLogKey)
    "advanced" -> listOf(SettingsKey, AdvancedKey)
    "about", "update" -> listOf(SettingsKey, AboutKey)
    "accounts" -> listOf(SettingsKey, AccountsKey)
    "wifi" -> listOf(SettingsKey, WifiNetworksKey)
    "access" -> listOf(SettingsKey, PhoneAccessKey)
    "flags" -> listOf(SettingsKey, AdvancedKey, FlagsKey)
    "backup" -> listOf(SettingsKey, BackupKey())
    "hearing-topic" -> listOf(SettingsKey, TopicKey(Topic.HEARING.name))
    "meta-ai" -> listOf(MetaAiKey)
    "memories" -> listOf(MetaAiKey, MemoriesKey)
    "live-session" -> listOf(MetaAiKey, LiveSessionKey("live"))
    "assistant" -> listOf(SettingsKey, AssistantSettingsKey)
    "integrations" -> listOf(SettingsKey, AssistantSettingsKey, IntegrationsKey)
    "integration" -> listOf(SettingsKey, AssistantSettingsKey, IntegrationsKey, IntegrationKey("home"))
    "agents" -> listOf(SettingsKey, AssistantSettingsKey, AgentsKey)
    "on-phone" -> listOf(SettingsKey, AssistantSettingsKey, OnPhoneKey)
    "agent" -> listOf(SettingsKey, AssistantSettingsKey, AgentsKey, AgentKey("claw"))
    "wake-word" -> listOf(SettingsKey, AssistantSettingsKey, WakeWordKey)
    "mirror" -> listOf(MirrorKey)
    "computers" -> listOf(SettingsKey, ComputersKey)
    "programs" -> listOf(SettingsKey, ProgramsKey)
    else -> listOfNotNull(PhoneTool.ofScene(scene)?.let(::placeOf))
}

/**
 * The app over [phone]: the screens the two phones share, with what only [host] can do. [mark] plays the mark first;
 * [onDemo] offers the welcome's way into the demo.
 */
@Composable
fun PhoneApp(phone: Phone, host: PhoneHost, mark: Boolean = true, onDemo: (() -> Unit)? = null) {
    VisorTheme {
        val first = remember { phone.pairs.value.isEmpty() }
        val fake = phone as? FakePhone
        // A made-up phone reaches no model, made-up servers and all.
        if (fake != null) DisposableEffect(Unit) {
            offline = true
            onDispose { offline = false }
        }
        val stage = rememberStageHolder(markAtLaunch = mark)
        val haptics = rememberHaptics()
        LaunchedEffect(stage) { if (stage.intro.showing) stage.intro.play { haptics.tick(0.4f) } }
        val scope = rememberCoroutineScope()
        val home = remember { PhoneHome(phone, scope, host.momentDay) }
        val pair = remember { PhoneGlasses(phone, home, scope) }
        val returning = remember { HomeReturn() }
        val has = { key: PlaceKey -> phone.has(key, host) }
        // Meta's login page, asked for outside a setup.
        var loginPage by remember { mutableStateOf(fake?.takeIf { it.scene == "login" }?.beginLogin()) }
        // No pair yet opens on the welcome; a pair whose key came from another phone asks which glasses it is.
        var setup by remember {
            val unlinked = phone.pairs.value.takeIf { all -> all.none { it.linked } }?.firstOrNull()?.serial
            mutableStateOf(if (first) SetupAsk(welcome = true) else unlinked?.let { SetupAsk(known = it) } ?: SetupAsk().takeIf { fake?.scene == "bandstep" })
        }
        // Keys back from a backup of another phone: which glasses they are is asked as at launch.
        phone.backup?.let { backup ->
            LaunchedEffect(backup) {
                backup.restored.collect { result ->
                    if ((result?.getOrNull()?.identitiesRestored ?: 0) > 0) phone.pairs.value.firstOrNull { !it.linked }?.let { setup = SetupAsk(known = it.serial) }
                }
            }
        }
        // A bug report the person asked for goes to the share sheet, which saves it to Files too.
        phone.bugReports?.let { reports -> LaunchedEffect(reports) { reports.arrived.collect(host.shareFile) } }
        // Before the assistant sends a service anything, the person says it may; a made-up phone sends nothing.
        if (fake == null) phone.assistant?.let { AiConsentAsk(it.store) }
        // The back stack: the home, and what was opened from it, newest last.
        val places = remember { mutableStateListOf<PlaceKey>(HomeKey).apply { addAll(sceneOf(fake?.scene)) } }
        val open: (PlaceKey) -> Unit = { if (has(it) && places.lastOrNull() != it) places += it }
        val back: () -> Unit = { if (places.size > 1) places.removeAt(places.lastIndex) }
        // A computer's code opened as a link: the Computers page asks whether to link it.
        phone.computers?.let { door ->
            LaunchedEffect(door) {
                host.links.filterNotNull().collect { url ->
                    host.links.value = null
                    // Over the settings, where its row is.
                    if (door.read(url) && places.last() != ComputersKey) {
                        if (places.last() != SettingsKey) open(SettingsKey)
                        open(ComputersKey)
                    }
                }
            }
        }
        // A tapped notice opens its place over whatever is showing.
        LaunchedEffect(Unit) {
            host.opens.collect { asked ->
                if (asked == null) return@collect
                host.opens.value = null
                if (asked == PLACE_ACCOUNTS) open(AccountsKey)
                if (asked == PLACE_REMINDERS) open(MemoriesKey)
                if (asked == PLACE_META_AI) open(MetaAiKey)
            }
        }
        val thisPhone = stringResource(Res.string.adv_this_phone, localeName(host.locale))
        val deck = remember(thisPhone) {
            SettingsDeck(
                glasses = phone.glasses, settings = phone.settings, seen = home.seen,
                // What an Android phone carries to the glasses itself, and the rows that pick among its apps and numbers.
                unshown = { it.key in ANDROID_CARRIED || it.control is Control.App || it.control is Control.PhoneList },
                editor = { spec, value, enabled, write -> CommonEditor(spec, phone.settings, value, enabled, write) },
                phoneOptions = { if (it == Control.Locale) remember { host.localeOptions(thisPhone) } else emptyList() },
                recordingLength = phone.recordingLength,
            )
        }
        CompositionLocalProvider(
            LocalStage provides stage, LocalBack provides back,
            LocalBackTaker provides host.backTaker,
            LocalSettingsDeck provides deck,
        ) {
            Box(Modifier.fillMaxSize().background(Visor.colors.canvas)) {
                val ask = setup
                val place = places.last()
                SideEffect { phone.media?.alone?.welcome = ask == null && (place == HomeKey || place == MediaKey) }
                // The pair shows under the same screens on both phones.
                SharedStage(stage, shown = ask != null || place == HomeKey || place == SettingsKey || place == HearingTestKey || place == LiveKey || place == WakeWordKey)
                if (ask != null) {
                    // A new ask is a new setup: keys restored from another phone turn the welcome into which glasses they are.
                    key(ask) { Setup(phone, host, ask, onDemo.takeIf { ask.welcome }) { setup = null } }
                } else {
                    BackHandler(places.size > 1, back)
                    Place(place, phone, host, has, home, pair, returning, deck, open, onSetUp = { setup = it }, onLogin = { loginPage = phone.beginLogin() })
                }
                loginPage?.let { page ->
                    host.loginSheet(page, phone.loginRedirect) { code ->
                        loginPage = null
                        if (code != null) phone.finishLogin(code)
                    }
                }
                // Outside a setup no page of its own says that the login failed.
                val loginFailed = stringResource(Res.string.onboard_login_failed)
                val notice = remember { PageNotice() }
                LaunchedEffect(loginFailed) {
                    phone.loginEnd.drop(1).collect { if ((it == LoginState.FAILED || it == LoginState.REFUSED) && setup == null) notice.show(loginFailed) }
                }
                NoticePill(notice, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 20.dp))
                // What an import asks of the person, over whatever is open.
                phone.media?.let { media -> ImportSteps(media, onCopy = host.copy) }
                fake?.takeIf { it.scene == "login-steps" }?.let { MetaLoginPage(it.loginSteps) }
                // The keyboard shows what is under it: under a sheet, the sheet's colour, not the screen it covers.
                if (openSheets.intValue > 0) {
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsBottomHeight(WindowInsets.ime).background(Visor.colors.surface))
                }
                MarkOverlay(stage)
                host.backEdge()
            }
        }
    }
}

/** One place's screen, over what this phone answers for it. */
@Composable
private fun Place(
    place: PlaceKey,
    phone: Phone,
    host: PhoneHost,
    has: (PlaceKey) -> Boolean,
    home: PhoneHome,
    pair: PhoneGlasses,
    returning: HomeReturn,
    deck: SettingsDeck,
    open: (PlaceKey) -> Unit,
    onSetUp: (SetupAsk) -> Unit,
    onLogin: () -> Unit,
) {
    val tool = toolOf(place)
    // The demo's glasses are made up: no setup, no owner to change, no login.
    val real = !phone.isDemo
    when {
        tool != null -> ToolPage(
            tool, phone.tools,
            open = { open(placeOf(it)) }, onBand = { open(TopicKey(Topic.BAND.name)) },
            paste = host.paste, share = host.share,
        )
        place == HomeKey -> HomeScreen(
            returning, home,
            host.homeHost { modifier, display ->
                PhoneShelf(phone.tools, display = display, onOpen = { t ->
                    when (t) {
                        DisplayTool.TELEPROMPTER -> open(PrompterKey)
                        DisplayTool.CAPTIONS -> open(CaptionsKey)
                        DisplayTool.GESTURES -> open(GesturesKey)
                        DisplayTool.MIRROR -> open(MirrorKey)
                    }
                }, modifier)
            },
            onSetUp = if (real) ({ onSetUp(SetupAsk()) }) else null,
            onChangeOwner = { if (real) onSetUp(SetupAsk(login = true)) },
            onMedia = { open(MediaKey) }, onLive = phone.live?.let { { open(LiveKey) } }, onMetaAi = if (phone.assistant != null) ({ open(MetaAiKey) }) else null,
            onSettings = { open(SettingsKey) },
        )
        place == SettingsKey -> PhoneSettings(
            version = host.version,
            language = host.language, onLanguage = host.onLanguage.takeIf { real },
            open = open, has = has,
            onChangeOwner = { if (real) onSetUp(SetupAsk(login = true)) },
            newer = phone.updates.newer.collectAsState().value?.version,
            alone = phone.media?.alone, backup = phone.backup, programs = phone.programs, dateWords = host.dateWords,
        )
        place == ComputersKey -> phone.computers?.let { if (real) host.computers(it) else DemoComputers(it) }
        place == ProgramsKey -> phone.programs?.let { programs ->
            val door by programs.door.collectAsState()
            val clients by programs.clients.all.collectAsState()
            // A phone that locks pauses Visor, and the door with it.
            host.keepAwake(door == DoorState.OPEN && clients.isNotEmpty())
            ProgramsPage(programs, { text, _ -> host.copy(text) }, host.share, host.openLink)
        }
        place == GlassesKey -> GlassesPage(
            pair,
            onLogin = onLogin.takeIf { real },
            onChangeOwner = if (real) ({ onSetUp(SetupAsk(login = true)) }) else null,
            onSetUp = if (real) ({ onSetUp(SetupAsk()) }) else null,
            onPhoneSettings = host.openSettings,
        )
        place == SwitchesKey -> {
            LaunchedEffect(Unit) { host.onSwitches(phone) }
            PhoneSwitchesPage(if (isDisplayProduct(rememberProduct(deck))) PhoneSwitches.WITH_NOTIFICATIONS else PhoneSwitches.TEXTS_AND_CONTACTS, host.openSettings)
        }
        place is TopicKey -> {
            val topic = Topic.valueOf(place.name)
            val product = rememberProduct(deck)
            TopicPage(topic) {
                if (topic == Topic.BAND) item(key = "visor") { BandPart(phone.band) }
                if (topic == Topic.PHOTOS) phone.media?.alone?.let { alone -> item(key = "visor") { ImportAloneRows(alone) } }
                // Hearing is its two pages, as Android's features list them.
                if (topic == Topic.HEARING && !isDisplayProduct(product)) item(key = "hearing") {
                    Rows(
                        { NavRow(VisorIcons.Ear, stringResource(Res.string.feature_cf), null, onClick = { open(ConversationFocusKey) }, onCard = true) },
                        if (product !in ONE_CHANNEL_HEARING) row { NavRow(VisorIcons.HearingAid, stringResource(Res.string.feature_hc), null, onClick = { open(HearingCorrectionKey) }, onCard = true) } else null,
                    )
                }
            }
        }
        place == AdvancedKey -> AdvancedPage(onGroup = { open(SettingsGroupKey(it)) }) {
            Rows(
                if (phone.flags != null) row { NavRow(VisorIcons.Flag, stringResource(Res.string.settings_flags), null, onClick = { open(FlagsKey) }, onCard = true) } else null,
                { NavRow(VisorIcons.Pulse, stringResource(Res.string.settings_diagnostics), null, onClick = { open(DeviceKey) }, onCard = true) },
                { NavRow(VisorIcons.Lines, stringResource(Res.string.settings_event_log), null, onClick = { open(EventLogKey) }, onCard = true) },
                { NavRow(VisorIcons.Globe, stringResource(Res.string.requests_title), null, onClick = { open(RequestLogKey) }, onCard = true) },
                phone.bugReports?.let { reports -> row { BugReportRow(reports) } },
            )
        }
        place is SettingsGroupKey -> SettingsGroupPage(place.group)
        place == DeviceKey -> DiagnosticsPage()
        place == AboutKey -> AboutUpdates(phone.updates, version = host.build, debug = host.debug, credits = host.credits, onLink = host.openLink)
        place == EventLogKey -> EventLogPage(phone.log, onSave = null, onShare = { host.share(phone.log.text()) })
        place == RequestLogKey -> RequestLogPage(phone.requests, host.copy)
        place == AccountsKey -> AccountsPage(phone.accounts)
        place == WifiNetworksKey -> WifiNetworksPage(phone.wifiNetworks)
        place == PhoneAccessKey -> host.phoneAccess?.invoke(phone)
        place == FlagsKey -> phone.flags?.let { FlagsPage(it, host.dateTimeWords) }
        place is BackupKey -> phone.backup?.let { BackupPage(it, host.today, host.dateWords, onboarding = place.onboarding, keys = host.keysWarning, pairHint = false) }
        place == MediaKey -> {
            // A made-up phone's scene may open the gallery on its newest capture, or that capture in the editor.
            val scene = (phone as? FakePhone)?.scene
            PhoneGallery(phone.library, newest = scene == "viewer", edit = scene == "editor")
        }
        isAssistantPlace(place) -> phone.assistant?.let { AssistantPlace(place, it, { if (real) onLogin() }, open) }
        place == LiveKey -> phone.live?.let { live ->
            val back = LocalBack.current
            LivePlace(live, host, controls = (phone as? FakePhone)?.scene == "live", onSettings = { open(LiveSettingsKey) }, onOpen = { open(MediaKey) }) { streamed ->
                if (streamed) returning.fromLive = true
                back()
            }
        }
        place == LiveSettingsKey -> phone.live?.let { LiveSettingsScreen(it) }
        place == MirrorKey -> phone.mirror?.let { MirrorPage(it) }
    }
}

/** The Live: the shared screen, with the screen kept awake while a picture shows. */
@Composable
private fun LivePlace(live: PhoneLive, host: PhoneHost, controls: Boolean, onSettings: () -> Unit, onOpen: () -> Unit, onClose: (streamed: Boolean) -> Unit) {
    val picture = (live as? FakeLive)?.picture ?: host.livePicture(live) ?: return
    LiveScreen(
        live,
        LiveHost(
            video = picture,
            // The phone asks for the local network itself, the first time the app reaches the glasses on one.
            allowed = true, check = { true }, ask = {}, onAllow = host.openSettings,
            wifiOn = { true }, onWifi = host.openSettings,
            pip = false,
            window = { on, _ -> host.keepAwake(on) },
            full = { host.hideBars(it) },
        ),
        onClose, onSettings, onOpen = onOpen, controls = controls,
    )
}

/** The demo's computers, made up: linking one more needs the real app. */
@Composable
private fun DemoComputers(door: ComputerDoor) {
    val scope = rememberCoroutineScope()
    val page = remember(door) { ComputersPageModel(door, scope) }
    ComputersPage(page, onLink = { page.say(Res.string.demo_unavailable) }, onAccept = page::accept)
}

// The pairs with one channel of hearing, which have no hearing correction, as Android's features say.
private val ONE_CHANNEL_HEARING = setOf(258, 265, 266)

@Composable
private fun Setup(phone: Phone, host: PhoneHost, ask: SetupAsk, onDemo: (() -> Unit)?, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val model = remember { PhoneSetup(phone, scope) }
    model.onLinked = onClose
    var restoring by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    OnboardingScreen(
        model,
        // Meta's page opens when the model has its address; the phone asks for Bluetooth by itself.
        SetupHost(
            onLogin = {}, metaAiStore = "https://apps.apple.com/app/id1558240027", onRestore = phone.backup?.let { { restoring = true } }, onEventLog = { reading = true }, onPhoneSettings = host.openSettings,
            bandPage = { modifier, done ->
                val status by model.status.collectAsState()
                val target = (status as? ProvisionStatus.Done)?.target
                BandStep(phone.band, finish = { model.resetBand(); model.resetProvision(); target?.let(done) }, modifier)
            },
            onDemo = onDemo,
        ),
        welcome = ask.welcome, login = ask.login,
        onDone = { onClose() }, onLeave = onClose,
    )
    // The setup's last page is the switches for calls and texts.
    LaunchedEffect(model.page) { if (model.page == Page.SWITCHES) host.onSwitches(phone) }
    LaunchedEffect(Unit) {
        ask.known?.let(model::linkKnown)
        // The made-up phone opens on the page its scene is about.
        when ((phone as? FakePhone)?.scene) {
            "nearby" -> model.go(Page.PAIRING)
            "bandstep" -> model.go(Page.BAND)
            "owning" -> {
                model.go(Page.PAIRING)
                model.choose(model.heard.first { it.isNotEmpty() }.first())
            }
        }
    }
    model.loginPage?.let { page ->
        host.loginSheet(page, phone.loginRedirect) { code ->
            model.loginPage = null
            if (code != null) phone.finishLogin(code)
        }
    }
    // The log of a login that failed, before there are Settings to open it from.
    if (reading) {
        val close = { reading = false }
        BackHandler(true, close)
        CompositionLocalProvider(LocalBack provides close) {
            Box(Modifier.fillMaxSize().background(Visor.colors.canvas)) {
                EventLogPage(phone.log, onSave = null, onShare = { host.share(phone.log.text()) })
            }
        }
    }
    // A backup restores on its own page over the welcome. Keys from another phone then ask which glasses they are
    // (PhoneApp); keys this phone has met reconnect, and Continue goes home.
    val backup = phone.backup
    if (restoring && backup != null) {
        val close = { restoring = false }
        BackHandler(true, close)
        CompositionLocalProvider(LocalBack provides close) {
            Box(Modifier.fillMaxSize().background(Visor.colors.canvas)) {
                BackupPage(backup, host.today, host.dateWords, onboarding = true, onContinue = onClose, keys = host.keysWarning, pairHint = false)
            }
        }
    }
}

/** Asks the glasses for a bug report, as Android's row does; the share sheet opens when it has come. */
@Composable
private fun BugReportRow(reports: BugReports) {
    val host = LocalHost.current
    val asked = stringResource(Res.string.bug_report_asked_share)
    NavRow(
        VisorIcons.Download, stringResource(Res.string.event_log_bug_report), null,
        onClick = {
            reports.request()
            host.notice.show(asked)
        },
        onCard = true, enabled = host.ready, chevron = false,
    )
}
