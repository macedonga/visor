@file:OptIn(KitInternal::class)

package com.macedonga.visor.outside

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.kit.protocol.Hello
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.server.Caller
import com.macedonga.visor.kit.server.Dispatcher
import com.macedonga.visor.kit.server.Gate
import com.macedonga.visor.kit.server.KitServer
import com.macedonga.visor.kit.server.McpAdapter
import com.macedonga.visor.kit.server.ShellServer
import com.macedonga.visor.link.DesktopDoor
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.programs.DoorState
import com.macedonga.visor.programs.NetworkClients
import com.macedonga.visor.programs.ProgramDoor
import dagger.hilt.android.AndroidEntryPoint
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Visor's side of the VDK: apps bind [KitService] for [server], and what they may do is only what the person granted
 * them. While Developer mode is on, the `visor` command on a computer also reaches the VDK, through adb and
 * [ShellServer].
 */
@Singleton
class KitHost @Inject constructor(
    private val developer: DeveloperMode,
    private val grants: KitGrants,
    routes: KitRoutes,
    private val clients: NetworkClients,
    private val network: ProgramDoor,
    private val webhooks: KitWebhooks,
    private val webApps: KitWebApps,
    private val log: EventLog,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val gate = object : Gate {
        override fun admit(uid: Int): Caller? {
            val app = grants.packageOf(uid) ?: return null
            return Caller(uid, app)
        }

        override fun granted(caller: Caller): Set<Scope> = when {
            caller.uid == KitWebApps.WEB_UID -> webApps.scopesOf(caller.packageName)
            // Visor on a linked computer: the person linked it by its code, so it asks for nothing more.
            caller.uid == DesktopDoor.UID -> DesktopDoor.SCOPES
            caller.network -> clients.scopesOf(caller.packageName)
            else -> grants.scopesOf(caller.packageName)
        }

        override fun grants(): Map<String, Set<Scope>> = grants.all.value.keys.associateWith(grants::scopesOf)

        override fun setGranted(packageName: String, scopes: Set<Scope>): Boolean = grants.set(packageName, scopes)

        override fun greeted(caller: Caller, hello: Hello) {
            log.add("VDK: ${caller.packageName} connected with VDK ${hello.kit}, protocol ${hello.protocol}")
        }

        override fun left(caller: Caller) {
            if (!caller.network) grants.forgetOnce(caller.packageName)
        }
    }

    /** Also behind the door for linked computers. */
    val dispatcher = Dispatcher(BuildConfig.VERSION_NAME, gate, routes.routes(), log::add)
    val server = KitServer(dispatcher)
    private val shell = ShellServer(dispatcher)
    private val mcp = McpAdapter(dispatcher, "Visor", BuildConfig.VERSION_NAME)

    /** For the app's start: follows Developer mode and the grants for as long as the process lives. */
    fun start() {
        webhooks.start(dispatcher)
        webApps.start(dispatcher)
        scope.launch {
            developer.on.collect { on -> if (on) openShell() else shell.stop() }
        }
        scope.launch {
            // Streams of a scope the person took back end now.
            combine(grants.all, clients.all, webApps.grants) { _, _, _ -> }.collect { dispatcher.recheck() }
        }
        scope.launch(Dispatchers.IO) {
            combine(clients.on, clients.lan) { on, lan -> on to lan }.collectLatest { (on, lan) ->
                if (!on) return@collectLatest network.close()
                network.open(dispatcher, mcp, lan)
                // The app that holds the port may let it go.
                while (network.state.value == DoorState.TAKEN) {
                    delay(REOPEN_MS)
                    network.open(dispatcher, mcp, lan)
                }
            }
        }
    }

    private fun openShell() {
        try {
            shell.start()
        } catch (e: IOException) {
            log.add("VDK: the adb socket is taken by another process: ${e.message}")
        }
    }

    private companion object {
        const val REOPEN_MS = 20_000L
    }
}

/** What apps bind with the VDK's BIND action. */
@AndroidEntryPoint
class KitService : Service() {
    @Inject lateinit var host: KitHost

    override fun onBind(intent: Intent): IBinder = host.server
}
