package com.macedonga.visor.shared

import kotlinx.coroutines.flow.Flow

/** The glasses' bug report, asked for from Advanced: each one the person asked for comes as the path of its file. */
interface BugReports {
    val arrived: Flow<String>

    fun request()
}
