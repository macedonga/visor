package com.macedonga.visor.display

/** [value] in the phone's number format, with at most [decimals] after the point. */
internal expect fun numberWords(value: Double, decimals: Int): String

/** [then] as the phone writes it: the time of day when it is the same day as [now], else the date. */
internal expect fun sameDayTimeWords(then: Long, now: Long): String

/** The hour and minute of [millis], as `HH:mm`. */
internal expect fun clockWords(millis: Long): String

/** The name of the language [code] names ("it"), in the phone's language. */
internal expect fun languageName(code: String): String
