package com.macedonga.visor.core.assistant

// JSON as org.json reads and writes it, which the model's clients, the tools and the diary are written with. On
// Android these are that library's own classes, so every request and every file is what it was. On an iPhone they are
// the same methods over kotlinx's parser (Json.ios.kt).

expect class JSONObject() {
    /** Throws when [json] is not an object. */
    constructor(json: String)

    /** A null [value] takes the name out. */
    fun put(name: String, value: Any?): JSONObject
    fun put(name: String, value: Boolean): JSONObject
    fun put(name: String, value: Int): JSONObject
    fun put(name: String, value: Long): JSONObject
    fun put(name: String, value: Double): JSONObject

    /** The get methods throw when the name is missing or its value is of another kind; the opt methods give a fallback. */
    fun get(name: String): Any
    fun getString(name: String): String
    fun getBoolean(name: String): Boolean
    fun getInt(name: String): Int
    fun getLong(name: String): Long
    fun getJSONObject(name: String): JSONObject
    fun getJSONArray(name: String): JSONArray

    fun opt(name: String): Any?
    fun optString(name: String): String
    fun optString(name: String, fallback: String): String
    fun optBoolean(name: String): Boolean
    fun optBoolean(name: String, fallback: Boolean): Boolean
    fun optInt(name: String): Int
    fun optInt(name: String, fallback: Int): Int
    fun optLong(name: String): Long
    fun optLong(name: String, fallback: Long): Long
    fun optJSONObject(name: String): JSONObject?
    fun optJSONArray(name: String): JSONArray?

    fun has(name: String): Boolean
    fun isNull(name: String): Boolean
    fun remove(name: String): Any?
    fun keys(): Iterator<String>
    fun length(): Int
}

expect class JSONArray() {
    /** Throws when [json] is not an array. */
    constructor(json: String)
    constructor(copyFrom: Collection<*>)

    fun put(value: Any?): JSONArray
    fun put(value: Boolean): JSONArray
    fun put(value: Int): JSONArray
    fun put(value: Long): JSONArray
    fun put(value: Double): JSONArray

    fun get(index: Int): Any
    fun getString(index: Int): String
    fun getInt(index: Int): Int
    fun getJSONObject(index: Int): JSONObject

    fun opt(index: Int): Any?
    fun optString(index: Int): String
    fun optJSONObject(index: Int): JSONObject?

    fun length(): Int
}

/** JSON null as a stored value, the same on Android and iPhone. */
internal expect val jsonNull: Any

/** A JSON array's elements as objects. Throws if one is not an object. */
internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

/** A JSON array's elements as strings. */
internal fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
