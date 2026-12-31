@file:OptIn(KitInternal::class)

package com.macedonga.visor.programs

import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.server.Caller
import com.macedonga.visor.kit.server.Dispatcher
import com.macedonga.visor.kit.server.JsonRpcSession
import com.macedonga.visor.kit.server.McpAdapter
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Whether programs reach the phone. */
enum class DoorState {
    SHUT, OPENING, OPEN,

    /** The port could not be had: something else on the phone listens there. */
    TAKEN,
}

/**
 * The kit's network door: JSON-RPC over a WebSocket at `/rpc`, and MCP over HTTP at `/mcp`, on [PORT]. Every request
 * carries a client's token, as `Authorization: Bearer` or, where a browser cannot set headers, on `/rpc` as the
 * WebSocket subprotocols `visor-kit, visor-token.<token>`, not in the URL, where it would end up in histories and logs.
 * `?token=` is still read for clients released before this. [network] is the phone's own address on the local network,
 * or null while it is on none.
 */
class ProgramDoor(private val clients: NetworkClients, private val network: () -> String?, private val log: (String) -> Unit) {
    private val monitor = Monitor()
    private var server: EmbeddedServer<*, *>? = null
    private var onLan = false

    private val _state = MutableStateFlow(DoorState.SHUT)
    val state: StateFlow<DoorState> = _state.asStateFlow()

    /** Serves [dispatcher] on this phone only, or with [lan] on the local network too, until [close]. Blocks while it opens. */
    fun open(dispatcher: Dispatcher, mcp: McpAdapter, lan: Boolean) = monitor.locked {
        if (server != null && onLan == lan) return@locked
        val tried = _state.value == DoorState.TAKEN
        if (server != null) close()
        if (!tried) _state.value = DoorState.OPENING
        val next = embeddedServer(
            CIO,
            configure = {
                // Without it, the port of a door just closed stays taken for as long as its last connections linger.
                reuseAddress = true
                connector {
                    host = if (lan) "0.0.0.0" else LOCAL
                    port = PORT
                }
            },
        ) { serve(dispatcher, mcp) }
        try {
            next.start(wait = false)
        } catch (e: Exception) {
            // Ktor reports a taken port in exception types of its own, one for each platform.
            if (!tried) log("Kit: the network door did not open: $e")
            _state.value = DoorState.TAKEN
            return@locked
        }
        server = next
        onLan = lan
        _state.value = DoorState.OPEN
        log("Kit: the network door is open on ${address(lan) ?: "no network yet"}")
    }

    fun close() = monitor.locked {
        server?.stop(GRACE_MS, STOP_MS)
        server = null
        _state.value = DoorState.SHUT
    }

    /** Where programs reach the door: this phone's own address, or with [lan] its address on the network, null while it has none. */
    fun address(lan: Boolean): String? = (if (lan) network() else LOCAL)?.let { "$it:$PORT" }

    private fun Application.serve(dispatcher: Dispatcher, mcp: McpAdapter) {
        install(WebSockets)
        routing {
            route("/rpc") {
                // Turned away before the upgrade, so a client with a wrong token sees 401, not a socket that closes.
                intercept(ApplicationCallPipeline.Plugins) {
                    if (clientOf(call) == null) {
                        call.respond(HttpStatusCode.Unauthorized)
                        finish()
                    }
                }
                val serve: suspend DefaultWebSocketServerSession.() -> Unit = serve@{
                    val client = clientOf(call) ?: return@serve close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "No valid token."))
                    // Messages wait in order here, so a slow reader never makes the kit think the client went away.
                    val out = Channel<String>(Channel.UNLIMITED)
                    val writer = launch { for (message in out) outgoing.send(Frame.Text(message)) }
                    // Scopes go by the client's name: a token replaced or removed ends its sockets.
                    val revoked = launch {
                        clients.all.first { list -> list.none { it.tokenHash == client.tokenHash } }
                        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "The token was replaced or removed."))
                    }
                    val session = JsonRpcSession(
                        dispatcher, Caller(UID, client.name, network = true),
                        send = { out.trySend(it).isSuccess },
                        close = { out.close() },
                    )
                    try {
                        for (frame in incoming) if (frame is Frame.Text) session.receive(frame.readText())
                    } finally {
                        revoked.cancel()
                        session.end()
                        out.close()
                        writer.join()
                    }
                }
                // A browser names the protocol beside its token, and closes a socket whose answer names none.
                webSocket(protocol = SUBPROTOCOL, handler = serve)
                webSocket(handler = serve)
            }
            post("/mcp") {
                val client = clientOf(call) ?: return@post call.respond(HttpStatusCode.Unauthorized)
                val answer = mcp.answer(Caller(UID, client.name, network = true), call.receiveText())
                if (answer == null) call.respond(HttpStatusCode.Accepted) else call.respondText(answer, ContentType.Application.Json)
            }
        }
    }

    private fun clientOf(call: ApplicationCall): NetworkClient? {
        val token = call.request.headers["Authorization"]?.removePrefix("Bearer ")?.trim()
            ?: call.request.headers.getAll(HttpHeaders.SecWebSocketProtocol).orEmpty()
                .flatMap { it.split(',') }.map { it.trim() }
                .firstOrNull { it.startsWith(TOKEN_PROTOCOL) }?.removePrefix(TOKEN_PROTOCOL)
            // The TypeScript client 0.1.0 still sends ?token=: kept so apps built on it keep working.
            ?: call.request.queryParameters["token"]
            ?: return null
        return clients.byToken(token)
    }

    companion object {
        const val PORT = 7333

        /** The uid a program's calls carry: no Android uid stands behind a network client. */
        const val UID = -1

        /** The subprotocol a browser asks for, and the one beside it that carries its token. */
        const val SUBPROTOCOL = "visor-kit"
        private const val TOKEN_PROTOCOL = "visor-token."
        private const val LOCAL = "127.0.0.1"
        private const val GRACE_MS = 500L
        private const val STOP_MS = 2_000L
    }
}
