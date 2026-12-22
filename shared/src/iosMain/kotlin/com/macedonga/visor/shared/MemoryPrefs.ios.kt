package com.macedonga.visor.shared

import com.macedonga.visor.core.assistant.Prefs

internal actual fun memoryPrefs(): Prefs = MemoryPrefs()

private class MemoryPrefs : Prefs {
    private val values = HashMap<String, Any>()

    override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
    override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? = values[key] as? Set<String> ?: defValues

    override fun edit(): Prefs.Editor = object : Prefs.Editor {
        private val changes = ArrayList<(MutableMap<String, Any>) -> Unit>()
        private fun put(key: String, value: Any?) = apply { changes += { if (value == null) it.remove(key) else it[key] = value } }

        override fun putString(key: String, value: String?) = put(key, value)
        override fun putBoolean(key: String, value: Boolean) = put(key, value)
        override fun putInt(key: String, value: Int) = put(key, value)
        override fun putLong(key: String, value: Long) = put(key, value)
        override fun putStringSet(key: String, values: Set<String>?) = put(key, values?.toSet())
        override fun remove(key: String) = put(key, null)
        override fun apply() {
            changes.forEach { it(values) }
        }

        override fun commit(): Boolean = true.also { apply() }
    }
}
