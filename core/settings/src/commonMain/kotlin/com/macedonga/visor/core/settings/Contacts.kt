package com.macedonga.visor.core.settings

/**
 * The glasses' contact store: RLDrive namespaces contacts_native, contacts_whats_app,
 * contacts_messenger and contacts_instagram, objects of type "contact" keyed by the provider's
 * contact id, data a FlexBuffers map as the Meta app writes it. The assistant resolves the senders
 * it announces against it, and the glasses dial a contact they hold themselves.
 */
data class GlassesContact(
    val id: String,
    val name: String,
    val numbers: List<Number> = emptyList(),
    val favorite: Boolean = false,
    val nicknames: List<String> = emptyList(),
) {
    /** [type]: 0 work, 1 home, 2 mobile, 3 other. The glasses dial [number] as it stands. */
    data class Number(val type: Int, val label: String, val number: String)
}

fun contactsNamespace(provider: String) = "contacts_$provider"

/** One contact as the glasses hold it: phoneNumbers is "type,calling code,number,extension,label" joined by ";". */
fun encodeContact(c: GlassesContact): ByteArray = flexMap(
    "name" to c.name,
    "nicknames" to c.nicknames.joinToString(";") { csv(it) },
    "relationship" to "",
    "phoneNumbers" to c.numbers.joinToString(";") { listOf(typeName(it.type), callingCode(it.number), it.number, "", csv(it.label)).joinToString(",") },
    "contactType" to 0,
    "isFavorite" to c.favorite,
    "profilePictureUri" to "",
    "shareableEncryptedChatID" to "",
    "scoreSharedAt" to 0,
    "isE2EE" to false,
    "groupParticipants" to "",
)

// The Meta app writes the type by name: CUSTOM for anything other than work, home and mobile.
private fun typeName(type: Int) = when (type) { 0 -> "WORK"; 1 -> "HOME"; 2 -> "CELL"; else -> "CUSTOM" }

private fun csv(s: String) = if (s.any { it == ',' || it == ';' || it == '"' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

// E.164 calling codes are prefix-free: 1 and 7 alone, these two-digit ones, the rest three digits.
private val TWO_DIGIT = ("20 27 30 31 32 33 34 36 39 40 41 43 44 45 46 47 48 49 51 52 53 54 55 56 57 58 " +
    "60 61 62 63 64 65 66 81 82 84 86 90 91 92 93 94 95 98").split(' ').toSet()

/** The calling code of a number written with its plus; empty for one without. */
private fun callingCode(number: String): String {
    val d = number.removePrefix("+")
    if (d.length == number.length || d.isEmpty()) return ""
    if (d[0] == '1' || d[0] == '7') return d.take(1)
    return d.take(2).takeIf { it in TWO_DIGIT } ?: d.take(3)
}

/** A contact object for [GlassesSettings.readNamespace]'s push. */
fun contactObject(c: GlassesContact) = PushObject(c.id, TYPE_CONTACT, encodeContact(c))
