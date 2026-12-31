@file:OptIn(KitInternal::class, ExperimentalForeignApi::class)

package com.macedonga.visor.shared

import com.macedonga.visor.computers.Computers
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.Hello
import com.macedonga.visor.kit.protocol.InputSource
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.protocol.Topics
import com.macedonga.visor.kit.server.Caller
import com.macedonga.visor.kit.server.Dispatcher
import com.macedonga.visor.kit.server.Gate
import com.macedonga.visor.kit.server.McpAdapter
import com.macedonga.visor.kit.server.Routes
import com.macedonga.visor.log.LogBook
import com.macedonga.visor.programs.DoorState
import com.macedonga.visor.programs.NetworkClients
import com.macedonga.visor.programs.PhoneAnswers
import com.macedonga.visor.programs.ProgramDoor
import com.macedonga.visor.programs.ProgramsModel
import com.macedonga.visor.programs.SCOPES
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid
import platform.posix.SIGINT
import platform.posix.SIGTERM
import platform.posix.SIG_DFL
import platform.posix.signal

/**
 * The VDK on an iPhone: what linked computers ask through their own door, and programs on the local network through
 * [ProgramDoor]. What each may do is what the person gave it.
 *
 * iOS pauses Visor a while after it leaves the screen, and may take a paused app's listener back; Ktor's accept loop
 * then spins on the dead socket. So the program door shuts when iOS says the time is up, and opens again as Visor comes
 * to the front.
 */
internal class IosPrograms(
    private val answers: PhoneAnswers,
    private val display: () -> Boolean,
    override val clients: NetworkClients,
    address: () -> String?,
    private val log: LogBook,
    version: String,
    private val scope: CoroutineScope,
) : ProgramsModel {
    private val gate = object : Gate {
        override fun admit(uid: Int): Caller? = null

        override fun granted(caller: Caller): Set<Scope> = when (caller.uid) {
            // Visor on a linked computer: the person linked it by its code, so it asks for nothing more.
            Computers.UID -> Computers.SCOPES
            ProgramDoor.UID -> clients.scopesOf(caller.packageName)
            else -> emptySet()
        }

        override fun grants(): Map<String, Set<Scope>> = emptyMap()

        override fun setGranted(packageName: String, scopes: Set<Scope>): Boolean = false

        override fun greeted(caller: Caller, hello: Hello) {
            log.add("VDK: ${caller.packageName} connected with VDK ${hello.kit}, protocol ${hello.protocol}")
        }
    }

    private val routes = Routes().apply {
        answers.into(this)
        stream(Topics.GLASSES_INPUTS) { _, request ->
            val wanted = request.sources
            // The Display tells only its buttons this way; its touches and the band's need a toolkit session.
            if (display() && wanted != null && wanted.all { it == InputSource.TOUCHPAD || it == InputSource.BAND }) {
                throw KitException(ErrorCode.UNSUPPORTED, "Visor on an iPhone does not get the Display's touches.")
            }
            answers.inputs().filter { wanted?.contains(it.source) ?: true }
        }
    }

    /** Also behind the door for linked computers. */
    val dispatcher = Dispatcher(version, gate, routes, log::add)
    private val mcp = McpAdapter(dispatcher, "Visor", version)
    private val network = ProgramDoor(clients, address, log::add)

    override val door: StateFlow<DoorState> get() = network.state

    // The scopes whose methods this phone answers: no notifications, no text from the microphone, no raw access.
    override val scopes: List<Scope> = SCOPES - setOf(Scope.MICROPHONE, Scope.NOTIFY, Scope.RAW)

    // A door open to the iPhone alone would be shut whenever another of its apps is in front.
    override val local get() = false
    override val webhooks get() = false
    override fun address(): String? = network.address(lan = true)

    private val paused = MutableStateFlow(false)

    // Bumped as Visor comes to the front: a door whose port was taken tries again.
    private val front = MutableStateFlow(0)

    // The time iOS gives Visor after it leaves the screen, for the programs at the door. Used on the main queue only.
    private var task: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid

    /** For the app's start: follows the switch and the programs for as long as Visor runs. */
    fun start() {
        // Streams of a scope the person took back end now.
        scope.launch { clients.all.collect { dispatcher.recheck() } }
        scope.launch(Dispatchers.IO) {
            combine(clients.on, paused, front) { on, paused, _ -> on && !paused }.collect { open ->
                if (!open) return@collect network.close()
                network.open(dispatcher, mcp, lan = true)
                // Ktor's own handlers would keep Visor from ending when it is told to.
                signal(SIGINT, SIG_DFL)
                signal(SIGTERM, SIG_DFL)
            }
        }
        val center = NSNotificationCenter.defaultCenter
        center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ -> leaving() }
        center.addObserverForName(UIApplicationDidBecomeActiveNotification, null, NSOperationQueue.mainQueue) { _ ->
            paused.value = false
            front.update { it + 1 }
            end()
        }
    }

    private fun leaving() {
        if (!clients.on.value || task != UIBackgroundTaskInvalid) return
        task = UIApplication.sharedApplication.beginBackgroundTaskWithName("visor.programs") {
            paused.value = true
            scope.launch(Dispatchers.Main) {
                withTimeoutOrNull(SHUT_MS) { network.state.first { it == DoorState.SHUT } }
                // Unless Visor came back to the front in the meantime.
                if (paused.value) end()
            }
        }
        // No time to be had: iOS pauses Visor at once.
        if (task == UIBackgroundTaskInvalid) paused.value = true
    }

    private fun end() {
        if (task == UIBackgroundTaskInvalid) return
        UIApplication.sharedApplication.endBackgroundTask(task)
        task = UIBackgroundTaskInvalid
    }

    private companion object {
        const val SHUT_MS = 3_000L
    }
}
