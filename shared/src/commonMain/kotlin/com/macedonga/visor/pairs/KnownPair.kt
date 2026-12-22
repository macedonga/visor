package com.macedonga.visor.pairs

/** A pair set up on this phone. [demo] is one a debug build shows to try the home with: never connected or looked at. */
data class KnownPair(val serial: String, val address: String, val demo: Boolean = false)
