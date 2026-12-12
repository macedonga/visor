package com.macedonga.visor.connection

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the glasses get the phone's address book and call history, on unless the person turns it off. Off, nothing is
 * pushed and requests for it are answered empty; turning it back on pushes the address book again.
 */
@Singleton
class ContactsSharing @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("contacts_sharing", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun set(on: Boolean) {
        _enabled.value = on
        prefs.edit().putBoolean(KEY, on).apply()
    }

    private companion object {
        const val KEY = "on"
    }
}
