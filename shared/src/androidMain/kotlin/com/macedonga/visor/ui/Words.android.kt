package com.macedonga.visor.ui

import android.annotation.SuppressLint
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import java.util.concurrent.ConcurrentHashMap
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource

// The shared words are the app's string files, so Android looks them up as it does for the app's own screens: it walks
// the phone's languages, where Compose's resources would take only the first.
@Composable
internal actual fun phoneWord(resource: StringResource): String? {
    val resources = appResources()
    val id = idOf(resources, resource.key, "string", LocalContext.current.packageName)
    return if (id != 0) resources.getString(id) else null
}

@Composable
internal actual fun phonePlural(resource: PluralStringResource, quantity: Int): String? {
    val resources = appResources()
    val id = idOf(resources, resource.key, "plurals", LocalContext.current.packageName)
    return if (id != 0) resources.getQuantityString(id, quantity) else null
}

@Composable
internal actual fun capitalFirst(text: String): String {
    val locale = LocalLocale.current.platformLocale
    return text.replaceFirstChar { it.titlecase(locale) }
}

// As androidx's stringResource: the configuration is read, so the activity, which stays through a change of language,
// shows the words anew.
@Composable
private fun appResources(): Resources {
    LocalConfiguration.current
    return LocalContext.current.resources
}

private val ids = ConcurrentHashMap<String, Int>()

@SuppressLint("DiscouragedApi")
private fun idOf(resources: Resources, key: String, type: String, packageName: String): Int =
    ids.getOrPut("$type/$key") { resources.getIdentifier(key, type, packageName) }
