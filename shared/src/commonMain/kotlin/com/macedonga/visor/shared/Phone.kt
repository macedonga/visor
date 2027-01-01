package com.macedonga.visor.shared

import kotlinx.coroutines.flow.MutableStateFlow
import com.macedonga.visor.setup.LoginState
import com.macedonga.visor.settings.Accounts
import com.macedonga.visor.settings.WifiNetworks
import com.macedonga.visor.settings.FlagsModel
import com.macedonga.visor.settings.PhoneBackup
import com.macedonga.visor.connection.RequestBook
import com.macedonga.visor.log.LogBook
import com.macedonga.visor.setup.BondProblem
import com.macedonga.visor.pairs.LookBook
import com.macedonga.visor.core.settings.SettingsBook
import com.macedonga.visor.home.SeenKept
import com.macedonga.visor.home.SeenMemory
import com.macedonga.visor.computers.ComputerDoor
import com.macedonga.visor.programs.ProgramsModel
import com.macedonga.visor.media.PhoneMirror
import com.macedonga.visor.media.PhoneMedia
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.identity.provision.ProvisionStep
import com.macedonga.visor.core.media.RecordingLength
import kotlinx.coroutines.flow.StateFlow
import com.macedonga.visor.update.UpdateModel

/** Glasses heard advertising, under the name this phone has for them. */
data class NearbyGlasses(val identifier: String, val name: String, val rssi: Int, val productId: Int, val pairing: Boolean = false)

/** One pair this phone holds a key for; [linked] once it knows which glasses nearby are these. */
data class GlassesPair(val serial: String, val linked: Boolean)

/** A setup under way: the step it is at, or how it ended: [failed] with why ([bond] when the phone's own pairing ended it), [done] with the serial of the pair now owned. */
data class SetupProgress(val step: ProvisionStep? = null, val failed: String? = null, val wrongOwner: Boolean = false, val done: String? = null, val bond: BondProblem? = null)

/** What the screens ask of the phone they run on. */
interface Phone {
    val glasses: StateFlow<GlassesState>

    /** The serial of the pair Visor is for. */
    val pair: StateFlow<String?>

    /** Visor is keeping the link to the glasses. */
    val running: StateFlow<Boolean>

    /** The link was ended by hand: it starts again only when asked. */
    val stoppedByUser: Boolean
    fun refreshDeviceState()

    /** The glasses' settings, read and written over the link. */
    val settings: SettingsBook

    /** What the link did, for the log's page. */
    val log: LogBook
    /** What the glasses had this phone fetch. */
    val requests: RequestBook
    /** The accounts the Display's apps log in with. */
    val accounts: Accounts
    /** The Wi-Fi networks a Display keeps. */
    val wifiNetworks: WifiNetworks
    /** The glasses' MobileConfig, where this phone reads it. */
    val flags: FlagsModel? get() = null
    /** How long a Display recording runs, where this phone can set it. */
    val recordingLength: RecordingLength? get() = null
    /** Visor's settings and the pair's, out to a file and back. */
    val backup: PhoneBackup? get() = null
    val bugReports: BugReports? get() = null
    /** The assistant's pages' models, where this phone answers "Hey Meta". */
    val assistant: PhoneAssistant? get() = null

    /** How each pair looks, as Meta's records have it. */
    val looks: LookBook

    /** The glasses' feature screens' models. */
    val tools: PhoneTools

    /** Where this phone keeps what the pairs last said; null keeps nothing. */
    val seenKept: SeenKept? get() = null

    /** What the pairs last said, where the phone keeps it beyond the screens, for a computer too. */
    val seenMemory: SeenMemory? get() = null

    /** The door for Visor on a computer. */
    val computers: ComputerDoor? get() = null

    /** The door for programs and agents, where it has a page of its own. */
    val programs: ProgramsModel? get() = null

    /** The glasses' photos and videos, where this phone brings them. */
    val media: PhoneMedia? get() = null

    /** What Visor saved on this phone, for the gallery. */
    val library: CaptureLibrary

    /** The Display's Neural Band, as this phone holds it. */
    val band: BandModel

    /** The glasses' camera, live. */
    val live: PhoneLive? get() = null

    /** The Display's own screen, mirrored on the phone. */
    val mirror: PhoneMirror? get() = null
    val pairs: StateFlow<List<GlassesPair>>
    val nearby: StateFlow<List<NearbyGlasses>>
    val loggedIn: StateFlow<Boolean>
    /** Null while no setup runs. */
    val setup: StateFlow<SetupProgress?>

    fun connect()

    /** Visor is for the pair [serial] from now on. */
    fun choose(serial: String)
    fun disconnect()
    fun forget(serial: String)

    fun scan()
    fun stopScan()

    /** These glasses nearby are the pair [serial]: connect to them from now on. */
    fun link(serial: String, identifier: String)

    /** The address of Meta's login page, and the address it ends on with the code. */
    fun beginLogin(): String
    val loginRedirect: String
    fun finishLogin(code: String)

    /** The login being finished: [LoginState.WORKING], [LoginState.FAILED] or [LoginState.REFUSED] once it did not work, else null. */
    val loginEnd: StateFlow<LoginState?> get() = MutableStateFlow(null)
    fun logOut()

    /** Make this phone the owner of [found] for the Meta account logged in. */
    fun setUp(found: NearbyGlasses)
    fun endSetUp()

    /** Keep the identity bundles in [json]; false when it holds none. */
    fun importIdentity(json: String): Boolean

    /** The look for a newer Visor. */
    val updates: UpdateModel
}
