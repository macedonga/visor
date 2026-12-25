package com.macedonga.visor.core.assistant

// An answer cut into the pieces it is voiced in: a sentence, or a few short ones, as a word or two alone sounds clipped.

/** [text] in pieces to voice one after the other; together they are all of it. */
internal fun piecesOf(text: String): List<String> = buildList {
    var from = 0
    while (from < text.length) {
        val end = pieceEnd(text, from, if (from == 0) FIRST_PIECE else NEXT_PIECE, ended = true)
        add(text.substring(from, end))
        from = end
    }
}.filter(::sounds).ifEmpty { listOf(text) }

/** Whether [text] has anything to say: a letter or a digit. */
internal fun sounds(text: String): Boolean = text.any(Char::isLetterOrDigit)

/**
 * Where the piece of [text] that starts at [from] ends, at least [least] long as [length] counts; -1 when that takes
 * more text than there is yet. With [ended] no more comes.
 */
internal fun pieceEnd(text: String, from: Int, least: Int, ended: Boolean): Int {
    var long = 0
    var i = from
    while (i < text.length) {
        long += length(text[i])
        val end = sentenceEnd(text, from, i, ended, long >= least)
        if (end == UNKNOWN) return -1
        if (end != NONE) {
            // A last word or two goes with what is before it.
            if (long >= least) return if (ended && (end until text.length).sumOf { length(text[it]) } < TAIL) text.length else end
            i = end
            continue
        }
        if (long >= LONGEST) return breath(text, from, i + 1)
        i++
    }
    return if (ended) text.length else -1
}

/** Roughly how long [c] takes to say, in letters: a character of Chinese, Japanese or Korean is about three. */
private fun length(c: Char): Int = when {
    !c.isLetterOrDigit() -> 0
    c in '\u2e80'..'\ud7ff' || c in '\uf900'..'\ufaff' -> 3
    else -> 1
}

/** Where the sentence that ends with the character at [i] ends: past its closing marks, [NONE] when it does not end there. */
private fun sentenceEnd(text: String, from: Int, i: Int, ended: Boolean, enough: Boolean): Int {
    val c = text[i]
    if (c == '\n') return i + 1
    // Thai puts a space where a sentence or a clause ends, and nothing else.
    if (c == ' ') return if (enough && i > from && text[i - 1] in '\u0e00'..'\u0eff') i + 1 else NONE
    val alone = c in ENDS_ALONE
    if (!alone && c !in ENDS_BEFORE_SPACE) return NONE
    var end = i + 1
    while (end < text.length && (text[end] in ENDS_ALONE || text[end] in ENDS_BEFORE_SPACE || text[end] in CLOSERS)) end++
    if (end == text.length) return if (ended) end else UNKNOWN
    if (alone) return end
    if (!text[end].isWhitespace()) return NONE
    if (c != '.' || end > i + 1 && text[i + 1] !in CLOSERS) return end
    val next = (end until text.length).firstOrNull { !text[it].isWhitespace() } ?: return if (ended) end else UNKNOWN
    if (text[next].isLowerCase()) return NONE
    // An initial, a short number ("3. Open it", "am 3. Oktober") or an abbreviation: no sentence ends there.
    var start = i
    while (start > from && (text[start - 1].isLetterOrDigit() || text[start - 1] == '.')) start--
    val word = text.substring(start, i).substringAfterLast('.')
    return if (word.length == 1 || word.length == 2 && word.all(Char::isDigit) || word.lowercase() in SHORTENED) NONE else end
}

/** The best place to breathe in a sentence too long to wait for: after a clause in its second half, else between two words. */
private fun breath(text: String, from: Int, to: Int): Int {
    val half = from + (to - from) / 2
    for (k in to - 2 downTo half) if (text[k] in CLAUSES_ALONE || text[k] in CLAUSES && text[k + 1].isWhitespace()) return k + 1
    for (k in to - 1 downTo half) if (text[k].isWhitespace()) return k + 1
    return if (text[to - 1].isHighSurrogate()) to - 1 else to
}

private const val NONE = 0
private const val UNKNOWN = -1

/** The least of a first piece, about two and a half seconds of speech, and of the others, of which there are fewer. */
internal const val FIRST_PIECE = 40
internal const val NEXT_PIECE = 80
private const val TAIL = 16
private const val LONGEST = 240

private const val ENDS_ALONE = "。！？｡．।॥؟۔።။។"
private const val ENDS_BEFORE_SPACE = ".!?…"
private const val CLOSERS = "\"'”’»)]」』）】》*"
private const val CLAUSES_ALONE = "，、；：،؛"
private const val CLAUSES = ",;:"

private val SHORTENED = setOf(
    "mr", "mrs", "ms", "dr", "drs", "prof", "st", "jr", "vs", "no", "nr", "approx", "gen", "gov", "sen", "rep", "capt", "sgt",
    "sig", "sigg", "dott", "avv", "ing", "ecc", "pag", "sra", "srta", "ud", "uds", "av", "mme", "mlle", "bzw", "ca", "usw", "hr",
    "str", "evtl", "exma", "dhr", "mevr", "ул", "им", "стр", "проф", "ul", "inż", "sn",
)
