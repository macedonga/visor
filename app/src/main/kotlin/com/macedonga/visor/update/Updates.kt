package com.macedonga.visor.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import androidx.annotation.StringRes
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.MainActivity
import com.macedonga.visor.R
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Asks GitHub for the latest release twice a day while Visor runs, and tells once about each newer one. Its [Release] url is the APK's. */
@Singleton
class Updates @Inject constructor(@ApplicationContext private val context: Context, private val installer: UpdateInstall) : UpdateModel {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    override val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _newer = MutableStateFlow(if (BuildConfig.TAGGED && _enabled.value) saved()?.takeIf { newerThan(it.version, BuildConfig.VERSION_NAME) } else null)
    /** The latest release, when it is newer than this build. */
    override val newer: StateFlow<Release?> = _newer.asStateFlow()

    private val _noted = MutableStateFlow(if (BuildConfig.TAGGED) saved()?.takeIf(::telling) else null)
    override val noted: StateFlow<Release?> = _noted.asStateFlow()
    override val otherPhone = "iPhone"

    override val looks: Boolean get() = BuildConfig.TAGGED

    override val step: StateFlow<UpdateStep>? get() = installer.step
    override val inUse: StateFlow<InUse?> by lazy { installer.inUse.stateIn(scope, SharingStarted.WhileSubscribed(), null) }
    override val metered: Boolean get() = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    override fun get(anyNetwork: Boolean) = installer.get(anyNetwork)
    override fun stop() = installer.stop()
    override fun install() = installer.install()

    fun start() {
        if (loop != null || !BuildConfig.TAGGED) return
        scope.launch { _newer.collect(installer::take) }
        loop = scope.launch {
            while (true) {
                // Visor up to 4.8.0 kept no notes.
                if (_enabled.value && (System.currentTimeMillis() - prefs.getLong(KEY_CHECKED, 0) > EVERY_MS || !prefs.contains(KEY_NOTES))) check()
                delay(TICK_MS)
            }
        }
    }

    override fun setEnabled(on: Boolean) {
        _enabled.value = on
        prefs.edit().putBoolean(KEY_ENABLED, on).apply()
        if (on) scope.launch { check() } else _newer.value = null
    }

    private fun check() {
        if (!BuildConfig.TAGGED) return
        // Offline or rate limited: the next tick tries again.
        val latest = runCatching { latest() }.getOrNull() ?: return
        prefs.edit().putLong(KEY_CHECKED, System.currentTimeMillis())
            .putString(KEY_VERSION, latest.version).putString(KEY_URL, latest.url).putString(KEY_PAGE, latest.page)
            .putString(KEY_NOTES, latest.notes).putLong(KEY_BYTES, latest.bytes).putString(KEY_SHA256, latest.sha256).apply()
        _noted.value = latest.takeIf(::telling)
        val newer = latest.takeIf { newerThan(it.version, BuildConfig.VERSION_NAME) }
        _newer.value = newer
        if (newer != null && prefs.getString(KEY_TOLD, null) != newer.version) {
            notify(R.string.update_ready, newer.version)
            prefs.edit().putString(KEY_TOLD, newer.version).apply()
        }
    }

    private fun saved(): Release? {
        val version = prefs.getString(KEY_VERSION, null) ?: return null
        val url = prefs.getString(KEY_URL, null) ?: return null
        return Release(
            version, url, prefs.getString(KEY_PAGE, null) ?: url, prefs.getString(KEY_NOTES, null).orEmpty(),
            prefs.getLong(KEY_BYTES, 0), prefs.getString(KEY_SHA256, null).orEmpty(),
        )
    }

    // Notes of a release behind this build are old news.
    private fun telling(release: Release) = release.version == BuildConfig.VERSION_NAME || newerThan(release.version, BuildConfig.VERSION_NAME)

    private fun latest(): Release? {
        val http = URL(LATEST).openConnection() as HttpURLConnection
        try {
            http.connectTimeout = 10_000
            http.readTimeout = 10_000
            http.setRequestProperty("Accept", "application/vnd.github+json")
            http.setRequestProperty("User-Agent", "Visor")
            if (http.responseCode != 200) return null
            val json = JSONObject(http.inputStream.use { it.readBytes().decodeToString() })
            val assets = json.optJSONArray("assets")
            // One whose APK is not there yet is not out.
            val apk = assets?.let { a -> (0 until a.length()).map(a::getJSONObject).firstOrNull { it.optString("name").endsWith(".apk") } } ?: return null
            return Release(
                json.getString("tag_name").removePrefix("v"), apk.getString("browser_download_url"), json.getString("html_url"), json.optString("body"),
                apk.getLong("size"), apk.optString("digest").substringAfter("sha256:", ""),
            )
        } finally {
            http.disconnect()
        }
    }

    /** This build has just replaced another: says so when Visor installed it, which closed it under the person's hands. */
    fun replaced() {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        if (installer.installed(BuildConfig.VERSION_NAME)) notify(R.string.update_done, BuildConfig.VERSION_NAME)
    }

    private fun notify(@StringRes title: Int, version: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.update_channel), NotificationManager.IMPORTANCE_LOW))
        val open = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_UPDATE)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val about = PendingIntent.getActivity(context, 2, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setContentTitle(context.getString(title, version))
            .setContentIntent(about)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    private companion object {
        const val LATEST = "https://api.github.com/repos/macedonga/visor/releases/latest"
        const val CHANNEL = "updates"
        const val NOTIFICATION_ID = 8
        const val EVERY_MS = 12 * 60 * 60 * 1000L
        const val TICK_MS = 60 * 60 * 1000L
        const val KEY_ENABLED = "enabled"
        const val KEY_CHECKED = "checked"
        const val KEY_VERSION = "version"
        const val KEY_URL = "url"
        const val KEY_PAGE = "page"
        const val KEY_NOTES = "notes"
        const val KEY_BYTES = "bytes"
        const val KEY_SHA256 = "sha256"
        const val KEY_TOLD = "told"
    }
}
