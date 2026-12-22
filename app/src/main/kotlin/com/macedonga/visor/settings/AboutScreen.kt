package com.macedonga.visor.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.R
import com.macedonga.visor.update.AboutUpdates
import com.macedonga.visor.update.NEW_DISCUSSION_URL
import com.macedonga.visor.update.NEW_ISSUE_URL
import com.macedonga.visor.update.REPO_URL
import com.macedonga.visor.update.openLink

/** The About page over this app: its version, its look for a newer one, what it is built on. */
@Composable
fun AboutScreen(model: SettingsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    AboutUpdates(
        model.updates,
        version = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        debug = BuildConfig.DEBUG,
        credits = CREDITS,
        onLink = { openLink(context, it) },
    )
}

internal val CREDITS = listOf(
    "Inter" to "SIL OFL 1.1",
    "Jetpack Compose, AndroidX" to "Apache 2.0",
    "Filament" to "Apache 2.0",
    "Kotlin, kotlinx" to "Apache 2.0",
    "Dagger Hilt" to "Apache 2.0",
    "FlatBuffers" to "Apache 2.0",
    "OkHttp, Okio" to "Apache 2.0",
    "Guava" to "Apache 2.0",
    "zstd-jni" to "BSD 2-Clause",
    "Bouncy Castle" to "MIT",
)
