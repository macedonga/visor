package com.macedonga.visor.core.assistant

/*
 * Names as the wearer says them against names as the phone keeps them: a contact saved in another alphabet, a name the
 * speech recognition spelled its own way, an app under its English name.
 */

/** Whether [s] is a phone number rather than a name. */
fun isPhoneNumber(s: String): Boolean = s.count { it.isDigit() } >= 3 && s.all { it.isDigit() || it in "+ -()./" }

/** Whether two names are the same but for case, accents, spaces and punctuation. */
fun sameName(a: String, b: String): Boolean = lettersOf(a).let { it.isNotEmpty() && it == lettersOf(b) }

/** Whether [name] is the [said] one, whatever alphabet either is in: every said word is in it. */
internal fun isNamed(said: String, name: String): Boolean = SaidName(said).distance(name) == 0

/** What a second look found: [sure] when the names are the said one letter for letter, else ones that only sound like it. */
class Heard<T>(val found: List<T>, val sure: Boolean)

/** Of [saved], the ones whose [names] may be the [said] one, the closest first. */
fun <T> heardAs(said: String, saved: Collection<T>, names: (T) -> List<String>): Heard<T> {
    val name = SaidName(said)
    val near = saved.mapNotNull { s -> names(s).mapNotNull(name::distance).minOrNull()?.let { s to it } }
    val same = near.filter { (_, far) -> far == 0 }
    return Heard(same.ifEmpty { near.sortedBy { (_, far) -> far } }.map { it.first }, same.isNotEmpty())
}

/** What the model is told when only [names] that sound like [who] were found: to ask, never to call or text on a guess. */
fun soundsLike(who: String, names: List<String>): String =
    "No contact is called \"$who\", but these sound like it: ${names.joinToString("; ")}. Nothing was called or sent. Ask the wearer " +
        "whether they mean ${if (names.size == 1) "this one" else "one of these"}, then try again with the name exactly as written here."

/** Of [apps], the ones whose [names] hold the [said] name, are held by it or sound like it, the closest first. */
fun <T> appsLike(said: String, apps: Collection<T>, names: (T) -> List<String>): List<T> {
    val name = SaidName(said)
    return apps.mapNotNull { app -> names(app).mapNotNull { name.distance(it) ?: SaidName(it).distance(said) }.minOrNull()?.let { app to it } }
        .sortedBy { (_, far) -> far }.map { it.first }
}

/** A name as it was said, to measure saved ones by. */
private class SaidName(private val said: String) {
    private val isLatin = latinOnly(said)
    // A word of Chinese or Korean is one word here, though its syllables stand apart in a saved name.
    private val words = said.split(SPACES).map { partsOf(it).joinToString("") }.filter { it.isNotEmpty() }
    private val sounds = words.map(::soundOf)

    /**
     * How far [name] is from the said one: 0 when every said word is in it, in the same letters or in another alphabet,
     * more the less it sounds like it; null when it does not. Words of an alphabet that is not Latin on both sides are
     * never 0: two different Chinese names can read the same. Nor is one syllable alone, which many of them share.
     */
    fun distance(name: String): Int? {
        if (words.isEmpty()) return null
        val parts = partsOf(name)
        val runs = parts.indices.flatMap { from -> (from + 1..minOf(from + MAX_RUN, parts.size)).map { to -> parts.subList(from, to).joinToString("") } }.toSet()
        val syllable = words.size == 1 && words[0] in parts && (said + name).contains(SYLLABLES)
        if ((isLatin || latinOnly(name)) && !syllable && runs.containsAll(words)) return 0
        val heard = runs.map(::soundOf)
        return 1 + sounds.sumOf { sound -> heard.mapNotNull { apart(sound, it) }.minOrNull() ?: return null }
    }
}

private val SPACES = Regex("\\s+")
private const val MAX_RUN = 4

/** The words of [name] in plain Latin letters, each Chinese character and Korean syllable a word of its own. */
private fun partsOf(name: String): List<String> =
    name.replace(SYLLABLES, " $0 ").latin().lowercase().replace(APOSTROPHES, "").split(NOT_LETTERS).filter { it.isNotEmpty() }

private val SYLLABLES = Regex("[\\u3400-\\u9FFF\\uAC00-\\uD7A3]")
private val APOSTROPHES = Regex("['`\u2018\u2019\u02B9-\u02BF]")
private val NOT_LETTERS = Regex("[^\\p{L}\\p{N}]+")

private fun latinOnly(s: String) = s.none { it.isLetter() && it > '\u024F' && it !in '\u1E00'..'\u1EFF' }

private fun lettersOf(s: String) = s.nfd().lowercase().filter { it.isLetterOrDigit() }

/** A Latin word by its sound, roughly: letters that sound alike in some language are one, silent ones are gone. */
private fun soundOf(word: String): String =
    SOUNDS.fold(word.replace(DOUBLED, "$1")) { w, (letters, sound) -> w.replace(letters, sound) }

private val DOUBLED = Regex("(.)\\1+")
private val SOUNDS = listOf(
    Regex("^y|dzh|dz|j|gi(?=[aou])") to "",
    Regex("y") to "i",
    Regex("x") to "ks",
    Regex("sch|sh|zh|[sz]") to "s",
    Regex("kh|ch|ck|[cgkq]") to "k",
    Regex("ph|[bfpvw]") to "p",
    Regex("th|[dt]") to "t",
    Regex("h") to "",
)

private val VOWELS = Regex("[aeiou]")

/** The letters between two sounds that are close enough to be one name, or null. Hebrew and Arabic leave the vowels out. */
private fun apart(a: String, b: String): Int? {
    if (a.isEmpty() || b.isEmpty()) return null
    if (a == b) return 0
    val far = edits(a, b)
    val short = minOf(a.length, b.length)
    val bones = a.replace(VOWELS, "")
    return far.takeIf { it <= (if (short >= 8) 2 else if (short >= 4) 1 else 0) || bones.length >= 3 && bones == b.replace(VOWELS, "") }
}

/** How many letters to change, add or drop to make [a] into [b]. */
private fun edits(a: String, b: String): Int {
    var row = IntArray(b.length + 1) { it }
    for (i in a.indices) {
        val next = IntArray(b.length + 1)
        next[0] = i + 1
        for (j in b.indices) next[j + 1] = minOf(row[j + 1] + 1, next[j] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
        row = next
    }
    return row[b.length]
}
