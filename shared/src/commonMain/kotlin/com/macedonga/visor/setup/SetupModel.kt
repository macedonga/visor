package com.macedonga.visor.setup

import org.jetbrains.compose.resources.StringResource
import com.macedonga.visor.res.onboard_confirm
import com.macedonga.visor.res.Res
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.macedonga.visor.core.connection.GlassesTarget
import com.macedonga.visor.core.identity.provision.ProvisionStep
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** The setup's pages, in order. */
enum class Page { WELCOME, ACCESS, LOGIN, PAIRING, LINKING, BAND, SWITCHES }

/** Meta glasses the phone can hear or is bonded with. [rssi] is null for a bonded pair that is not advertising. */
data class NearbyPair(
    /** The phone's own name for them: a Bluetooth address on Android, an identifier on an iPhone. */
    val address: String,
    val name: String,
    val rssi: Int?,
    /** Advertising that they take a new phone: pairing mode. */
    val pairing: Boolean,
    val bonded: Boolean,
)

/** [REFUSED]: Meta took the login and then not its code, as with an account not yet set up in the Meta AI app. */
enum class LoginState { LOGGED_OUT, WORKING, LOGGED_IN, FAILED, REFUSED }

/** Why the phone and the glasses did not bond. */
/** [UNANSWERED]: the phone asked the person to pair and got no answer. [FORGOTTEN]: the iPhone keeps a pairing the glasses dropped. */
enum class BondProblem { REFUSED, NO_ANSWER, BLUETOOTH_OFF, UNANSWERED, FORGOTTEN }

/** The switches a phone keeps for a pair in its own Settings: texts and contacts, and for a Display the phone's notifications. */
enum class PhoneSwitches { TEXTS_AND_CONTACTS, WITH_NOTIFICATIONS }

/** The change of owner as the setup shows it. */
sealed interface ProvisionStatus {
    data object Idle : ProvisionStatus
    data class Running(val reached: List<ProvisionStep>) : ProvisionStatus
    data class Done(val target: GlassesTarget) : ProvisionStatus
    data class Failed(val reached: List<ProvisionStep>, val wrongOwner: Boolean = false) : ProvisionStatus
}

/** How pairing the Display's band is going. */
enum class BandPhase { IDLE, RUNNING, FAILED, DONE }

/** What the setup reads and asks for. Each phone answers with its own services. */
interface SetupModel {
    val page: Page

    /** True once [begin] has run on this model. */
    val begun: Boolean

    /** A fresh setup: from the welcome on the first run, otherwise from the first page with something to do. */
    fun begin(welcome: Boolean, changeOwner: Boolean, address: String? = null)
    fun next()
    fun go(to: Page)

    /** One page back; false when there is none, and the setup should close. */
    fun back(): Boolean

    /** What was asked for once on the access page, by [Ask.id]: the walk moves past them, given or not. */
    var asked: Set<String>

    val login: StateFlow<LoginState>

    /** Meta's login page was opened from here: once logged in, the setup goes on by itself. */
    var loginOpened: Boolean
    fun beginLogin()
    fun logOut()

    /** Listens for glasses while the pairing page is up. */
    fun watch()
    fun stopWatching()
    val heard: StateFlow<List<NearbyPair>>
    val bonded: List<NearbyPair>

    /** The glasses already set up on this phone, by [NearbyPair.address] in capitals. */
    val setUpHere: Set<String>
    val bluetoothOff: Boolean
    val chosen: NearbyPair?
    fun choose(pair: NearbyPair)

    /** The pairing page only asks which glasses nearby are a pair this phone already holds the key of: nothing to put in pairing mode. */
    val linking: Boolean get() = false

    val bonding: Boolean
    val bondFailure: BondProblem?

    /** What the pairing page says while the phone may ask the person to pair. */
    val confirmWords: StringResource get() = Res.string.onboard_confirm

    /** The switches this phone keeps for the pair just set up; null where it keeps none. */
    val switches: PhoneSwitches? get() = null

    /** Bond the chosen pair if the phone needs to, then make this phone its owner. */
    fun link()

    /** Gives up a bond still waiting on the glasses. */
    fun stopBond()

    /** The pair is owned by another account: log out and back to the login. */
    fun otherAccount()
    val status: StateFlow<ProvisionStatus>
    fun resetProvision()

    /** The pair just set up, connected at once. */
    fun connect(target: GlassesTarget)

    /** True for a Display whose band this phone can pair, false for other glasses, null until the session with [serial] is up. */
    fun display(serial: String): Flow<Boolean?>
    val band: StateFlow<BandPhase>
    fun toBand()
    fun resetBand()
}

/** One thing the setup asks the phone for. [after] is the [id] of one that has to be given first. */
data class Ask(val id: String, val title: String, val why: String, val given: Boolean, val needed: Boolean = false, val after: String? = null)

/** What only the phone the setup runs on can ask or open. */
class SetupHost(
    /** What the setup asks of the phone, in order; empty where the phone asks by itself. */
    val asks: List<Ask> = emptyList(),
    val onAsk: (Ask) -> Unit = {},
    /** Opens Meta's login page. */
    val onLogin: () -> Unit,
    /** The Meta AI app in this phone's store. */
    val metaAiStore: String,
    /** Brings a backup in, where the phone can. */
    val onRestore: (() -> Unit)? = null,
    val onEventLog: (() -> Unit)? = null,
    /** Asks for Bluetooth to be turned on, and runs what it is given once it is. Null where only the person can. */
    val turnOnBluetooth: ((then: (() -> Unit)?) -> Unit)? = null,
    /** Opens the phone's own Settings, where it keeps switches for a pair. */
    val onPhoneSettings: (() -> Unit)? = null,
    /** The Display's band, where the phone can pair one. */
    val bandPage: (@Composable (modifier: Modifier, onDone: (GlassesTarget) -> Unit) -> Unit)? = null,
    /** Opens the app on made-up glasses, from the welcome. */
    val onDemo: (() -> Unit)? = null,
)
