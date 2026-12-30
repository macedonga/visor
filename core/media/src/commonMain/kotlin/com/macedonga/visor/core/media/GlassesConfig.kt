@file:OptIn(ExperimentalUuidApi::class)

package com.macedonga.visor.core.media

import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.core.protocol.currentTimeMillis
import kotlin.concurrent.Volatile
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** One MobileConfig param from the glasses' params map. type: 1 bool, 2 int64, 3 string, 4 double. */
class McParam(val name: String, val type: Int, val slot: Int, val sessionless: Boolean)

enum class ConfigBusy { READING, READING_FULL, SENDING }

/** How the last read or write ended; [why] is a write's failure. */
data class ConfigNote(val kind: Kind, val why: String = "") {
    enum class Kind { NOT_READ, SENT, RESENT, NOT_SENT }
}

data class ConfigState(
    // The glasses' own values by param name, from their last bug report or from the last write.
    val values: Map<String, Any> = emptyMap(),
    // What the last bug report showed, so a write is only taken as landed once a report says so.
    val reported: Map<String, Any> = emptyMap(),
    val reportedAt: Long? = null,
    val params: Map<String, McParam> = emptyMap(),
    // The values from before Visor's first write, the way back.
    val baseline: Map<String, Any>? = null,
    val readAt: Long? = null,
    // The glasses' boot as the last report named it: a new one means they restarted since.
    val boot: String? = null,
    val busy: ConfigBusy? = null,
    val note: ConfigNote? = null,
    // No lite bug report to read the configuration from (svc7006 refused, or AirShield 16), and nothing read before.
    val unserved: Boolean = false,
)

/**
 * The glasses' MobileConfig: read from a lite bug report, written as a pair of mctables zipped onto airship
 * "mobileconfig". Most switches apply after a restart.
 */
class GlassesConfig(
    root: DiskFile,
    private val connection: GlassesConnection,
    private val airship: AirshipReceiver,
    private val media: ImportEngine,
) {
    private val root = root.apply { mkdirs() }

    // Each pair's own folder: their parameter maps differ with their firmware, and a table built on one pair's values
    // must never reach another.
    @Volatile
    private var dir = DiskFile(root, connection.pair.value ?: NO_PAIR)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(ConfigState())
    val state: StateFlow<ConfigState> = _state.asStateFlow()

    private var schemaHash = ""
    private var counts = IntArray(4)
    private var sessionId = ""
    private var waiting: CompletableDeferred<Boolean>? = null
    private var reading: Deferred<Boolean>? = null
    private var boot: String? = null
    private val writes = Mutex()
    private val asking = Monitor()

    init {
        media.bugReportReader = { take(it) }
        scope.launch {
            connection.errors.collect { e ->
                if (e.serviceId != BUG_REPORTER || e.errorId != NOT_SERVED) return@collect
                _state.update { if (it.params.isEmpty()) it.copy(unserved = true) else it }
                waiting?.complete(false)
            }
        }
        scope.launch {
            connection.pair.filterNotNull().distinctUntilChanged().collect { serial ->
                writes.withLock { runCatching { switchTo(serial) } }
            }
        }
    }

    /** The pair's own values, or none yet; what the last pair had stays in its folder. */
    private fun switchTo(serial: String) {
        dir = DiskFile(root, serial)
        // Files loose in the root are the first pair's.
        val loose = root.children().filter { it.isFileOnDisk() }
        if (loose.isNotEmpty() && !dir.exists()) {
            dir.mkdirs()
            loose.forEach { runCatching { it.moveOver(DiskFile(dir, it.getName())) } }
        }
        dir.mkdirs()
        schemaHash = ""
        counts = IntArray(4)
        sessionId = ""
        boot = null
        _state.value = ConfigState()
        load()
    }

    /** Ask the glasses for a bug report and read their configuration out of it; [asked] by the wearer, a full report will do. */
    fun read(asked: Boolean = false) {
        readAsync(asked)
    }

    /** [read], waited for: true once the report came in. A second ask joins the read on its way. */
    suspend fun readNow(): Boolean = readAsync().await()

    /**
     * The configuration, read once if it never was; [onRead] hears the read start. True once there is one. Photos still
     * to come over go first, unless someone [waits] for this.
     */
    suspend fun readOnce(timeoutMs: Long, waits: Boolean = false, onRead: () -> Unit): Boolean {
        if (_state.value.params.isNotEmpty()) return true
        if (_state.value.unserved) return false
        if (!waits) withTimeoutOrNull(BRING_OVER_MS) { combine(media.importing, media.fresh) { importing, fresh -> !importing && fresh.isEmpty() }.first { it } }
        media.importing.first { !it }
        onRead()
        read()
        return withTimeoutOrNull(timeoutMs) { _state.first { it.params.isNotEmpty() } } != null
    }

    private fun readAsync(asked: Boolean = false): Deferred<Boolean> = asking.locked { readOrJoin(asked) }

    private fun readOrJoin(asked: Boolean): Deferred<Boolean> = reading?.takeIf { it.isActive } ?: scope.async {
        // AirShield 16 firmware ignores the lite mode and sends the full report, about 5 MB and many minutes over
        // Bluetooth (#122): read there only when the wearer asks.
        val fullOnly = connection.link?.peerAirshieldVersion == FULL_REPORTS_ONLY
        if (fullOnly && !asked) {
            _state.update { if (it.params.isEmpty()) it.copy(unserved = true) else it }
            return@async false
        }
        if (_state.value.unserved && !fullOnly) {
            if (asked) _state.update { it.copy(note = ConfigNote(ConfigNote.Kind.NOT_READ)) }
            return@async false
        }
        val done = CompletableDeferred<Boolean>().also { waiting = it }
        _state.update { it.copy(busy = if (fullOnly) ConfigBusy.READING_FULL else ConfigBusy.READING, note = null) }
        media.requestBugReport(if (fullOnly) null else LITE_REPORT)
        val got = withTimeoutOrNull(if (fullOnly) FULL_READ_TIMEOUT_MS else READ_TIMEOUT_MS) { done.await() } == true
        waiting = null
        _state.update { it.copy(busy = null, note = if (got) it.note else ConfigNote(ConfigNote.Kind.NOT_READ)) }
        got
    }.also { reading = it }

    /** Write [changes] (param name to value) over the glasses' current values; [unset] go back to the firmware's own. */
    fun apply(changes: Map<String, Any>, unset: Set<String> = emptySet()) {
        scope.launch { send(changes, unset) }
    }

    /** [apply], waited for: null once the glasses have the table, else why it did not go. */
    suspend fun send(changes: Map<String, Any>, unset: Set<String> = emptySet()): String? = write(changes, ConfigNote.Kind.SENT, unset)

    /** The zip [apply] would send for [changes], for checking it by hand. */
    fun preview(changes: Map<String, Any>): Pair<String, ByteArray> = tables(state.value.values + changes)

    private suspend fun write(changes: Map<String, Any>, done: ConfigNote.Kind, unset: Set<String> = emptySet()): String? {
        // A read on its way finishes first: the table goes over what it brings.
        reading?.takeIf { it.isActive }?.await()
        return writes.withLock {
            val s = state.value
            if (s.params.isEmpty()) return@withLock "the glasses' configuration has not been read yet"
            // A param left out of the table runs on the firmware's default.
            val values = s.values - unset + changes
            _state.update { it.copy(busy = ConfigBusy.SENDING, note = null) }
            val startedAt = currentTimeMillis()
            val why = runCatching {
                val (name, zip) = tables(values)
                val sent = CompletableDeferred<String?>()
                connection.submit { mux -> sent.complete(airship.send(mux, NAMESPACE, name, zip)) }
                withTimeoutOrNull(SEND_TIMEOUT_MS) { sent.await() } ?: if (sent.isCompleted) null else "no link or no answer"
            }.getOrElse { it.message ?: it.toString() }
            if (why == null) {
                if (s.baseline == null) {
                    file(BASELINE).put(valuesJson(s.values))
                }
                // First: a report that comes in between must not put its own values back.
                file(LAST_WRITE).put(startedAt.toString())
                file(VALUES).put(valuesJson(values))
                _state.update { it.copy(values = values, baseline = it.baseline ?: s.values, busy = null, note = ConfigNote(done)) }
            } else {
                _state.update { it.copy(busy = null, note = ConfigNote(ConfigNote.Kind.NOT_SENT, why)) }
            }
            why
        }
    }

    private fun file(name: String) = DiskFile(dir, name)

    /** A bug report zip from the glasses: keep its MobileConfig part. */
    private fun take(zip: DiskFile) {
        var found = false
        try {
            val lost = zipEntries(zip, PARTS).let { z ->
                fun bytes(path: String) = z[path]
                // Newer firmware (AirShield 16) keeps the schema flat, in the same format (#178).
                val merged = bytes("mobileconfig/maps/current/merged_params_map_v4_u0.txt")?.let { m ->
                    bytes("mobileconfig/maps/current/merged_params_names_v4_u0.txt")?.let { m to it }
                }
                val (map, names) = merged ?: bytes("mobileconfig/params_map_v4_u0.txt")?.let { m ->
                    bytes("mobileconfig/params_names_v4_u0.txt")?.let { m to it }
                } ?: return
                val values = bytes("mobileconfig/current_mc_values.json")
                val stamp = (bytes("mobileconfig/current_timestamp.txt") ?: bytes(DUMPED_TIMESTAMP))?.decodeToString()?.trim()
                if (values != null) {
                    // One made before the last write and brought over after it would undo that write, here and with the next.
                    if (!beforeLastWrite(stamp)) file(VALUES).putBytes(values)
                    file(REPORTED).putBytes(values)
                } else {
                    file(LAST_WRITE).delete()
                }
                file(MAP).putBytes(map)
                file(NAMES).putBytes(names)
                bytes("mobileconfig/session_info.json")?.let { file(SESSION).putBytes(it) }
                stamp?.let { file(TIMESTAMP).put(it) }
                boot = bytes("settingsservice/boot_session_id")?.let { it.decodeToString().trim() } ?: boot
                values == null
            }
            load()
            _state.update { it.copy(readAt = currentTimeMillis(), boot = boot) }
            found = true
            // A reset leaves the glasses on built-in defaults, without what Meta's servers had set (dynamic photos among
            // it); the last values Visor saw go back.
            if (lost && state.value.values.isNotEmpty()) scope.launch { write(emptyMap(), ConfigNote.Kind.RESENT) }
        } finally {
            waiting?.complete(found)
        }
    }

    // Whether a report is from before the last write. [stamp] is when the glasses last took a table, in their local
    // clock; a report without one counts as new.
    private fun beforeLastWrite(stamp: String?): Boolean {
        val clock = ArchiveClock(STAMP, currentTimeMillis(), local = true)
        val taken = stamp?.let { runCatching { clock.parse(it) }.getOrNull() } ?: return false
        val wrote = file(LAST_WRITE).takeIf { it.isFileOnDisk() }?.text()?.trim()?.toLongOrNull() ?: return false
        return taken < wrote
    }

    private fun load() {
        val map = file(MAP).takeIf { it.isFileOnDisk() } ?: return
        val params = parseMap(map.bytes(), file(NAMES).text())
        sessionId = file(SESSION).takeIf { it.isFileOnDisk() }?.let { f ->
            (Json.parseToJsonElement(f.text()).jsonObject["session_id"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
        }.orEmpty()
        val values = file(VALUES).takeIf { it.isFileOnDisk() }?.let { parseValues(it.text()) }.orEmpty()
        val baseline = file(BASELINE).takeIf { it.isFileOnDisk() }?.let { parseValues(it.text()) }
        val reported = file(REPORTED).takeIf { it.isFileOnDisk() }
        _state.update {
            it.copy(
                values = values, params = params, baseline = baseline, readAt = it.readAt ?: map.lastModified(),
                // Without reported.json, the saved values are the last report's.
                reported = reported?.let { f -> parseValues(f.text()) } ?: values,
                reportedAt = reported?.lastModified() ?: file(VALUES).takeIf { f -> f.isFileOnDisk() }?.lastModified(),
            )
        }
    }

    private fun parseMap(map: ByteArray, namesJson: String): Map<String, McParam> {
        counts = IntArray(4) { map.u16Le(4 + 2 * (3 + it)) }
        schemaHash = CharArray(32) { (map[30 + it].toInt() and 0xFF).let { b -> if (b < 0x80) b.toChar() else '\uFFFD' } }.concatToString()
        val names = HashMap<Long, String>()
        val list = Json.parseToJsonElement(namesJson).jsonArray
        for (i in list.indices) {
            val p = list[i].jsonPrimitive.content.split(':')
            val config = p[0].toLong()
            for (k in 2 until p.size - 1 step 2) names[(config shl 12) or p[k].toLong()] = "${p[1]}.${p[k + 1]}"
        }
        val out = HashMap<String, McParam>()
        var at = 62
        while (at + 8 <= map.size) {
            val x = map.longLe(at)
            at += 8
            val name = names[((x ushr 44) shl 12) or ((x ushr 32) and 0xfff)] ?: continue
            out[name] = McParam(name, ((x ushr 11) and 7).toInt(), ((x ushr 16) and 0xffff).toInt(), x and 0x400L != 0L)
        }
        return out
    }

    /**
     * The archive time in the zip's name. The glasses skip, without a word, any archive whose time is not newer than
     * the last one they took, and they may read the name in their local clock or in UTC. So the time is read in
     * whichever of the two runs ahead, and kept past the last one they reported and the last one Visor sent.
     */
    private fun stamp(): String {
        val now = currentTimeMillis()
        val fmt = ArchiveClock(STAMP, now)
        var at = now
        file(TIMESTAMP).takeIf { it.isFileOnDisk() }?.text()?.trim()?.let { runCatching { fmt.parse(it) }.getOrNull() }?.let { at = maxOf(at, it + STALE_MARGIN_MS) }
        file(LAST_STAMP).takeIf { it.isFileOnDisk() }?.text()?.trim()?.toLongOrNull()?.let { at = maxOf(at, it + 1_000) }
        file(LAST_STAMP).put(at.toString())
        return fmt.format(at)
    }

    /** Both tables for [values] and the zip the glasses take them in. */
    private fun tables(values: Map<String, Any>): Pair<String, ByteArray> {
        // Per table (sessionless, sessioned): bools, int64s, doubles, strings by slot.
        val t = mapOf(true to List(4) { HashMap<Int, Any>() }, false to List(4) { HashMap<Int, Any>() })
        for ((name, v) in values) {
            val p = state.value.params[name] ?: continue
            val kind = when (p.type) {
                1 -> 0.takeIf { v is Boolean }
                2 -> 1.takeIf { v is Long || v is Int }
                4 -> 2.takeIf { v is Number }
                3 -> 3.takeIf { v is String }
                else -> null
            } ?: continue
            t.getValue(p.sessionless)[kind][p.slot] = v
        }
        // The glasses drop a table with no value in it. One Meta never filled gets a test param nothing reads, at the
        // value both the firmware and Meta's server give it.
        for ((filler, value) in FILLERS) {
            val p = state.value.params[filler]?.takeIf { it.type == 1 } ?: continue
            val table = t.getValue(p.sessionless)
            if (table.all { it.isEmpty() }) table[0][p.slot] = value
        }
        // The name must be 88 characters, so it needs a session uuid; a pair Meta never synced has none to report.
        if (sessionId.length != 36) {
            sessionId = Uuid.random().toString()
            file(SESSION).put(buildJsonObject { put("session_id", sessionId) }.toString())
        }
        val name = "${stamp()}_${sessionId}_mobileconfig_params_values.zip"
        val entries = mutableListOf<Pair<String, ByteArray?>>("sessionless.data/" to null, "params.data/" to null)
        for ((sessionless, path) in listOf(true to "sessionless.data/0.mctable", false to "params.data/0.mctable")) {
            val (bools, ints, doubles, strings) = t.getValue(sessionless)
            entries += path to McTable.container(McTable.build(schemaHash, counts, bools, ints, doubles, strings))
        }
        return name to zipOf(entries)
    }

    private fun parseValues(json: String): Map<String, Any> {
        val out = HashMap<String, Any>()
        for (item in Json.parseToJsonElement(json).jsonArray) {
            val e = item as? JsonObject ?: continue
            val source = e["value_source"] as? JsonPrimitive
            if ((source?.intOrNull ?: source?.doubleOrNull?.toInt() ?: -1) != 0) continue
            for ((k, v) in e) {
                if (k == "value_source") continue
                valueOf(v)?.let { out[k] = it }
            }
        }
        return out
    }

    // A value as the tables take it: a boolean, a Long, a Double or a string; anything else is kept as it was read.
    private fun valueOf(v: JsonElement): Any? = when {
        v is JsonNull -> null
        v !is JsonPrimitive -> v
        v.isString -> v.content
        v.booleanOrNull != null -> v.booleanOrNull
        v.content.any { it == '.' || it == 'e' || it == 'E' } -> v.doubleOrNull
        else -> v.content.toLongOrNull() ?: v.doubleOrNull
    }

    private fun valuesJson(values: Map<String, Any>): String = buildJsonArray {
        for ((k, v) in values) {
            add(
                buildJsonObject {
                    put(k, jsonOf(v))
                    put("value_source", 0)
                },
            )
        }
    }.toString()

    // Numbers as org.json wrote them on Android: a whole double as a whole number, which reads back as a Long.
    private fun jsonOf(v: Any): JsonElement = when (v) {
        is JsonElement -> v
        is Boolean -> JsonPrimitive(v)
        is Double, is Float -> (v as Number).toDouble().let { d -> if (d == d.toLong().toDouble()) JsonPrimitive(d.toLong()) else JsonPrimitive(v) }
        is Number -> JsonPrimitive(v)
        else -> JsonPrimitive(v.toString())
    }

    private companion object {
        const val NAMESPACE = "mobileconfig"
        const val VALUES = "values.json"
        const val BASELINE = "baseline.json"
        const val MAP = "params_map.bin"
        const val NAMES = "params_names.json"
        const val SESSION = "session_info.json"
        const val REPORTED = "reported.json"
        const val TIMESTAMP = "current_timestamp.txt"
        const val LAST_STAMP = "last_stamp.txt"
        // When Visor began the last write the glasses took.
        const val LAST_WRITE = "last_write.txt"
        const val NO_PAIR = "none"
        // Where a full report has it.
        const val DUMPED_TIMESTAMP = "dumpstate/FS/data/misc/mobileconfig/current_timestamp.txt"
        // The parts of a bug report the configuration is read from.
        val PARTS = setOf(
            "mobileconfig/maps/current/merged_params_map_v4_u0.txt", "mobileconfig/maps/current/merged_params_names_v4_u0.txt",
            "mobileconfig/params_map_v4_u0.txt", "mobileconfig/params_names_v4_u0.txt", "mobileconfig/current_mc_values.json",
            "mobileconfig/session_info.json", "mobileconfig/current_timestamp.txt", DUMPED_TIMESTAMP, "settingsservice/boot_session_id",
        )
        const val BUG_REPORTER = 7006
        const val NOT_SERVED = 0xC001
        const val STAMP = "MMM-dd-yyyy-HH-mm-ss"
        const val STALE_MARGIN_MS = 15 * 60_000L
        const val READ_TIMEOUT_MS = 10 * 60_000L
        // A full report took 8 to 9 minutes over Bluetooth on one AirShield 16 pair (#180).
        const val FULL_READ_TIMEOUT_MS = 20 * 60_000L
        // Auto-import looks every 15 s, so an import on its way starts well inside this.
        const val BRING_OVER_MS = 2 * 60_000L
        // BugReportParams.mode 1: the lite report, without dumpstate.
        const val LITE_REPORT = 1
        const val FULL_REPORTS_ONLY = 16
        const val SEND_TIMEOUT_MS = 60_000L
        // One sessionless, one sessioned.
        val FILLERS = mapOf("smartglasses_test_config.test_1" to true, "smartglasses_test_config_sessioned.gw_test_1" to false)
    }
}

/**
 * FBMobileConfigTable as the glasses' readers in libmcdeps.so take it: a flatbuffer with the schema
 * hash in field 0, value and meta vectors per type in 1-10, magic 123456 in 15, everything else empty.
 * A meta of 1 means no value; a true bool is 0x80.
 */
internal object McTable {
    private const val SLOTS = 29
    private const val NULL_META = 1
    private const val MAGIC = 123456

    private class Out {
        var b = ByteArray(1 shl 16)
        var n = 0
        fun room(k: Int) {
            if (n + k > b.size) b = b.copyOf(maxOf(b.size * 2, n + k))
        }
        fun byte(v: Int) { room(1); b[n++] = v.toByte() }
        fun zeros(k: Int) { room(k); n += k }
        fun align(a: Int, extra: Int = 0) { while ((n + extra) % a != 0) byte(0) }
        fun i32(v: Int) { room(4); putI32(n, v); n += 4 }
        fun i64(v: Long) { room(8); putI64(n, v); n += 8 }
        fun f64(v: Double) = i64(v.toRawBits())
        fun u16(v: Int) { byte(v and 0xff); byte(v shr 8) }
        fun putI32(at: Int, v: Int) { for (i in 0 until 4) b[at + i] = (v ushr (8 * i)).toByte() }
        fun putI64(at: Int, v: Long) { for (i in 0 until 8) b[at + i] = (v ushr (8 * i)).toByte() }
        fun bytes() = b.copyOf(n)
    }

    fun container(body: ByteArray): ByteArray {
        val size = body.size + 10
        return byteArrayOf(0x3c, 0xf1.toByte(), 1, 8) +
            ByteArray(4) { (size ushr (8 * it)).toByte() } + body + byteArrayOf(0x3c, 0xf1.toByte())
    }

    fun build(hash: String, counts: IntArray, bools: Map<Int, Any>, ints: Map<Int, Any>, doubles: Map<Int, Any>, strings: Map<Int, Any>): ByteArray {
        val (nb, ni, nd, ns) = counts.toList()
        val vectors: Map<Int, Pair<String, List<Any>>> = mapOf(
            1 to ("i8" to List(nb) { if (bools[it] == true) -128 else 0 }),
            2 to ("i32" to List(nb) { if (it in bools) 0 else NULL_META }),
            3 to ("i64" to List(ni) { (ints[it] as? Number)?.toLong() ?: 0L }),
            4 to ("i32" to List(ni) { if (it in ints) 0 else NULL_META }),
            5 to ("i32" to emptyList()), 6 to ("i32" to emptyList()),
            7 to ("f64" to List(nd) { (doubles[it] as? Number)?.toDouble() ?: 0.0 }),
            8 to ("i32" to List(nd) { if (it in doubles) 0 else NULL_META }),
            9 to ("str" to List(ns) { strings[it] as? String ?: "" }),
            10 to ("i32" to List(ns) { if (it in strings) 0 else NULL_META }),
            11 to ("str" to emptyList()), 14 to ("tab" to emptyList()), 17 to ("tab" to emptyList()),
            18 to ("i32" to emptyList()), 19 to ("str" to emptyList()),
            23 to ("i32" to emptyList()), 24 to ("i32" to emptyList()), 25 to ("i32" to emptyList()), 26 to ("i32" to emptyList()),
        )
        val texts = mapOf(0 to hash, 20 to "", 21 to "", 28 to "")
        val scalars = mapOf(12 to ("i32" to 0L), 15 to ("i32" to MAGIC.toLong()), 16 to ("i64" to 0L), 22 to ("i32" to 0L), 27 to ("i32" to 0L))

        // Table layout: soffset, then the fields in slot order, 8-byte scalars aligned.
        val layout = ArrayList<Triple<Int, Int, String>>()
        var off = 4
        for (slot in 0 until SLOTS) {
            if (slot == 13) continue
            val kind = scalars[slot]?.first
            if (kind == "i64") {
                off = (off + 7) / 8 * 8
                layout += Triple(slot, off, "i64")
                off += 8
            } else {
                layout += Triple(slot, off, kind ?: "ref")
                off += 4
            }
        }
        val tableSize = (off + 7) / 8 * 8

        val out = Out()
        out.zeros(8)
        val vtPos = out.n
        val vt = IntArray(SLOTS)
        for ((slot, o, _) in layout) vt[slot] = o
        out.u16(4 + 2 * SLOTS)
        out.u16(tableSize)
        vt.forEach { out.u16(it) }
        out.align(8)
        val tablePos = out.n
        out.zeros(tableSize)
        out.putI32(0, tablePos)
        "MCTB".forEachIndexed { i, c -> out.b[4 + i] = c.code.toByte() }
        out.putI32(tablePos, tablePos - vtPos)

        fun string(s: String): Int {
            out.align(4)
            val p = out.n
            val raw = s.encodeToByteArray()
            out.i32(raw.size)
            raw.forEach { out.byte(it.toInt()) }
            out.byte(0)
            return p
        }

        fun vector(kind: String, items: List<Any>): Int {
            if (kind == "i64" || kind == "f64") out.align(8, 4) else out.align(4)
            val p = out.n
            out.i32(items.size)
            when (kind) {
                "i8" -> items.forEach { out.byte(it as Int) }
                "i32" -> items.forEach { out.i32(it as Int) }
                "i64" -> items.forEach { out.i64(it as Long) }
                "f64" -> items.forEach { out.f64(it as Double) }
                "str" -> {
                    val slots = out.n
                    out.zeros(4 * items.size)
                    items.forEachIndexed { i, s -> val sp = string(s as String); out.putI32(slots + 4 * i, sp - (slots + 4 * i)) }
                }
            }
            return p
        }

        for ((slot, o, _) in layout) {
            val at = tablePos + o
            val scalar = scalars[slot]
            when {
                scalar != null -> if (scalar.first == "i64") out.putI64(at, scalar.second) else out.putI32(at, scalar.second.toInt())
                slot in texts -> out.putI32(at, string(texts.getValue(slot)) - at)
                else -> {
                    val (kind, items) = vectors.getValue(slot)
                    out.putI32(at, vector(kind, items) - at)
                }
            }
        }
        out.align(4)
        return out.bytes()
    }
}

/** The parts named in [paths] of the zip [file], each whole; a part it lacks is left out. Throws on a file that is no zip. */
internal expect fun zipEntries(file: DiskFile, paths: Set<String>): Map<String, ByteArray>

/** A zip of [entries] in order, each a folder when it has no bytes. */
internal expect fun zipOf(entries: List<Pair<String, ByteArray?>>): ByteArray

/** Dates written as [pattern] in the phone's own zone when it runs ahead of UTC at [now] or with [local], in UTC otherwise. */
internal expect class ArchiveClock(pattern: String, now: Long, local: Boolean = false) {
    fun format(at: Long): String
    fun parse(text: String): Long?
}

private fun DiskFile.isFileOnDisk(): Boolean = exists() && !isDirectory()

private fun ByteArray.u16Le(at: Int): Int = (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)
