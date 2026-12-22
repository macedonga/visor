package com.macedonga.visor.dat

import com.macedonga.visor.band.GlassesManifest
import com.macedonga.visor.band.HeldManifest
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.log.EventLog
import javax.inject.Inject
import javax.inject.Singleton

/** [GlassesManifest] over the manifest [ToolkitStore] keeps for each pair. */
@Singleton
class ManifestSync @Inject constructor(connection: GlassesConnection, store: ToolkitStore, log: EventLog) :
    GlassesManifest(
        connection,
        held = { serial -> store.pair(serial)?.let { pair -> pair.manifest?.let { HeldManifest(pair.authorityPublic, it, pair.salt, pair.version) } } },
        log = log,
    )
