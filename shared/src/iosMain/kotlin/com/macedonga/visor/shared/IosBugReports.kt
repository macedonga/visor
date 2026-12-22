package com.macedonga.visor.shared

import com.macedonga.visor.core.media.ImportEngine
import com.macedonga.visor.core.media.LibraryShelf
import kotlin.concurrent.Volatile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow

/** The glasses' bug report on an iPhone: asked for over the import, and kept until the share sheet takes it. */
internal class IosBugReports(private val engine: ImportEngine, shelf: LibraryShelf) : BugReports {
    // The configuration's own read asks for reports too; only one the person asked for is offered.
    @Volatile
    private var asked = false
    private val reports = MutableSharedFlow<String>(extraBufferCapacity = 1)
    override val arrived: Flow<String> = reports

    init {
        shelf.onBugReport = { file ->
            if (asked) {
                asked = false
                reports.tryEmit(file.getPath())
            }
        }
    }

    override fun request() {
        asked = true
        engine.requestBugReport()
    }
}
