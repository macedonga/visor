package com.macedonga.visor.link

import com.macedonga.visor.computers.PairGlance
import com.macedonga.visor.computers.homeStates
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.link.HomeState
import com.macedonga.visor.core.media.MediaImport
import com.macedonga.visor.home.LastSeen
import com.macedonga.visor.outside.Outside
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

/** What the Home says of the glasses, for a computer that says the same: the mood, the fold and the batteries. */
@Singleton
class DesktopHome @Inject constructor(
    outside: Outside,
    connection: GlassesConnection,
    media: MediaImport,
    lastSeen: LastSeen,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val state: StateFlow<HomeState> = homeStates(
        outside.glimpse.map { PairGlance(it.mood, it.here, it.glasses, it.charging, it.case) },
        connection.state, media.importing, lastSeen, connection.pair, scope,
    )
}
