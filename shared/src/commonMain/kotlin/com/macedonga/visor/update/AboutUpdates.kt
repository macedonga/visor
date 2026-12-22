package com.macedonga.visor.update

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.settings.AboutPage

/** The About page over a phone's look for a newer Visor: the release when there is one, and the switch to look. */
@Composable
fun AboutUpdates(updates: UpdateModel, version: String, debug: Boolean, credits: List<Pair<String, String>>, onLink: (String) -> Unit) {
    val newer by updates.newer.collectAsStateWithLifecycle()
    val looking by updates.enabled.collectAsStateWithLifecycle()
    AboutPage(
        version = version,
        debug = debug,
        credits = credits,
        newer = newer?.let { it.version to it.url },
        looking = looking.takeIf { updates.looks },
        onLooking = updates::setEnabled,
        onLink = onLink,
    )
}
