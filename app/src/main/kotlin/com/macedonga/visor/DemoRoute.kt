package com.macedonga.visor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.macedonga.visor.core.settings.Control
import com.macedonga.visor.home.momentDay
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.backup_keys_warn_items
import com.macedonga.visor.settings.CREDITS
import com.macedonga.visor.shared.DemoApp
import com.macedonga.visor.shared.PhoneHost
import com.macedonga.visor.update.openLink
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The demo on Android: the shared app over made-up glasses. It starts no service and asks nothing of the phone. */
@Composable
fun DemoRoute(onLeave: () -> Unit) {
    val context = LocalContext.current
    val host = remember(context) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val locale = Locale.getDefault().toString()
        PhoneHost(
            version = BuildConfig.VERSION_NAME, build = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", debug = BuildConfig.DEBUG,
            credits = CREDITS, language = "", onLanguage = null,
            openSettings = {}, openLink = { openLink(context, it) },
            copy = { clipboard.setPrimaryClip(ClipData.newPlainText("Visor", it)) },
            paste = { clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString() },
            share = { share(context, it) }, shareFile = {},
            dateWords = { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) },
            dateTimeWords = { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) },
            momentDay = { at, now -> momentDay(context, at, now) },
            today = { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) },
            locale = locale, localeOptions = { listOf(Control.Option(locale, it)) },
            keysWarning = Res.string.backup_keys_warn_items,
            backTaker = { enabled, onBack -> BackHandler(enabled, onBack) },
        )
    }
    DemoApp(host, onLeave)
}

private fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
