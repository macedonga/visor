package com.macedonga.visor.connection

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the glasses' apps may use the phone's internet, on unless the person turns it off. Off, the Display is told
 * the phone is offline and Visor serves it no internet traffic, while its own message files stay on the phone.
 */
@Singleton
class InternetSharing @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("internet", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun set(on: Boolean) {
        _enabled.value = on
        prefs.edit().putBoolean(KEY, on).apply()
    }

    private companion object {
        const val KEY = "share"
    }
}
