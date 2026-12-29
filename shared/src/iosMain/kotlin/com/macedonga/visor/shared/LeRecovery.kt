package com.macedonga.visor.shared

import kotlinx.coroutines.flow.MutableStateFlow

/** Keep iOS's background connect between attempts. Space fresh scans farther apart while the glasses sleep. */
internal class LeRecovery {
    private var misses = 0
    private var interval = 2

    fun missed() {
        misses++
    }

    fun refresh(): Boolean {
        if (misses < interval) return false
        misses = 0
        interval = minOf(interval * 2, 8)
        return true
    }

    fun connected() {
        misses = 0
        interval = 2
    }
}

/** iOS can reuse the same peripheral across disconnects. A read or open belongs to just one link. */
internal class LeLink<T : Any> {
    class Link<T>(val target: T)

    val up = MutableStateFlow<Link<T>?>(null)
    var sleeping = false
    var replacement: T? = null
        private set

    fun linked(target: T): Boolean {
        if (replacement != null || up.value != null) return false
        up.value = Link(target)
        return true
    }

    fun renew(next: T): Boolean {
        if (replacement != null) return false
        ended()
        replacement = next
        return true
    }

    fun ended(): T? {
        up.value = null
        sleeping = false
        val next = replacement
        replacement = null
        return next
    }
}
