package com.macedonga.visor.setup

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.R
import com.macedonga.visor.band.BandLink
import com.macedonga.visor.band.BandPair
import com.macedonga.visor.connection.GlassesService
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesTarget
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.identity.IdentityStore
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.login.MetaLogin
import com.macedonga.visor.settings.Need
import com.macedonga.visor.settings.openAppPage
import com.macedonga.visor.settings.openListenerPage
import com.macedonga.visor.shared.BandModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the setup asks of the phone, in order. Nearby Wi-Fi goes with nearby devices: Android asks for both at once. */
private val ASKED = listOf(Need.NEARBY, Need.NOTIFY, Need.LISTENER, Need.CONTACTS, Need.MIC, Need.LOCATION, Need.LOCATION_ALWAYS)

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val metaLogin: MetaLogin,
    private val provisioner: Provisioner,
    private val nearby: NearbyGlasses,
    private val store: IdentityStore,
    private val connection: GlassesConnection,
    val bandPair: BandPair,
    val bandLink: BandLink,
    val bandModel: BandModel,
    private val log: EventLog,
) : ViewModel(), SetupModel {
    override var page by mutableStateOf(Page.WELCOME)
        private set
    private val history = mutableListOf<Page>()

    /** Needs already asked for once on the access page: the walk moves past them, granted or not. */
    override var asked by mutableStateOf(emptySet<String>())
    override val heard = MutableStateFlow<List<NearbyPair>>(emptyList())
    override var bonded by mutableStateOf(emptyList<NearbyPair>())
        private set
    override var setUpHere by mutableStateOf(emptySet<String>())
        private set
    override var bluetoothOff by mutableStateOf(false)
        private set
    override var chosen by mutableStateOf<NearbyPair?>(null)
        private set
    override var bonding by mutableStateOf(false)
        private set
    private var bondJob: Job? = null
    private var bondWhy by mutableStateOf<BondFailed.Why?>(null)
    override val bondFailure: BondProblem?
        get() = when (bondWhy) {
            BondFailed.Why.REFUSED -> BondProblem.REFUSED
            BondFailed.Why.NO_ANSWER -> BondProblem.NO_ANSWER
            BondFailed.Why.BLUETOOTH_OFF -> BondProblem.BLUETOOTH_OFF
            null -> null
        }

    override val login: StateFlow<LoginState> = metaLogin.status.map(::loginState).stateIn(viewModelScope, SharingStarted.Eagerly, loginState(metaLogin.status.value))
    override fun beginLogin() {
        metaLogin.begin()
    }

    override fun logOut() {
        metaLogin.logOut()
    }

    override val status: StateFlow<ProvisionStatus> =
        provisioner.status.map(::provisionStatus).stateIn(viewModelScope, SharingStarted.Eagerly, provisionStatus(provisioner.status.value))
    override fun resetProvision() = provisioner.reset()
    override val band: StateFlow<BandPhase> = bandPair.status.map(::bandPhase).stateIn(viewModelScope, SharingStarted.Eagerly, bandPhase(bandPair.status.value))
    override fun resetBand() = bandPair.reset()
    /** Meta's login page was opened from here: once logged in, the setup goes on by itself. */
    override var loginOpened by mutableStateOf(false)
    private var watching: Job? = null
    private var firstRun = false
    // Setting a known pair up again: it is taken as soon as it is found, bonded or heard, with nothing to pick.
    private var wanted: String? = null

    /** True once [begin] has run on this model. */
    override var begun = false
        private set

    /** A fresh setup: from the welcome on the first run, otherwise from the first page with something to do. */
    override fun begin(welcome: Boolean, changeOwner: Boolean, address: String?) {
        begun = true
        wanted = address
        history.clear()
        asked = emptySet()
        loginOpened = false
        chosen = null
        bondWhy = null
        provisioner.reset()
        metaLogin.refresh()
        firstRun = welcome
        page = when {
            welcome -> Page.WELCOME
            // Changing owner starts at the login, whoever is logged in now.
            changeOwner -> Page.LOGIN
            else -> after(Page.WELCOME)
        }
    }

    override fun next() = go(after(page))

    override fun go(to: Page) {
        if (to == page) return
        // A known pair this phone is bonded to needs no pairing page: straight to linking it.
        val known = if (to == Page.PAIRING && chosen == null) wanted?.let { a ->
            nearby.bonded().firstOrNull { it.address.equals(a, ignoreCase = true) }
        } else null
        history += page
        if (known != null) {
            history += Page.PAIRING
            chosen = known
            page = Page.LINKING
            link()
            return
        }
        page = to
    }

    /** One page back; false when there is none, and the setup should close. */
    override fun back(): Boolean {
        page = history.removeLastOrNull() ?: return false
        return true
    }

    private fun after(from: Page): Page = when {
        from == Page.WELCOME -> if (firstRun || !Need.NEARBY.granted(context)) Page.ACCESS else after(Page.ACCESS)
        from == Page.ACCESS && metaLogin.status.value != MetaLogin.Status.LoggedIn -> Page.LOGIN
        from.ordinal < Page.PAIRING.ordinal -> Page.PAIRING
        else -> Page.LINKING
    }

    /** Listens for glasses while the pairing page is up. */
    override fun watch() {
        watching?.cancel()
        watching = viewModelScope.launch {
            bonded = withContext(Dispatchers.IO) { nearby.bonded() }
            setUpHere = withContext(Dispatchers.IO) { runCatching { store.all().map { it.glassesAddress.uppercase() }.toSet() }.getOrDefault(emptySet()) }
            takeWanted(bonded)
            var lastError: String? = null
            while (true) {
                if (!nearby.enabled) {
                    bluetoothOff = true
                    heard.value = emptyList()
                    delay(1_500)
                    continue
                }
                if (bluetoothOff) bonded = withContext(Dispatchers.IO) { nearby.bonded() }
                bluetoothOff = false
                try {
                    nearby.scan().collect { found ->
                        heard.value = found
                        takeWanted(found)
                    }
                } catch (stop: CancellationException) {
                    throw stop
                } catch (failed: Exception) {
                    if (failed.message != lastError) {
                        lastError = failed.message
                        log.add("Setup: scan failed: ${failed.message}")
                    }
                    if (nearby.enabled) delay(3_000)
                }
            }
        }
    }

    private fun takeWanted(found: List<NearbyPair>) {
        val known = wanted?.let { a -> found.firstOrNull { it.address.equals(a, ignoreCase = true) } } ?: return
        if (chosen == null && page == Page.PAIRING) choose(known)
    }

    override fun stopWatching() {
        watching?.cancel()
        watching = null
    }

    override fun choose(pair: NearbyPair) {
        chosen = pair
        go(Page.LINKING)
        link()
    }

    /** The pair is owned by another account: log out and back to the login, with back going to the pairing page. */
    override fun otherAccount() {
        provisioner.reset()
        metaLogin.logOut()
        chosen = null
        page = Page.LOGIN
    }

    /** The pair just set up, connected at once so a Display can be told apart and its band paired. */
    override fun connect(target: GlassesTarget) {
        GlassesService.start(context, target)
    }

    /** True for a Display, false for other glasses, null until the session with [serial] is up. */
    override fun display(serial: String): Flow<Boolean?> = connection.state.map { s ->
        val build = s.info?.build
        if (s.target?.serial == serial && s.link == LinkState.READY && build != null) isDisplayBuild(build) else null
    }.distinctUntilChanged()

    override fun toBand() {
        bandPair.reset()
        go(Page.BAND)
    }

    /** Bond the chosen pair if it is not, then make this phone its owner. */
    override fun link() {
        val pair = chosen ?: return
        bondWhy = null
        provisioner.reset()
        bondJob = viewModelScope.launch {
            bonding = true
            val address = try {
                nearby.bond(pair.address, newLink = true)
            } catch (failed: BondFailed) {
                bondWhy = failed.why
                return@launch
            } finally {
                bonding = false
            }
            provisioner.start(address)
        }
    }

    /** Gives up a bond still waiting on the glasses. */
    override fun stopBond() {
        if (!bonding) return
        bondJob?.cancel()
        chosen?.let { nearby.cancelBond(it.address) }
    }
}

private fun loginState(status: MetaLogin.Status): LoginState = when (status) {
    MetaLogin.Status.LoggedOut -> LoginState.LOGGED_OUT
    MetaLogin.Status.Working -> LoginState.WORKING
    MetaLogin.Status.LoggedIn -> LoginState.LOGGED_IN
    MetaLogin.Status.Failed -> LoginState.FAILED
    MetaLogin.Status.Refused -> LoginState.REFUSED
}

private fun provisionStatus(status: Provisioner.Status): ProvisionStatus = when (status) {
    Provisioner.Status.Idle -> ProvisionStatus.Idle
    is Provisioner.Status.Running -> ProvisionStatus.Running(status.reached)
    is Provisioner.Status.Done -> ProvisionStatus.Done(status.target)
    is Provisioner.Status.Failed -> ProvisionStatus.Failed(status.reached, status.wrongOwner)
}

private fun bandPhase(status: BandPair.Status): BandPhase = when (status) {
    BandPair.Status.Idle -> BandPhase.IDLE
    is BandPair.Status.Running -> BandPhase.RUNNING
    is BandPair.Status.Failed -> BandPhase.FAILED
    BandPair.Status.Done -> BandPhase.DONE
}

/** The setup on Android: the shared screen, with what only this phone can ask or open. */
@Composable
fun OnboardingRoute(
    welcome: Boolean,
    login: Boolean,
    address: String? = null,
    onLogin: () -> Unit,
    onRestore: () -> Unit = {},
    onEventLog: () -> Unit,
    onDone: (GlassesTarget) -> Unit,
    onLeave: () -> Unit,
    onDemo: (() -> Unit)? = null,
    model: OnboardingViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose { }
    }
    val given = remember(tick) { ASKED.filter { it.granted(context) }.toSet() }
    var asking by remember { mutableStateOf<Need?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val need = asking
        // Refused for good, Android asks no more: Visor's own page is the way left.
        val refused = need == Need.NEARBY && Need.NEARBY.ask(context).none { result[it] == true }
        val askedPermission = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S)
            Manifest.permission.BLUETOOTH_SCAN else Manifest.permission.ACCESS_FINE_LOCATION
        if (refused && activity?.shouldShowRequestPermissionRationale(askedPermission) == false) openAppPage(context)
        tick++
    }
    var afterBluetooth by remember { mutableStateOf<(() -> Unit)?>(null) }
    val enable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) afterBluetooth?.invoke()
        afterBluetooth = null
    }
    val asks = ASKED.map { need ->
        Ask(
            need.name, stringResource(need.title), stringResource(need.why), given = need in given, needed = need == Need.NEARBY,
            // All the time comes after location, or not at all.
            after = if (need == Need.LOCATION_ALWAYS) Need.LOCATION.name else null,
        )
    }
    OnboardingScreen(
        model,
        SetupHost(
            asks = asks,
            onAsk = { ask ->
                val need = Need.valueOf(ask.id)
                asking = need
                val wanted = need.ask(context) + if (need == Need.NEARBY) Need.WIFI.ask(context) else emptyArray()
                if (wanted.isEmpty()) openListenerPage(context) else launcher.launch(wanted)
            },
            onLogin = onLogin,
            metaAiStore = "https://play.google.com/store/apps/details?id=com.facebook.stella",
            onRestore = onRestore,
            onEventLog = onEventLog,
            onDemo = onDemo,
            turnOnBluetooth = { then ->
                if (then == null) {
                    runCatching { context.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                } else {
                    afterBluetooth = then
                    runCatching { enable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                }
            },
            bandPage = { modifier, done -> BandPage(model, done, modifier) },
        ),
        welcome, login, address, onDone, onLeave,
    )
}

/** The Display's band, the shared step; done ends the setup on the pair just owned. */
@Composable
private fun BandPage(model: OnboardingViewModel, onDone: (GlassesTarget) -> Unit, modifier: Modifier) {
    val status by model.status.collectAsStateWithLifecycle()
    val target = (status as? ProvisionStatus.Done)?.target
    BandStep(
        model.bandModel,
        finish = {
            model.resetBand()
            model.resetProvision()
            if (target != null) onDone(target)
        },
        modifier,
    )
}
