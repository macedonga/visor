package com.macedonga.visor.pairs

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.macedonga.visor.R
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.login.MetaLogin
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Each pair's look from Meta's records, over this app's login, its log and the "look" preferences. */
@Singleton
class Looks @Inject constructor(
    @ApplicationContext appContext: Context,
    connection: GlassesConnection,
    login: MetaLogin,
    log: EventLog,
) : MetaLooks(
    scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    kept = PrefsKept(appContext.getSharedPreferences("look", Context.MODE_PRIVATE)),
    pair = connection.pair,
    state = connection.state,
    login = login.source,
    loginChanges = login.status,
    log = log::add,
    // Only language and country: Android adds the regional preferences to the default locale's name.
    locale = { Locale.getDefault().let { if (it.country.isEmpty()) "en_US" else "${it.language}_${it.country}" } },
    lensName = { LENS_NAMES[it]?.let(appContext::getString) },
    download = ::download,
)

/** The lenses the person may choose, with their names as this app's strings. */
private val LENS_NAMES: Map<String, Int> = mapOf(
    "BLUE" to R.string.glasses_lens_blue,
    "G15GREEN" to R.string.glasses_lens_green,
    "GRAPHITE" to R.string.glasses_lens_graphite,
    "CLEAR" to R.string.glasses_lens_clear,
)

private class PrefsKept(private val prefs: SharedPreferences) : Kept {
    override fun texts(prefix: String): Map<String, String> =
        prefs.all.mapNotNull { (key, text) -> if (key.startsWith(prefix) && text is String) key to text else null }.toMap()

    override fun text(key: String): String? = prefs.getString(key, null)
    override fun put(key: String, text: String?) = prefs.edit().apply { if (text == null) remove(key) else putString(key, text) }.apply()
    override fun time(key: String): Long = prefs.getLong(key, 0)
    override fun putTime(key: String, at: Long) = prefs.edit().putLong(key, at).apply()
}

private fun download(url: String): ImageBitmap {
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 20_000
        connection.readTimeout = 20_000
        val bytes = connection.inputStream.use { it.readBytes() }
        return checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "not an image" }.asImageBitmap()
    } finally {
        connection.disconnect()
    }
}
