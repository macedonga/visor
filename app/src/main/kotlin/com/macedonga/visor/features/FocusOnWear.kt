package com.macedonga.visor.features

import android.content.Context
import android.media.AudioManager
import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.log.EventLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Conversation focus on wearing, by the switch kept in [features]. */
fun keepFocusOnWear(scope: CoroutineScope, connection: GlassesConnection, features: Features, hearing: Hearing, log: EventLog) =
    keepFocusOnWear(scope, connection.state, hearing, wanted = { features.focusOnWear.value }, start = features::startFocus, log = log::add)

/** Conversation focus back after a call or an answer. */
fun bringFocusBack(scope: CoroutineScope, context: Context, connection: GlassesConnection, features: Features, hearing: Hearing, assistant: Assistant, log: EventLog) =
    bringFocusBack(scope, connection.state, hearing, Interruptions(scope, assistant, calls(context)), start = features::startFocus, log = log::add)

/** Whether a call rings or runs, in the phone's own app or another, as the audio mode tells it: that asks for no permission. */
private fun calls(context: Context): Flow<Boolean> = callbackFlow {
    val audio = context.getSystemService(AudioManager::class.java)
    fun tell(mode: Int) {
        trySend(mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION)
    }
    val listener = AudioManager.OnModeChangedListener(::tell)
    audio.addOnModeChangedListener(context.mainExecutor, listener)
    tell(audio.mode)
    awaitClose { audio.removeOnModeChangedListener(listener) }
}
