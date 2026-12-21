@file:OptIn(KitInternal::class)

package com.macedonga.visor.desktop

import com.macedonga.visor.core.link.LibraryItem
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.JsonRpc
import com.macedonga.visor.kit.protocol.JsonSchemas
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.KitJson
import com.macedonga.visor.kit.protocol.GlassesStatus
import com.macedonga.visor.kit.protocol.LiveConfig
import com.macedonga.visor.kit.protocol.LiveQuality
import com.macedonga.visor.kit.protocol.Methods
import com.macedonga.visor.kit.toFailure
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.io.OutputStream
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors

/** How the door on this computer is. */
sealed interface Serving {
    data object Off : Serving

    data class On(val port: Int) : Serving

    /** The port could not be had: another program holds it. */
    data class Busy(val port: Int) : Serving
}

/** One thing a program asked through the door: [by] as the program names itself, answered in [ms], refused for [why]. */
data class Asked(val at: Long, val what: String, val ok: Boolean, val by: String? = null, val ms: Long = 0, val why: String? = null)

/**
 * The door for other programs on this computer, and only this computer: the camera live as a stream, and, when the
 * person turns it on, the glasses for scripts and AI agents. It listens on the loopback address alone, and everything
 * it serves needs the token.
 *
 *     GET  /live.ts   the camera live, an MPEG transport stream
 *     POST /rpc       JSON-RPC 2.0: the kit's methods the phone gives this computer, and `desktop.*`
 *     GET  /events    the kit's topics and `desktop.*`, as server-sent events; `?topics=a,b` picks
 *     POST /mcp       the same methods as MCP tools
 */
class Local(
    private val prefs: Prefs,
    private val phone: Phone,
    private val importer: Importer,
    private val ledger: Ledger,
    private val live: LiveCamera,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
) {
    private val _state = MutableStateFlow<Serving>(Serving.Off)
    val state: StateFlow<Serving> = _state.asStateFlow()

    private val _asked = MutableStateFlow<List<Asked>>(emptyList())

    /** The last things asked, newest first. */
    val asked: StateFlow<List<Asked>> = _asked.asStateFlow()

    private var server: HttpServer? = null
    private val threads = Executors.newCachedThreadPool { work -> Thread(work, "local").apply { isDaemon = true } }

    /** What a program shows to be let in. Made the first time it is needed. */
    val token: String
        get() = prefs.value.value.token.ifEmpty {
            prefs.change { if (it.token.isEmpty()) it.copy(token = fresh()) else it }
            prefs.value.value.token
        }

    /** A new token: every program holding the old one is out. */
    fun renew() = prefs.change { it.copy(token = fresh()) }

    val address: String get() = "http://127.0.0.1:${prefs.value.value.port}"

    /** The camera live, for a program that takes an address: the token rides in it. */
    val liveAddress: String get() = "$address/live.ts?token=$token"

    fun start() {
        scope.launch {
            // Open while the person wants the API or the camera is live, on the port they chose.
            combine(prefs.value, live.state) { choices, camera ->
                choices.port.takeIf { choices.api || camera is LiveState.Starting || camera is LiveState.On }
            }.distinctUntilChanged().collectLatest { port ->
                shut()
                if (port == null) return@collectLatest
                open(port)
                // With no door, nothing can read the camera: it does not stay on for nobody.
                if (_state.value is Serving.Busy && live.running) live.stop()
            }
        }
    }


    @Synchronized
    private fun open(port: Int) {
        if (server != null) return
        try {
            val made = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0)
            made.createContext("/") { exchange -> handle(exchange) }
            made.executor = threads
            made.start()
            server = made
            _state.value = Serving.On(port)
            log("Local: listening on 127.0.0.1:$port")
        } catch (e: BindException) {
            _state.value = Serving.Busy(port)
            log("Local: port $port is taken")
        } catch (e: IOException) {
            _state.value = Serving.Busy(port)
            log("Local: port $port: ${e.message}")
        }
    }

    /** Closed, when it was open. That the port could not be had stays said, until it can. */
    @Synchronized
    private fun shut() {
        server?.stop(0)
        server = null
        if (_state.value is Serving.On) _state.value = Serving.Off
    }

    fun close() = shut()

    private fun handle(exchange: HttpExchange) {
        try {
            val port = (_state.value as? Serving.On)?.port
            // A page in a browser can be pointed here under another name: only this computer's own names are answered.
            val host = exchange.requestHeaders.getFirst("Host").orEmpty()
            if (host != "127.0.0.1:$port" && host != "localhost:$port" && host != "[::1]:$port") return plain(exchange, 403, "Forbidden")
            val get = exchange.requestMethod == "GET"
            val post = exchange.requestMethod == "POST"
            val query = query(exchange.requestURI.rawQuery)
            val given = exchange.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer ")?.trim()
                // In the address only where a program cannot set a header: a player, an event stream.
                ?: query["token"]?.takeIf { get }
            if (given == null || !MessageDigest.isEqual(given.toByteArray(), token.toByteArray())) {
                exchange.responseHeaders.add("WWW-Authenticate", "Bearer")
                return plain(exchange, 401, "A token is needed")
            }
            val path = exchange.requestURI.path
            when {
                path == "/live.ts" && get -> stream(exchange)
                !prefs.value.value.api -> plain(exchange, 403, "The API is off")
                path == "/" && get -> json(exchange, 200, about().toString())
                path == "/rpc" && post -> rpc(exchange)
                path == "/mcp" && post -> mcp(exchange)
                path == "/mcp" -> plain(exchange, 405, "POST only")
                path == "/events" && get -> events(exchange, query["topics"]?.split(',')?.filter { it.isNotBlank() })
                else -> plain(exchange, 404, "Nothing here")
            }
        } catch (e: IOException) {
            // The program went away mid-answer.
        } catch (e: Exception) {
            log("Local: ${exchange.requestURI.path} failed: ${e.javaClass.simpleName}")
            runCatching { plain(exchange, 500, "Failed") }
        } finally {
            exchange.close()
        }
    }

    private fun stream(exchange: HttpExchange) {
        if (!live.running) {
            exchange.responseHeaders.add("Retry-After", "2")
            return plain(exchange, 503, "The camera is not live")
        }
        exchange.responseHeaders.add("Content-Type", "video/mp2t")
        exchange.responseHeaders.add("Cache-Control", "no-store")
        exchange.sendResponseHeaders(200, 0)
        exchange.responseBody.use { live.read(it) }
    }

    // --- JSON-RPC ---

    private fun rpc(exchange: HttpExchange) {
        val request = try {
            KitJson.parseToJsonElement(body(exchange)).jsonObject
        } catch (e: Exception) {
            return json(exchange, 200, failed(JsonNull, JsonRpc.PARSE_ERROR, "Not a JSON-RPC object", null))
        }
        val id = request["id"]
        val method = (request["method"] as? JsonPrimitive)?.contentOrNull
            ?: return json(exchange, 200, failed(id ?: JsonNull, INVALID_REQUEST, "No method", null))
        val since = System.nanoTime()
        val answer = try {
            val result = runBlocking { call(method, request["params"]) }
            note(exchange, method, since, null)
            """{"jsonrpc":"2.0","id":${id ?: JsonNull},"result":$result}"""
        } catch (e: KitException) {
            note(exchange, method, since, e)
            val code = when (e.code) {
                ErrorCode.UNKNOWN_METHOD -> JsonRpc.METHOD_NOT_FOUND
                ErrorCode.INVALID_PARAMS -> JsonRpc.INVALID_PARAMS
                else -> JsonRpc.FAILED
            }
            failed(id ?: JsonNull, code, e.message.orEmpty(), e)
        }
        // A notification gets no answer.
        if (id == null) return plain(exchange, 204, "") else json(exchange, 200, answer)
    }

    private fun failed(id: JsonElement, code: Int, message: String, failure: KitException?): String {
        val data = failure?.let { ""","data":${KitJson.encodeToString(com.macedonga.visor.kit.protocol.Failure.serializer(), it.toFailure())}""" }.orEmpty()
        return """{"jsonrpc":"2.0","id":$id,"error":{"code":$code,"message":${JsonPrimitive(message)}$data}}"""
    }

    /** One call: `desktop.*` is answered here, and the rest is the phone's to answer. */
    private suspend fun call(method: String, params: JsonElement?): JsonElement {
        own(method, params as? JsonObject ?: JsonObject(emptyMap()))?.let { return it }
        val connected = phone.state.value as? LinkState.Connected
            ?: throw KitException(ErrorCode.NOT_CONNECTED, "The phone is not reachable.", reason = "phone")
        if (method !in connected.kit.methods || method.startsWith(ASSISTANT)) throw KitException(ErrorCode.UNKNOWN_METHOD, "No method $method for this computer.")
        return try {
            connected.session.call(method, params, CALL_MS)
        } catch (e: IOException) {
            throw KitException(ErrorCode.NOT_CONNECTED, "The phone went away.", reason = "phone")
        }
    }

    private fun note(exchange: HttpExchange, what: String, since: Long, failure: KitException?) {
        // The program's own name for itself: the last word of what it says it is, without its version.
        val by = exchange.requestHeaders.getFirst("User-Agent")?.trim()?.substringAfterLast(' ')?.substringBefore('/')?.take(24)?.takeIf { it.isNotBlank() }
        val one = Asked(System.currentTimeMillis(), what, failure == null, by, (System.nanoTime() - since) / 1_000_000, failure?.let { it.reason ?: it.code.id })
        _asked.update { (listOf(one) + it).take(ASKED) }
    }

    // --- What this computer answers by itself ---

    private suspend fun own(method: String, params: JsonObject): JsonElement? = when (method) {
        STATUS -> status()
        LIBRARY -> {
            val fresh = (params["new"] as? JsonPrimitive)?.booleanOrNull == true
            val limit = (params["limit"] as? JsonPrimitive)?.intOrNull?.coerceIn(1, 2_000) ?: 200
            val items = if (fresh) importer.fresh.value else phone.library.value.orEmpty()
            buildJsonObject {
                put("total", items.size)
                putJsonArray("items") { items.take(limit).forEach { add(shown(it)) } }
            }
        }
        IMPORT -> {
            val keys = (params["keys"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet()
            val items = importer.fresh.value.filter { keys == null || it.key in keys }
            importer.add(items)
            buildJsonObject { put("queued", items.size) }
        }
        LIVE_START -> {
            if (!live.served) throw KitException(ErrorCode.UNSUPPORTED, "The phone does not give this computer the camera live.")
            val choices = prefs.value.value
            live.start(
                LiveConfig(
                    LiveQuality((params["quality"] as? JsonPrimitive)?.contentOrNull ?: choices.liveQuality),
                    (params["frameRate"] as? JsonPrimitive)?.intOrNull ?: choices.liveRate,
                    (params["audio"] as? JsonPrimitive)?.booleanOrNull ?: choices.liveAudio,
                ),
            )
            buildJsonObject { put("url", liveAddress) }
        }
        LIVE_STOP -> {
            live.stop()
            JsonObject(emptyMap())
        }
        else -> null
    }

    private fun status() = buildJsonObject {
        put("version", Platform.version)
        putJsonObject("phone") {
            when (val state = phone.state.value) {
                is LinkState.Connected -> {
                    put("name", state.phone.name)
                    put("connected", true)
                }
                is LinkState.Searching -> {
                    put("name", state.phone.name)
                    put("connected", false)
                }
                is LinkState.Refused -> {
                    put("name", state.phone.name)
                    put("connected", false)
                }
                LinkState.Unlinked -> put("connected", false)
            }
        }
        put("glasses", phone.status.value?.let { KitJson.encodeToJsonElement(GlassesStatus.serializer(), it) } ?: JsonNull)
        put("live", camera(live.state.value))
        importer.now.value?.let { now ->
            putJsonObject("importing") {
                put("total", now.total)
                put("done", now.done)
                put("name", now.name)
            }
        }
        put("new", importer.fresh.value.size)
        put("folder", prefs.folder.path)
    }

    private fun camera(state: LiveState) = buildJsonObject {
        when (state) {
            LiveState.Off -> put("state", "off")
            is LiveState.Starting -> put("state", "starting")
            is LiveState.On -> {
                put("state", "on")
                put("codec", state.codec)
                state.width?.let { put("width", it) }
                state.height?.let { put("height", it) }
                put("readers", live.readers.value)
            }
            is LiveState.Ended -> {
                put("state", "ended")
                put("reason", state.reason)
            }
        }
        if (state is LiveState.Starting || state is LiveState.On) put("url", liveAddress)
    }

    private fun shown(item: LibraryItem) = buildJsonObject {
        put("key", item.key)
        put("type", item.type)
        put("time", item.time)
        put("name", item.name)
        put("size", item.size)
        put("on_phone", item.onPhone)
        ledger.fileOf(item)?.let { put("file", it.path) }
    }

    private fun about() = buildJsonObject {
        put("visor", Platform.version)
        putJsonArray("methods") { methods().forEach { add(it) } }
        putJsonArray("topics") { topics().forEach { add(it) } }
    }

    private fun kit() = (phone.state.value as? LinkState.Connected)?.kit

    private fun methods(): List<String> = kit()?.methods.orEmpty().filter { it != Methods.HELLO.name } + OWN.map { it.name }

    private fun topics(): List<String> = kit()?.topics.orEmpty() + listOf(EVENT_PHONE, EVENT_IMPORTED, EVENT_LIVE)

    // --- Events ---

    private fun events(exchange: HttpExchange, picked: List<String>?) {
        exchange.responseHeaders.add("Content-Type", "text/event-stream")
        exchange.responseHeaders.add("Cache-Control", "no-store")
        exchange.sendResponseHeaders(200, 0)
        val out = exchange.responseBody
        val wanted: (String) -> Boolean = { picked == null || it in picked }
        runBlocking {
            try {
                coroutineScope {
                    fun say(name: String, data: String) {
                        try {
                            write(out, "event: $name\ndata: $data\n\n")
                        } catch (e: IOException) {
                            // The program went away: everything this stream watches stops.
                            cancel()
                        }
                    }
                    launch {
                        while (true) {
                            delay(BEAT_MS)
                            say("beat", "{}")
                        }
                    }
                    if (wanted(EVENT_IMPORTED)) launch {
                        importer.saved.collect { (item, file) ->
                            say(EVENT_IMPORTED, buildJsonObject {
                                put("key", item.key)
                                put("type", item.type)
                                put("file", file.path)
                            }.toString())
                        }
                    }
                    if (wanted(EVENT_LIVE)) launch { live.state.drop(1).collect { say(EVENT_LIVE, camera(it).toString()) } }
                    launch {
                        // The phone's topics, again each time the phone is back.
                        phone.state.map { it as? LinkState.Connected }.distinctUntilChanged { a, b -> a?.session === b?.session }.collectLatest { connected ->
                            if (wanted(EVENT_PHONE)) say(EVENT_PHONE, """{"connected":${connected != null}}""")
                            if (connected == null) return@collectLatest
                            coroutineScope {
                                for (topic in connected.kit.topics) if (!topic.startsWith(ASSISTANT) && wanted(topic)) launch {
                                    try {
                                        connected.session.stream(topic, null).collect { say(topic, it.toString()) }
                                    } catch (e: KitException) {
                                        // A topic that wants to be told more than its name: not one for this stream.
                                    } catch (e: IOException) {
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // The stream is over.
            }
        }
    }

    @Synchronized
    private fun write(out: OutputStream, text: String) {
        out.write(text.toByteArray())
        out.flush()
    }

    // --- MCP ---

    private fun mcp(exchange: HttpExchange) {
        val request = try {
            KitJson.parseToJsonElement(body(exchange)).jsonObject
        } catch (e: Exception) {
            return json(exchange, 200, failed(JsonNull, JsonRpc.PARSE_ERROR, "Not a JSON-RPC object", null))
        }
        // A notification, or an answer to something never asked: taken, and nothing to say.
        val id = request["id"] ?: return plain(exchange, 202, "")
        val params = request["params"] as? JsonObject ?: JsonObject(emptyMap())
        val result: JsonElement = when (val method = (request["method"] as? JsonPrimitive)?.contentOrNull) {
            "initialize" -> buildJsonObject {
                put("protocolVersion", (params["protocolVersion"] as? JsonPrimitive)?.contentOrNull ?: MCP_PROTOCOL)
                putJsonObject("capabilities") { putJsonObject("tools") { put("listChanged", false) } }
                putJsonObject("serverInfo") {
                    put("name", "visor")
                    put("version", Platform.version)
                }
                put("instructions", MCP_INSTRUCTIONS)
            }
            "ping" -> JsonObject(emptyMap())
            "tools/list" -> buildJsonObject { put("tools", tools()) }
            "tools/call" -> tool(exchange, params)
            else -> return json(exchange, 200, failed(id, JsonRpc.METHOD_NOT_FOUND, "Visor answers no MCP method $method.", null))
        }
        json(exchange, 200, """{"jsonrpc":"2.0","id":$id,"result":$result}""")
    }

    private fun tools(): JsonArray = buildJsonArray {
        val schemas = JsonSchemas(inline = true)
        val granted = kit()?.methods.orEmpty()
        for (method in Methods.all) {
            if (method.name !in granted || method == Methods.HELLO) continue
            add(buildJsonObject {
                put("name", method.name.replace('.', '_'))
                put("description", method.summary)
                put("inputSchema", schemas.of(method.params.descriptor))
            })
        }
        for (own in OWN) {
            add(buildJsonObject {
                put("name", own.name.replace('.', '_'))
                put("description", own.summary)
                put("inputSchema", own.schema)
            })
        }
    }

    private fun tool(exchange: HttpExchange, params: JsonObject): JsonObject {
        val name = (params["name"] as? JsonPrimitive)?.contentOrNull
        val method = methods().firstOrNull { it.replace('.', '_') == name }
            ?: return said("No tool $name: it does not exist, or the phone is not reachable.", error = true)
        val since = System.nanoTime()
        return try {
            val answer = runBlocking { call(method, params["arguments"]) }
            note(exchange, method, since, null)
            said(answer.toString(), error = false)
        } catch (e: KitException) {
            note(exchange, method, since, e)
            said("${e.code}: ${e.message}" + (e.reason?.let { " ($it)" } ?: ""), error = true)
        }
    }

    private fun said(text: String, error: Boolean) = buildJsonObject {
        putJsonArray("content") {
            add(buildJsonObject {
                put("type", "text")
                put("text", text)
            })
        }
        put("isError", error)
    }

    // --- HTTP ---

    private fun body(exchange: HttpExchange): String {
        val bytes = exchange.requestBody.readNBytes(MAX_BODY + 1)
        if (bytes.size > MAX_BODY) throw SerializationException("Too long")
        return String(bytes, Charsets.UTF_8)
    }

    private fun json(exchange: HttpExchange, code: Int, text: String) = send(exchange, code, "application/json", text)

    private fun plain(exchange: HttpExchange, code: Int, text: String) = send(exchange, code, "text/plain; charset=utf-8", text)

    private fun send(exchange: HttpExchange, code: Int, type: String, text: String) {
        val bytes = text.toByteArray()
        if (bytes.isEmpty()) return exchange.sendResponseHeaders(code, -1)
        exchange.responseHeaders.add("Content-Type", type)
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun query(raw: String?): Map<String, String> = raw.orEmpty().split('&').filter { it.isNotEmpty() }.associate { pair ->
        val at = pair.indexOf('=')
        val name = if (at < 0) pair else pair.substring(0, at)
        URLDecoder.decode(name, Charsets.UTF_8) to URLDecoder.decode(if (at < 0) "" else pair.substring(at + 1), Charsets.UTF_8)
    }

    private class Own(val name: String, val summary: String, val schema: JsonObject)

    companion object {
        const val DEFAULT_PORT = 7335

        // What the wearer and their assistant say to each other, and the tools Visor offers it: handed to no program here.
        private const val ASSISTANT = "assistant."

        private const val STATUS = "desktop.status"
        private const val LIBRARY = "desktop.library"
        private const val IMPORT = "desktop.import"
        private const val LIVE_START = "desktop.live.start"
        private const val LIVE_STOP = "desktop.live.stop"
        private const val EVENT_PHONE = "desktop.phone"
        private const val EVENT_IMPORTED = "desktop.imported"
        private const val EVENT_LIVE = "desktop.live"

        private const val INVALID_REQUEST = -32600
        private const val MAX_BODY = 1024 * 1024
        private const val CALL_MS = 60_000L
        private const val BEAT_MS = 15_000L
        private const val ASKED = 10
        private const val MCP_PROTOCOL = "2025-06-18"
        private const val MCP_INSTRUCTIONS = "Tools for the person's Meta glasses, through Visor on their computer and phone: the " +
            "glasses' status, the camera and its captures, their settings, and what Visor imported to this computer. Each tool answers with JSON."

        private fun fresh(): String = "vsr_" + ByteArray(20).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

        private fun schema(build: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
            put("type", "object")
            putJsonObject("properties", build)
        }

        private fun kotlinx.serialization.json.JsonObjectBuilder.field(name: String, type: String, about: String) = putJsonObject(name) {
            put("type", type)
            put("description", about)
        }

        private val OWN = listOf(
            Own(STATUS, "Visor on this computer: the phone, the glasses, the camera live, what is being imported and where imports go.", schema()),
            Own(LIBRARY, "The photos and videos on the phone, newest first, each with the file it became on this computer once imported.", schema {
                field("new", "boolean", "Only what is not on this computer yet.")
                field("limit", "integer", "How many at most; 200 when left out.")
            }),
            Own(IMPORT, "Brings photos and videos to this computer's import folder. Returns how many were queued.", schema {
                putJsonObject("keys") {
                    put("type", "array")
                    putJsonObject("items") { put("type", "string") }
                    put("description", "Keys from desktop_library; everything new when left out.")
                }
            }),
            Own(LIVE_START, "Starts the glasses' camera live and returns the address of its stream on this computer. The glasses' capture light is on while it runs.", schema {
                field("quality", "string", "low, medium, high or full_hd.")
                field("frameRate", "integer", "2, 7, 15, 24 or 30.")
                field("audio", "boolean", "With the glasses' microphones.")
            }),
            Own(LIVE_STOP, "Stops the camera live.", schema()),
        )
    }
}
