package com.macedonga.visor.core.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/** A map several coroutines write at once: every change swaps the whole map. */
internal class Shelf<K, V>(start: Map<K, V> = emptyMap()) {
    private val all = MutableStateFlow(start)

    val keys: Set<K> get() = all.value.keys
    val values: Collection<V> get() = all.value.values
    val size: Int get() = all.value.size

    fun snapshot(): Map<K, V> = all.value
    fun isEmpty(): Boolean = all.value.isEmpty()
    fun containsKey(key: K): Boolean = key in all.value
    operator fun get(key: K): V? = all.value[key]

    operator fun set(key: K, value: V) = all.update { it + (key to value) }

    /** Puts [value] under [key] unless something is there; true when it was put. */
    fun add(key: K, value: V): Boolean = key !in all.getAndUpdate { if (key in it) it else it + (key to value) }

    fun putAll(more: Map<K, V>) = all.update { it + more }

    fun change(key: K, with: (V?) -> V) = all.update { it + (key to with(it[key])) }

    /** Takes [key] out and gives what it held. */
    fun remove(key: K): V? = all.getAndUpdate { it - key }[key]

    fun removeIf(gone: (V) -> Boolean) = all.update { now -> now.filterValues { !gone(it) } }

    fun clear() {
        all.value = emptyMap()
    }
}
