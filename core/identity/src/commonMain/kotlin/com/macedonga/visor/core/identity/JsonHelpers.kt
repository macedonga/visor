package com.macedonga.visor.core.identity

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** A JSON string or number as text, or null when absent. */
internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** [text], with a blank value as null. */
internal fun JsonObject.nonBlank(key: String): String? = text(key)?.takeIf { it.isNotBlank() }

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.path(vararg keys: String): JsonObject? = keys.fold(this as JsonObject?) { o, k -> o?.obj(k) }

/** A number Meta sends as a number or as its text. */
internal fun JsonObject.number(key: String): Long? =
    (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }
