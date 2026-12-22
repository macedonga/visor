package com.macedonga.visor.setup

/** What the glasses say of themselves while advertising. */
class GlassesAdvert(val product: Int, val pairing: Boolean)

/** Manufacturer data after the company id: legacy [product:2 LE][flags], or V2 [version][product:2 LE][reserved][flags]. */
fun glassesAdvert(d: ByteArray): GlassesAdvert? {
    if (d.size < 3) return null
    fun u(i: Int) = d[i].toInt() and 0xff
    return if (u(0) >= 0x80) GlassesAdvert(u(1) or (u(2) shl 8), d.size >= 5 && u(4) and 1 != 0)
    else GlassesAdvert(u(0) or (u(1) shl 8), u(2) and 1 != 0)
}
