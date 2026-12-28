package com.macedonga.visor.shared

import kotlinx.coroutines.flow.combine
import com.macedonga.visor.core.connection.isDisplayProduct
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.onboard_confirm_iphone
import com.macedonga.visor.setup.PhoneSwitches
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.connection.GlassesTarget
import com.macedonga.visor.core.identity.provision.ProvisionStep
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.setup.BandPhase
import com.macedonga.visor.band.BandPair
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.setup.BondProblem
import com.macedonga.visor.setup.LoginState
import com.macedonga.visor.setup.NearbyPair
import com.macedonga.visor.setup.Page
import com.macedonga.visor.setup.ProvisionStatus
import com.macedonga.visor.setup.SetupModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * The setup's model over a [Phone]. An iPhone asks for Bluetooth by itself and asks the person to pair when the link
 * first opens, so the walk has no access page; what it keeps for the pair in its own Settings comes last.
 */
class PhoneSetup(private val phone: Phone, scope: CoroutineScope) : SetupModel {
    override var page by mutableStateOf(Page.WELCOME)
        private set
    private val history = mutableListOf<Page>()
    override var begun = false
        private set
    override var asked = emptySet<String>()

    override val login: StateFlow<LoginState> =
        combine(phone.loggedIn, phone.loginEnd, ::loginState)
            .stateIn(scope, SharingStarted.Eagerly, loginState(phone.loggedIn.value, phone.loginEnd.value))
    override var loginOpened by mutableStateOf(false)

    /** Meta's login page, once [beginLogin] has asked for it. */
    var loginPage by mutableStateOf<String?>(null)

    override fun beginLogin() {
        loginPage = phone.beginLogin()
    }

    override fun logOut() = phone.logOut()

    override fun begin(welcome: Boolean, changeOwner: Boolean, address: String?) {
        begun = true
        history.clear()
        loginOpened = false
        chosen = null
        known = null
        phone.endSetUp()
        page = when {
            welcome -> Page.WELCOME
            changeOwner -> Page.LOGIN
            else -> after(Page.WELCOME)
        }
    }

    override fun next() = go(after(page))

    override fun go(to: Page) {
        if (to == page) return
        history += page
        page = to
    }

    override fun back(): Boolean {
        page = history.removeLastOrNull() ?: return false
        return true
    }

    private fun after(from: Page): Page = when {
        from.ordinal < Page.LOGIN.ordinal && !phone.loggedIn.value -> Page.LOGIN
        from.ordinal < Page.PAIRING.ordinal -> Page.PAIRING
        else -> Page.LINKING
    }

    override fun watch() = phone.scan()
    override fun stopWatching() = phone.stopScan()
    override val heard: StateFlow<List<NearbyPair>> =
        phone.nearby.map { all -> all.map { NearbyPair(it.identifier, it.name, it.rssi, it.pairing, bonded = false) } }.stateIn(scope, SharingStarted.Eagerly, emptyList())
    override val bonded = emptyList<NearbyPair>()
    override val setUpHere = emptySet<String>()
    override val bluetoothOff = false
    override var chosen by mutableStateOf<NearbyPair?>(null)
        private set

    /** The serial of a pair whose key came from another phone: choosing glasses nearby says which they are. */
    private var known by mutableStateOf<String?>(null)
    override val linking: Boolean get() = known != null

    /** Runs once the glasses of a known pair are chosen. */
    var onLinked: () -> Unit = {}

    /** Ask which glasses nearby are the pair [serial]. */
    fun linkKnown(serial: String) {
        known = serial
        go(Page.PAIRING)
    }

    override fun choose(pair: NearbyPair) {
        val serial = known
        if (serial != null) {
            phone.stopScan()
            phone.link(serial, pair.address)
            known = null
            onLinked()
            return
        }
        chosen = pair
        go(Page.LINKING)
        link()
    }

    // The iPhone asks to pair when the link first opens, which is before the link is secure.
    override val bonding: Boolean get() = (status.value as? ProvisionStatus.Running)?.reached?.none { it > ProvisionStep.CONNECT } == true
    override val bondFailure: BondProblem? get() = phone.setup.value?.bond
    override val confirmWords get() = Res.string.onboard_confirm_iphone
    override val switches: PhoneSwitches?
        get() = if (isDisplayProduct(phone.nearby.value.firstOrNull { it.identifier == chosen?.address }?.productId)) PhoneSwitches.WITH_NOTIFICATIONS else PhoneSwitches.TEXTS_AND_CONTACTS

    override fun link() {
        val pair = chosen ?: return
        reached.clear()
        phone.nearby.value.firstOrNull { it.identifier == pair.address }?.let(phone::setUp)
    }

    override fun stopBond() = Unit

    override fun otherAccount() {
        phone.endSetUp()
        phone.logOut()
        chosen = null
        page = Page.LOGIN
    }

    private val reached = mutableListOf<ProvisionStep>()
    override val status: StateFlow<ProvisionStatus> = phone.setup.map(::provisionStatus).stateIn(scope, SharingStarted.Eagerly, ProvisionStatus.Idle)

    private fun provisionStatus(progress: SetupProgress?): ProvisionStatus {
        progress ?: return ProvisionStatus.Idle
        progress.step?.let { if (reached.lastOrNull() != it) reached += it }
        val done = progress.done
        val address = chosen?.address
        return when {
            done != null && address != null -> ProvisionStatus.Done(GlassesTarget(GlassesLink.Bluetooth(address), done))
            progress.failed != null -> ProvisionStatus.Failed(reached.toList(), progress.wrongOwner)
            else -> ProvisionStatus.Running(reached.toList())
        }
    }

    override fun resetProvision() {
        if (status.value !is ProvisionStatus.Running) phone.endSetUp()
    }

    override fun connect(target: GlassesTarget) = phone.connect()

    override fun display(serial: String): Flow<Boolean?> = phone.glasses.map { s ->
        val build = s.info?.build
        if (s.target?.serial == serial && s.link == LinkState.READY && build != null) isDisplayBuild(build) else null
    }.distinctUntilChanged()

    override val band: StateFlow<BandPhase> =
        phone.band.pairing.map(::bandPhase).stateIn(scope, SharingStarted.Eagerly, bandPhase(phone.band.pairing.value))

    override fun toBand() {
        phone.band.resetPair()
        go(Page.BAND)
    }

    override fun resetBand() = phone.band.resetPair()
}

private fun bandPhase(status: BandPair.Status): BandPhase = when (status) {
    BandPair.Status.Idle -> BandPhase.IDLE
    is BandPair.Status.Running -> BandPhase.RUNNING
    is BandPair.Status.Failed -> BandPhase.FAILED
    BandPair.Status.Done -> BandPhase.DONE
}

private fun loginState(loggedIn: Boolean, end: LoginState?) = if (loggedIn) LoginState.LOGGED_IN else end ?: LoginState.LOGGED_OUT
