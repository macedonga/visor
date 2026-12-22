package com.macedonga.visor.features

import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.log.EventLog
import kotlinx.coroutines.CoroutineScope

/** Conversation focus on wearing, by the switch kept in [features]. */
fun keepFocusOnWear(scope: CoroutineScope, connection: GlassesConnection, features: Features, hearing: Hearing, log: EventLog) =
    keepFocusOnWear(scope, connection.state, hearing, wanted = { features.focusOnWear.value }, start = features::startFocus, log = log::add)
