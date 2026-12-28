package com.macedonga.visor.core.assistant

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// org.json's objects and arrays as Android has them, over kotlinx's parser: the same kinds of value (String, Boolean,
// Int, Long, Double, object, array), the same coercions and the same text out. The parser is the stricter of the two:
// text after the value, a comment or a trailing comma is refused here.

/** JSON's null as a value: org.json's JSONObject.NULL. */
internal actual val jsonNull: Any get() = JsonNothing

internal object JsonNothing {
    override fun equals(other: Any?): Boolean = other == null || other === this
    override fun hashCode(): Int = 0
    override fun toString(): String = "null"
}

actual class JSONObject actual constructor() {
    internal val values = LinkedHashMap<String, Any>()

    actual constructor(json: String) : this() {
        values.putAll((parse(json) as? JSONObject ?: bad("no JSON object: ${json.take(40)}")).values)
    }

    internal constructor(from: Map<*, *>) : this() {
        for ((name, value) in from) values[name as String] = wrap(value)
    }

    actual fun put(name: String, value: Any?): JSONObject {
        if (value == null) values.remove(name) else values[name] = checked(value)
        return this
    }

    actual fun put(name: String, value: Boolean): JSONObject = put(name, value as Any?)
    actual fun put(name: String, value: Int): JSONObject = put(name, value as Any?)
    actual fun put(name: String, value: Long): JSONObject = put(name, value as Any?)
    actual fun put(name: String, value: Double): JSONObject = put(name, value as Any?)

    actual fun get(name: String): Any = values[name] ?: bad("no value for $name")
    actual fun getString(name: String): String = get(name).toString()
    actual fun getBoolean(name: String): Boolean = truth(get(name)) ?: bad("$name is no boolean")
    actual fun getInt(name: String): Int = int(get(name)) ?: bad("$name is no int")
    actual fun getLong(name: String): Long = long(get(name)) ?: bad("$name is no long")
    actual fun getJSONObject(name: String): JSONObject = get(name) as? JSONObject ?: bad("$name is no object")
    actual fun getJSONArray(name: String): JSONArray = get(name) as? JSONArray ?: bad("$name is no array")

    actual fun opt(name: String): Any? = values[name]
    actual fun optString(name: String): String = optString(name, "")

    // As org.json: a JSON null reads as the word "null".
    actual fun optString(name: String, fallback: String): String = values[name]?.toString() ?: fallback
    actual fun optBoolean(name: String): Boolean = optBoolean(name, false)
    actual fun optBoolean(name: String, fallback: Boolean): Boolean = values[name]?.let(::truth) ?: fallback
    actual fun optInt(name: String): Int = optInt(name, 0)
    actual fun optInt(name: String, fallback: Int): Int = values[name]?.let(::int) ?: fallback
    actual fun optLong(name: String): Long = optLong(name, 0L)
    actual fun optLong(name: String, fallback: Long): Long = values[name]?.let(::long) ?: fallback
    actual fun optJSONObject(name: String): JSONObject? = values[name] as? JSONObject
    actual fun optJSONArray(name: String): JSONArray? = values[name] as? JSONArray

    actual fun has(name: String): Boolean = name in values
    actual fun isNull(name: String): Boolean = values[name].let { it == null || it === JsonNothing }
    actual fun remove(name: String): Any? = values.remove(name)
    actual fun keys(): Iterator<String> = values.keys.iterator()
    actual fun length(): Int = values.size

    override fun toString(): String = StringBuilder().also { write(it, this) }.toString()
}

actual class JSONArray actual constructor() {
    internal val values = ArrayList<Any?>()

    actual constructor(json: String) : this() {
        values.addAll((parse(json) as? JSONArray ?: bad("no JSON array: ${json.take(40)}")).values)
    }

    actual constructor(copyFrom: Collection<*>) : this() {
        copyFrom.forEach { values += wrap(it) }
    }

    actual fun put(value: Any?): JSONArray {
        values += value?.let(::checked)
        return this
    }

    actual fun put(value: Boolean): JSONArray = put(value as Any?)
    actual fun put(value: Int): JSONArray = put(value as Any?)
    actual fun put(value: Long): JSONArray = put(value as Any?)
    actual fun put(value: Double): JSONArray = put(value as Any?)

    actual fun get(index: Int): Any = values.getOrNull(index) ?: bad("no value at $index")
    actual fun getString(index: Int): String = get(index).toString()
    actual fun getInt(index: Int): Int = int(get(index)) ?: bad("the value at $index is no int")
    actual fun getJSONObject(index: Int): JSONObject = get(index) as? JSONObject ?: bad("the value at $index is no object")

    actual fun opt(index: Int): Any? = values.getOrNull(index)
    actual fun optString(index: Int): String = values.getOrNull(index)?.toString() ?: ""
    actual fun optJSONObject(index: Int): JSONObject? = values.getOrNull(index) as? JSONObject

    actual fun length(): Int = values.size

    override fun toString(): String = StringBuilder().also { write(it, this) }.toString()
}

private fun bad(message: String): Nothing = throw IllegalArgumentException(message)

private fun checked(value: Any): Any {
    if ((value is Double && !value.isFinite()) || (value is Float && !value.isFinite())) bad("no JSON number: $value")
    return value
}

// What a collection's element becomes inside an object or an array.
private fun wrap(value: Any?): Any = when (value) {
    null -> JsonNothing
    is Collection<*> -> JSONArray(value)
    is Array<*> -> JSONArray(value.asList())
    is Map<*, *> -> JSONObject(value)
    else -> value
}

private fun truth(value: Any): Boolean? = when {
    value is Boolean -> value
    value is String && value.equals("true", ignoreCase = true) -> true
    value is String && value.equals("false", ignoreCase = true) -> false
    else -> null
}

private fun int(value: Any): Int? = when (value) {
    is Number -> value.toInt()
    is String -> value.toDoubleOrNull()?.toInt()
    else -> null
}

private fun long(value: Any): Long? = when (value) {
    is Number -> value.toLong()
    is String -> value.toDoubleOrNull()?.toLong()
    else -> null
}

private val reader = Json { isLenient = true }

private fun parse(json: String): Any = unwrap(reader.parseToJsonElement(json))

private fun unwrap(element: JsonElement): Any = when (element) {
    is JsonNull -> JsonNothing
    is JsonObject -> JSONObject().also { o -> element.forEach { (name, value) -> o.values[name] = unwrap(value) } }
    is JsonArray -> JSONArray().also { a -> element.forEach { a.values += unwrap(it) } }
    is JsonPrimitive -> when {
        element.isString -> element.content
        element.content == "true" -> true
        element.content == "false" -> false
        // A whole number is an Int when it fits, as org.json reads it.
        else -> element.content.toLongOrNull()?.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else it }
            ?: element.content.toDoubleOrNull() ?: element.content
    }
}

private fun write(out: StringBuilder, value: Any?) {
    when (value) {
        null, is JsonNothing -> out.append("null")
        is JSONObject -> {
            out.append('{')
            var first = true
            for ((name, member) in value.values) {
                if (!first) out.append(',')
                first = false
                quote(out, name)
                out.append(':')
                write(out, member)
            }
            out.append('}')
        }
        is JSONArray -> {
            out.append('[')
            value.values.forEachIndexed { i, member ->
                if (i > 0) out.append(',')
                write(out, member)
            }
            out.append(']')
        }
        is Boolean -> out.append(value.toString())
        is Number -> out.append(number(value))
        else -> quote(out, value.toString())
    }
}

// As org.json: a whole double is written without its ".0".
private fun number(value: Number): String {
    val double = value.toDouble()
    if (value is Double && double == 0.0 && 1 / double < 0) return "-0"
    val long = value.toLong()
    return if (double == long.toDouble()) long.toString() else value.toString()
}

// As org.json: the slash is escaped too.
private fun quote(out: StringBuilder, text: String) {
    out.append('"')
    for (c in text) {
        when (c) {
            '"', '\\', '/' -> out.append('\\').append(c)
            '\t' -> out.append("\\t")
            '\b' -> out.append("\\b")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\u000C' -> out.append("\\f")
            else -> if (c.code <= 0x1F) out.append("\\u").append(c.code.toString(16).padStart(4, '0')) else out.append(c)
        }
    }
    out.append('"')
}
