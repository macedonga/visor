package com.macedonga.visor.settings

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.macedonga.visor.R
import com.macedonga.visor.ui.VisorIcons

/** The languages Visor's screens come in, each named in itself; "" follows the phone. */
private val APP_LANGUAGES = listOf(
    "en" to "English",
    "es" to "Español",
    "fr" to "Français",
    "it" to "Italiano",
    "ko" to "한국어",
    "ru" to "Русский",
    "vi" to "Tiếng Việt",
    "zh" to "中文",
)

/** The language chosen for Visor alone (Android 13's per-app language), or "" when it follows the phone. */
private fun appLanguage(context: Context): String {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return ""
    val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
    return if (locales.isEmpty) "" else locales[0].language
}

/** Android recreates the open screens in the new language. */
private fun setAppLanguage(context: Context, tag: String) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    context.getSystemService(LocaleManager::class.java).applicationLocales =
        if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
}

/** Settings' row for the app's language, with its sheet. */
@Composable
fun AppLanguageRow() {
    val context = LocalContext.current
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    var picking by remember { mutableStateOf(false) }
    val current = remember(picking) { appLanguage(context) }
    val phone = stringResource(R.string.app_language_system)
    val summary = when {
        !supported -> stringResource(R.string.language_err_old_android)
        current.isEmpty() -> phone
        else -> APP_LANGUAGES.firstOrNull { it.first == current }?.second ?: current
    }
    NavRow(VisorIcons.Globe, stringResource(R.string.app_language), summary, onClick = { picking = true }, enabled = supported)
    if (picking) {
        ChoiceSheet(
            stringResource(R.string.app_language),
            listOf(Triple("", phone, null)) + APP_LANGUAGES.map { (tag, name) -> Triple(tag, name, null) },
            current,
            onPick = { setAppLanguage(context, it) },
            onDismiss = { picking = false },
        )
    }
}
