package com.macedonga.visor.core.settings

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** How a setting is shown and what it accepts, from the firmware and Meta app mapping in settings_ui.json. */
data class SettingSpec(
    val key: String,
    val label: String,
    val note: String?,
    val group: String,
    val control: Control,
    // The key says "disabled" and the label is the positive form, so the switch shows the opposite.
    val invert: Boolean,
    val confidence: String,
    // Meta product ids the Meta app shows this on (null: all), and ones it never does.
    val products: Set<Int>? = null,
    val notProducts: Set<Int> = emptySet(),
)

/** Whether the Meta app offers this on [product]; anything goes while the product is unknown. */
fun SettingSpec.offeredOn(product: Int?) = offered(products, notProducts, product)

fun Control.Option.offeredOn(product: Int?) = offered(products, notProducts, product)

private fun offered(only: Set<Int>?, not: Set<Int>, product: Int?) =
    product == null || (product !in not && (only == null || product in only))

sealed interface Control {
    data object Toggle : Control

    /** [detail] is the Meta app's second line, such as "3K at 30fps" under "High resolution". */
    data class Option(
        val value: String,
        val label: String,
        val hidden: Boolean = false,
        val detail: String? = null,
        val products: Set<Int>? = null,
        val notProducts: Set<Int> = emptySet(),
    )

    data class Choice(val options: List<Option>) : Control

    data class Range(val min: Double, val max: Double, val step: Double, val unit: String) : Control

    /** An open count or size: no bounds exist beyond the optional [min] and [max]. */
    data class Number(val unit: String, val min: Long?, val max: Long?) : Control

    data class Text(val max: Int, val what: String) : Control

    /** A locale as the phone app writes it, en_GB. */
    data object Locale : Control

    /** An installed app's package, for [role] "sms" or "media", plus fixed [extra] values. */
    data class App(val role: String, val extra: List<Option>) : Control

    /** Phone numbers joined by [separator]. */
    data class PhoneList(val separator: String) : Control

    /** One number packing several values: [width] bits from [shift], named by [options] when wider than one bit. */
    data class BitField(val label: String, val shift: Int, val width: Int, val options: List<Option>)

    data class Bits(val fields: List<BitField>) : Control

    /** The continuous AI camera's JSON calendar: profiles of settings, and weekly windows that pick one. */
    data object Schedule : Control

    /** An encoded value with a known layout; [schema] is the field map an editor is built from. */
    data class Structured(val format: String, val schema: JsonObject) : Control

    data object ReadOnly : Control
}

/** The display order of groups. */
val GROUPS = listOf(
    "Glasses", "Sound", "Touch and gestures", "Camera", "Video and live", "Meta AI", "Live AI and translation",
    "Calls and messages", "Notifications", "Music and media", "Connectivity", "Health and fitness",
    "Accessibility", "Privacy and data", "Updates and system", "Display", "Neural band gestures",
    "Developer and tests",
)

/** How each setting is shown, from settings_ui.json. */
fun loadSpecs(): Map<String, SettingSpec> = loadSpecs(phoneLanguage())

// The Meta app's own translation where the catalogue has one ("label_it"), else the English.
internal fun loadSpecs(language: String): Map<String, SettingSpec> {
    val text = tableText("settings_ui.json") ?: return emptyMap()
    return Json.parseToJsonElement(text).jsonArray.map { parseSpec(it.jsonObject, language) }.associateBy { it.key }
}

/** The text under [name], empty when there is none. */
internal fun JsonObject.str(name: String): String = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()

internal fun JsonObject.flag(name: String): Boolean = (get(name) as? JsonPrimitive)?.booleanOrNull == true

internal fun JsonObject.int(name: String): Int? = (get(name) as? JsonPrimitive)?.intOrNull

private fun JsonObject.number(name: String): Double? = (get(name) as? JsonPrimitive)?.doubleOrNull

private fun JsonObject.objects(name: String): List<JsonObject>? = (get(name) as? JsonArray)?.map { it.jsonObject }

private fun JsonObject.text(name: String, language: String): String? =
    str("${name}_$language").ifEmpty { null } ?: str(name).ifEmpty { null }

private fun JsonObject.ids(name: String): Set<Int>? = (get(name) as? JsonArray)?.mapNotNull { it.jsonPrimitive.intOrNull }?.toSet()

private fun parseOption(o: JsonObject, language: String) = Control.Option(
    o.str("value"), o.text("label", language)!!, o.flag("hidden"), o.text("detail", language), o.ids("products"), o.ids("not_products").orEmpty(),
)

private fun parseSpec(o: JsonObject, language: String): SettingSpec = SettingSpec(
    key = o.str("key"),
    label = o.text("label", language)!!,
    note = o.text("note", language),
    group = o.str("group"),
    control = parseControl(o.getValue("control").jsonObject, language),
    invert = o.flag("invert"),
    confidence = o.str("confidence").ifEmpty { "low" },
    products = o.ids("products"),
    notProducts = o.ids("not_products").orEmpty(),
)

private fun parseControl(c: JsonObject, language: String): Control = when (c.str("type")) {
    "toggle" -> Control.Toggle
    "choice" -> Control.Choice(c.objects("options")!!.map { parseOption(it, language) })
    "range" -> Control.Range(c.number("min")!!, c.number("max")!!, c.number("step") ?: 1.0, c.str("unit"))
    "number" -> Control.Number(unit = c.str("unit"), min = c.number("min")?.toLong(), max = c.number("max")?.toLong())
    "text" -> Control.Text(c.int("max") ?: 100, c.str("what"))
    "locale" -> Control.Locale
    "app" -> Control.App(role = c.str("role"), extra = c.objects("extra")?.map { parseOption(it, language) }.orEmpty())
    "phone_list" -> Control.PhoneList(c.str("separator").ifEmpty { "," })
    "bits" -> Control.Bits(
        c.objects("fields")!!.map { f ->
            Control.BitField(
                label = f.text("label", language)!!,
                shift = f.int("shift")!!,
                width = f.int("width") ?: 1,
                options = f.objects("options")?.map { parseOption(it, language) }.orEmpty(),
            )
        },
    )
    "schedule" -> Control.Schedule
    "structured" -> Control.Structured(c.str("format"), c["schema"] as? JsonObject ?: JsonObject(emptyMap()))
    else -> Control.ReadOnly
}

/** The phone's words for a switch's two states and for no value. */
data class DisplayWords(val on: String, val off: String, val notSet: String)

/** The value as a person reads it: the option's name, or a number with its unit. */
fun SettingSpec.display(value: String, words: DisplayWords): String {
    val v = value.trim()
    return when (val c = control) {
        Control.Toggle -> if (asBool(v) != invert) words.on else words.off
        // A short spec line ("3K at 30fps") says more than its title ("High resolution").
        is Control.Choice -> c.options.firstOrNull { it.value == v }?.let { o -> o.detail?.takeIf { it.length <= 24 } ?: o.label } ?: v.ifEmpty { words.notSet }
        is Control.Range -> v.toDoubleOrNull()?.let { number(it) + unitSuffix(c.unit) } ?: v
        is Control.Number -> v.toDoubleOrNull()?.let { number(it) + unitSuffix(c.unit) } ?: v
        Control.Locale -> v.takeIf { it.isNotEmpty() }?.let { localeName(it) } ?: words.notSet
        is Control.App -> c.extra.firstOrNull { it.value == v }?.label ?: v.ifEmpty { words.notSet }
        is Control.PhoneList -> v.split(c.separator).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { words.notSet }
        else -> v.ifEmpty { words.notSet }
    }
}

/** A whole number as one, anything else with two decimals at most. */
fun number(x: Double): String {
    if (x == floor(x) && abs(x) < 1e15) return x.toLong().toString()
    val hundredths = (abs(x) * 100).roundToLong()
    val text = "${hundredths / 100}.${(hundredths % 100).toString().padStart(2, '0')}".trimEnd('0').trimEnd('.')
    return if (x < 0 && hundredths != 0L) "-$text" else text
}

fun unitSuffix(unit: String): String = when (unit) {
    "" -> ""
    "%" -> "%"
    "count" -> ""
    else -> " $unit"
}
