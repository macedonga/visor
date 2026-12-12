package com.macedonga.visor.core.media

import java.io.ByteArrayOutputStream
import java.io.File
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * The assistant camera correction, worked out from one bug report and nothing else.
 *
 * Meta's firmware leaves `assistant_on_sn.mmai_onframe_killswitch` on. If a report shows that switch present and
 * true, the correction writes the glasses' own table pair back with only that value byte cleared: the schema, the
 * other slots and every metadata word stay exactly as the glasses sent them. Nothing is rebuilt from values, so
 * nothing else can change with it.
 *
 * This file is free of Android types and neither asks for reports nor sends anything; the caller does both. A
 * report is read whole: either the merged v4 schema pair or the flat pair a full report carries, never a mix.
 */
object CameraCorrection {
    const val FLAG = "assistant_on_sn.mmai_onframe_killswitch"
    const val NAMESPACE = "mobileconfig"

    private const val SESSIONLESS = "mobileconfig/sessionless.data/0.mctable"
    private const val SESSIONED = "mobileconfig/sessioned.data/0.mctable"
    private const val SESSION = "mobileconfig/session_info.json"
    private const val TIMESTAMP = "mobileconfig/current_timestamp.txt"
    private const val VALUES = "mobileconfig/current_mc_values.json"
    private const val BOARD = "dumpstate/dumpstate_board.txt"
    private val MERGED = "mobileconfig/maps/current/merged_params_map_v4_u0.txt" to
        "mobileconfig/maps/current/merged_params_names_v4_u0.txt"
    private val FLAT = "mobileconfig/params_map_v4_u0.txt" to "mobileconfig/params_names_v4_u0.txt"

    // What the glasses' own writer and reader use: a container, a table, and the true Boolean's byte.
    private val CONTAINER = byteArrayOf(0x3C, 0xF1.toByte(), 0x01, 0x08)
    private const val TABLE_MAGIC = 123456
    private const val BOOL_TRUE = 0x80
    private const val BOOL_FALSE = 0x00

    private const val STAMP = "MMM-dd-yyyy-HH-mm-ss"
    private const val NAME_LENGTH = 88
    private const val STALE_MARGIN_MS = 15 * 60_000L
    // How far a report's own clock may sit from the phone's when the two are compared.
    private const val FRESH_SKEW_MS = 5 * 60_000L
    private const val EARLIEST = 1_577_836_800_000L
    private const val LATEST = 4_102_444_800_000L
    private val SESSION_ID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    /** The parts of one report this reads, kept as the glasses sent them so a rollback can resend them. */
    class Loaded internal constructor(
        val sessionless: ByteArray,
        val sessioned: ByteArray,
        val session: String,
        val serial: String,
        val reportedAt: Long,
        internal val flag: Boolean?,
        internal val params: Map<String, McParam>,
        internal val schemaHash: String,
        internal val counts: IntArray,
    )

    sealed class Read {
        class Ok(val report: Loaded) : Read()
        class Refused(val why: String) : Read()
    }

    sealed class Correction {
        /** The report names no such switch: another firmware, or one Meta has not shipped here. */
        object NotPresent : Correction()

        /** The switch is in the schema, but the glasses hold no value for it. */
        object Absent : Correction()

        /** Already off, which is also what the check says after a correction and a restart. */
        object AlreadyOff : Correction()

        /** The archive to send, named as the glasses' writer names it, and the stamp it carries. */
        class Change(val name: String, val zip: ByteArray, val stamp: Long) : Correction()

        class Refused(val why: String) : Correction()
    }

    /** Reads the schema pair and the table pair out of one report, refusing anything that is not whole. */
    fun read(zip: File, notBefore: Long? = null): Read = try {
        ZipFile(zip).use { z ->
            val pair = pair(z) ?: return Read.Refused("the report has no complete v4 schema pair")
            val map = z.entry(pair.first) ?: return Read.Refused("the schema map is missing")
            val names = z.entry(pair.second) ?: return Read.Refused("the schema names are missing")
            val sessionless = z.entry(SESSIONLESS) ?: return Read.Refused("the sessionless table is missing")
            val sessioned = z.entry(SESSIONED) ?: return Read.Refused("the sessioned table is missing")
            val session = z.session() ?: return Read.Refused("the report names no session")
            val reportedAt = z.reportedAt() ?: return Read.Refused("the report carries no usable timestamp")
            val serial = z.serial() ?: return Read.Refused("the report names no device serial")
            // A report made before this check is somebody else's, however alike the pair: refuse rather than send it.
            if (notBefore != null) {
                val made = z.generatedAt() ?: return Read.Refused("the report names no time it was made")
                // Both ends: not before this check (past the clock skew) and not in the future (past the same skew).
                val lower = notBefore - FRESH_SKEW_MS
                val upper = System.currentTimeMillis() + FRESH_SKEW_MS
                if (made.none { it in lower..upper }) return Read.Refused("the report was made outside this check")
            }
            val schema = schema(map, names) ?: return Read.Refused("the report's schema does not parse")
            for ((name, bytes) in listOf("sessionless" to sessionless, "sessioned" to sessioned)) {
                val table = Table(bytes) ?: return Read.Refused("the $name table does not parse")
                if (table.hash != schema.hash) return Read.Refused("the $name table is from another schema")
                if (!table.counts.contentEquals(schema.counts)) return Read.Refused("the $name table's counts are not the schema's")
            }
            Read.Ok(Loaded(sessionless, sessioned, session, serial, reportedAt, z.flag(), schema.params, schema.hash, schema.counts))
        }
    } catch (error: Exception) {
        Read.Refused("the report is not a readable zip")
    }

    /**
     * What to change, if anything: only a switch the report's schema names as a sessioned Boolean, whose slot is
     * inside the table, whose metadata says it has a value, and whose value byte is exactly true. The archive
     * carries the glasses' sessionless table untouched and the sessioned one with that one byte cleared.
     */
    fun correct(report: Loaded, now: Long = System.currentTimeMillis(), lastStamp: Long? = null): Correction {
        val switch = report.params[FLAG] ?: return Correction.NotPresent
        if (switch.type != 1 || switch.sessionless) return Correction.Refused("the switch is not a sessioned Boolean")
        if (switch.slot >= report.counts[0]) return Correction.Refused("the switch's slot is outside the schema")
        val table = Table(report.sessioned) ?: return Correction.Refused("the sessioned table does not parse")
        when (table.value(switch.slot)) {
            Value.Absent -> return Correction.Absent
            Value.False -> return if (report.flag == false) Correction.AlreadyOff else Correction.Refused("the report's values disagree with its table")
            Value.Other -> return Correction.Refused("the switch's value byte is not the one this writes")
            Value.True -> if (report.flag != true) return Correction.Refused("the report's values disagree with its table")
        }
        val offset = table.boolOffset(switch.slot) ?: return Correction.Refused("the switch has no value byte")
        val cleared = table.cleared(switch.slot) ?: return Correction.Refused("the switch's value byte cannot be cleared")
        // Exactly the one byte, and the result is still the glasses' own table: nothing else can ride along.
        if (differing(report.sessioned, cleared) != listOf(offset)) {
            return Correction.Refused("the correction touched more than the switch")
        }
        val after = Table(cleared) ?: return Correction.Refused("the corrected table does not parse")
        if (after.hash != report.schemaHash || !after.counts.contentEquals(report.counts)) {
            return Correction.Refused("the corrected table is no longer the glasses' own")
        }
        if (after.value(switch.slot) != Value.False) return Correction.Refused("the switch did not clear")
        val at = stamp(report.reportedAt, now, lastStamp) ?: return Correction.Refused("the archive cannot be stamped")
        val name = "${format(at)}_${report.session}_mobileconfig_params_values.zip"
        if (name.length != NAME_LENGTH) return Correction.Refused("the archive name is not the length the glasses expect")
        return Correction.Change(name, archive(report.sessionless, cleared), at)
    }

    private enum class Value { True, False, Absent, Other }

    /** The stamp: after the glasses' last and ours, inside the range four-digit years can name. */
    private fun stamp(reportedAt: Long, now: Long, lastStamp: Long?): Long? {
        if (reportedAt !in EARLIEST..LATEST) return null
        var at = maxOf(now, reportedAt + STALE_MARGIN_MS)
        if (at !in EARLIEST..LATEST) return null
        if (lastStamp != null) {
            if (lastStamp !in EARLIEST..LATEST) return null
            at = maxOf(at, lastStamp + 1_000)
        }
        return at.takeIf { it in EARLIEST..LATEST }
    }

    private fun format(at: Long): String {
        val fmt = SimpleDateFormat(STAMP, Locale.US).apply { isLenient = false }
        val local = TimeZone.getDefault()
        // As the writer: the glasses may read the name in their clock or in UTC, so use whichever runs ahead.
        fmt.timeZone = if (local.getOffset(at) > 0) local else TimeZone.getTimeZone("UTC")
        return fmt.format(Date(at))
    }

    /** The upload the glasses take: the writer's layout, the sessionless table here and the sessioned one there. */
    private fun archive(sessionless: ByteArray, sessioned: ByteArray): ByteArray =
        ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { z ->
                z.putNextEntry(ZipEntry("sessionless.data/")); z.closeEntry()
                z.putNextEntry(ZipEntry("params.data/")); z.closeEntry()
                z.putNextEntry(ZipEntry("sessionless.data/0.mctable")); z.write(sessionless); z.closeEntry()
                z.putNextEntry(ZipEntry("params.data/0.mctable")); z.write(sessioned); z.closeEntry()
            }
        }.toByteArray()

    private fun differing(a: ByteArray, b: ByteArray): List<Int> {
        if (a.size != b.size) return listOf(-1)
        return a.indices.filter { a[it] != b[it] }
    }

    /** The complete schema pair: the merged one first, then the flat one a full report carries, never a mix. */
    private fun pair(z: ZipFile): Pair<String, String>? {
        for (pair in listOf(MERGED, FLAT)) {
            if (z.getEntry(pair.first) != null && z.getEntry(pair.second) != null) return pair
        }
        return null
    }

    private fun ZipFile.entry(name: String): ByteArray? =
        getEntry(name)?.let { e -> getInputStream(e).use { it.readBytes() } }

    private fun ZipFile.session(): String? {
        val text = entry(SESSION)?.let { String(it) } ?: return null
        val id = runCatching { JSONObject(text).optString("session_id") }.getOrNull().orEmpty()
        return id.takeIf { SESSION_ID.matches(it) }
    }

    /** The switch as the report's own values list it, which must agree with the table's bit before anything is sent. */
    private fun ZipFile.flag(): Boolean? {
        val text = entry(VALUES)?.let { String(it) } ?: return null
        val list = runCatching { JSONArray(text) }.getOrNull() ?: return null
        for (i in 0 until list.length()) {
            val entry = runCatching { list.getJSONObject(i) }.getOrNull() ?: continue
            if (entry.optInt("value_source", -1) != 0 || !entry.has(FLAG)) continue
            return entry.opt(FLAG) as? Boolean
        }
        return null
    }

    /** When the glasses made the report, from its name, read in either their clock or UTC; null when it names no time. */
    fun madeAt(zip: File): List<Long>? = runCatching { ZipFile(zip).use { it.generatedAt() } }.getOrNull()

    /** When the glasses made the report, from the name they gave it, in either their clock or UTC. */
    private fun ZipFile.generatedAt(): List<Long>? {
        val name = entries().asSequence().map { it.name }
            .firstOrNull { it.startsWith("dumpstate/bugreport-") && it.endsWith(".txt") } ?: return null
        val text = Regex("(\\d{4})-(\\d{2})-(\\d{2})-(\\d{2})-(\\d{2})-(\\d{2})\\.txt$").find(name)
            ?.groupValues?.drop(1)?.joinToString("-") ?: return null
        val local = TimeZone.getDefault()
        val zones = listOfNotNull(TimeZone.getTimeZone(local.getID()), TimeZone.getTimeZone("UTC")).distinctBy { it.id }
        return zones.mapNotNull { zone ->
            val fmt = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.US).apply { isLenient = false; timeZone = zone }
            val position = ParsePosition(0)
            val parsed = fmt.parse(text, position) ?: return@mapNotNull null
            if (position.index != text.length) return@mapNotNull null
            parsed.time.takeIf { it in EARLIEST..LATEST }
        }.takeIf { it.isNotEmpty() }
    }

    /** The serial the glasses put in their own report: the board's boot line, or the report's property dump. */
    private fun ZipFile.serial(): String? {
        entry(BOARD)?.let { String(it) }?.let(::serialIn)?.let { return it }
        val text = entries().asSequence().map { it.name }
            .firstOrNull { it.startsWith("dumpstate/bugreport-") && it.endsWith(".txt") } ?: return null
        return entry(text)?.let { String(it) }?.let(::serialIn)
    }

    private fun serialIn(text: String): String? {
        val value = Regex("androidboot\\.serialno\\s*=\\s*\"([^\"]+)\"").find(text)?.groupValues?.get(1)
            ?: Regex("^\\[ro\\.serialno\\]:\\s*\\[(.+)]\\s*$", RegexOption.MULTILINE).find(text)?.groupValues?.get(1)
            ?: return null
        val serial = value.trim()
        return serial.takeIf { it.length in 6..40 && it.none(Char::isWhitespace) }
    }

    private fun ZipFile.reportedAt(): Long? {
        val text = entry(TIMESTAMP)?.let { String(it).trim() } ?: return null
        val fmt = SimpleDateFormat(STAMP, Locale.US).apply { isLenient = false }
        val local = TimeZone.getDefault()
        fmt.timeZone = if (local.getOffset(System.currentTimeMillis()) > 0) local else TimeZone.getTimeZone("UTC")
        // The whole string, and back to the same characters: a prefix or a short form is not the glasses' stamp.
        val position = ParsePosition(0)
        val parsed = fmt.parse(text, position) ?: return null
        if (position.index != text.length || fmt.format(parsed) != text) return null
        return parsed.time.takeIf { it in EARLIEST..LATEST }
    }

    private class Schema(val hash: String, val counts: IntArray, val params: Map<String, McParam>)

    /** The flat parameter map: the hash at 30, the counts from 6, then one 8-byte record per parameter. */
    private fun schema(map: ByteArray, names: ByteArray): Schema? {
        if (map.size < 62 || (map.size - 62) % 8 != 0) return null
        val hash = String(map, 30, 32, Charsets.US_ASCII)
        if (!hash.all { it in '0'..'9' || it in 'a'..'f' }) return null
        val counts = IntArray(4) { u16(map, 4 + 2 * (3 + it)) }
        val listed = runCatching { JSONArray(String(names)) }.getOrNull() ?: return null
        val keyed = HashMap<Long, String>()
        for (i in 0 until listed.length()) {
            val parts = runCatching { listed.getString(i) }.getOrNull()?.split(':') ?: continue
            val config = parts.getOrNull(0)?.toLongOrNull() ?: continue
            var k = 2
            while (k + 1 < parts.size) {
                val slot = parts[k].toLongOrNull() ?: break
                // A schema that names one key twice is not one to write from.
                if (keyed.put((config shl 12) or slot, "${parts[1]}.${parts[k + 1]}") != null) return null
                k += 2
            }
        }
        val params = HashMap<String, McParam>()
        var at = 62
        while (at + 8 <= map.size) {
            val x = u64(map, at)
            at += 8
            val name = keyed[((x ushr 44) shl 12) or ((x ushr 32) and 0xfff)] ?: continue
            // Two records for one name would leave the switch's slot ambiguous, so such a schema is refused.
            if (params.put(name, McParam(name, ((x ushr 11) and 7).toInt(), ((x ushr 16) and 0xffff).toInt(), x and 0x400L != 0L)) != null) return null
        }
        return Schema(hash, counts, params)
    }

    private fun u16(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8)

    private fun i32(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8) or
            ((bytes[at + 2].toInt() and 0xff) shl 16) or (bytes[at + 3].toInt() shl 24)

    private fun u32(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8) or
            ((bytes[at + 2].toInt() and 0xff) shl 16) or ((bytes[at + 3].toInt() and 0xff) shl 24)

    private fun u64(bytes: ByteArray, at: Int): Long {
        var value = 0L
        for (i in 7 downTo 0) value = (value shl 8) or (bytes[at + i].toLong() and 0xff)
        return value
    }

    /**
     * The glasses' mctable as their reader takes it: a container around a flatbuffer table whose first field is the
     * schema hash and whose first two vectors are the Booleans' value bytes and their metadata words. Every offset
     * is bounds-checked, so a table that is not the one expected is refused rather than edited.
     */
    private class Table private constructor(
        private val bytes: ByteArray,
        private val body: ByteArray,
        private val root: Int,
        private val fields: IntArray,
        val hash: String,
        val counts: IntArray,
    ) {
        fun boolOffset(slot: Int): Int? {
            val vector = vector(body, root, fields, 1, 1) ?: return null
            return if (slot < vector.second) 8 + vector.first + slot else null
        }

        fun value(slot: Int): Value {
            val bools = vector(body, root, fields, 1, 1) ?: return Value.Absent
            val metas = vector(body, root, fields, 2, 4) ?: return Value.Absent
            if (slot >= bools.second || slot >= metas.second) return Value.Absent
            if ((u32(body, metas.first + slot * 4) and 1) != 0) return Value.Absent
            return when (body[bools.first + slot].toInt() and 0xff) {
                BOOL_TRUE -> Value.True
                BOOL_FALSE -> Value.False
                else -> Value.Other
            }
        }

        /** The whole table with this Boolean's value byte cleared, or null when it is not the expected true byte. */
        fun cleared(slot: Int): ByteArray? {
            val bools = vector(body, root, fields, 1, 1) ?: return null
            if (slot >= bools.second) return null
            if ((body[bools.first + slot].toInt() and 0xff) != BOOL_TRUE) return null
            return bytes.copyOf().also { it[8 + bools.first + slot] = BOOL_FALSE.toByte() }
        }

        companion object {
            operator fun invoke(bytes: ByteArray): Table? {
                if (bytes.size < 14) return null
                if (!bytes.copyOfRange(0, 4).contentEquals(CONTAINER)) return null
                if (u32(bytes, 4) != bytes.size) return null
                if (bytes[bytes.size - 2] != CONTAINER[0] || bytes[bytes.size - 1] != CONTAINER[1]) return null
                val body = bytes.copyOfRange(8, bytes.size - 2)
                if (body.size < 8) return null
                val root = u32(body, 0)
                if (root < 0 || root + 4 > body.size) return null
                val vtable = root - i32(body, root)
                if (vtable < 0 || vtable + 4 > body.size) return null
                val vsize = u16(body, vtable)
                if (vsize < 4 || vsize % 2 != 0 || vtable + vsize > body.size) return null
                val slots = (vsize - 4) / 2
                if (slots > 64) return null
                val fields = IntArray(slots) { u16(body, vtable + 4 + 2 * it) }
                val hash = string(body, root, fields, 0) ?: return null
                if (hash.length != 32 || !hash.all { it in '0'..'9' || it in 'a'..'f' }) return null
                val magic = fields.getOrNull(15)?.takeIf { it != 0 }?.let { root + it } ?: return null
                if (magic + 4 > body.size || u32(body, magic) != TABLE_MAGIC) return null
                val counts = intArrayOf(
                    vector(body, root, fields, 1, 1)?.second ?: return null,
                    vector(body, root, fields, 3, 8)?.second ?: return null,
                    vector(body, root, fields, 7, 8)?.second ?: return null,
                    vector(body, root, fields, 9, 4)?.second ?: return null,
                )
                if (vector(body, root, fields, 2, 4) == null) return null
                return Table(bytes, body, root, fields, hash, counts)
            }

            private fun string(body: ByteArray, root: Int, fields: IntArray, slot: Int): String? {
                val off = fields.getOrNull(slot)?.takeIf { it != 0 } ?: return null
                val at = root + off
                if (at + 4 > body.size) return null
                val start = at + u32(body, at)
                if (start < 0 || start + 4 > body.size) return null
                val length = u32(body, start)
                if (length < 0 || start + 4 + length > body.size) return null
                return String(body, start + 4, length, Charsets.UTF_8)
            }

            /** A vector's first byte and its length in elements, bounds-checked. */
            fun vector(body: ByteArray, root: Int, fields: IntArray, slot: Int, size: Int): Pair<Int, Int>? {
                val off = fields.getOrNull(slot)?.takeIf { it != 0 } ?: return null
                val at = root + off
                if (at + 4 > body.size) return null
                val start = at + u32(body, at)
                if (start < 0 || start + 4 > body.size) return null
                val count = u32(body, start)
                val data = start + 4
                if (count < 0 || data + count.toLong() * size > body.size) return null
                return data to count
            }
        }
    }
}
