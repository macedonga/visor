package com.macedonga.visor.update

import android.app.DownloadManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.IntentCompat
import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.LiveAiPhase
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.core.media.MediaImport
import com.macedonga.visor.log.EventLog
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Brings a release's APK onto the phone and has Android install it. Android's download manager brings it, which goes on
 * without Visor; the file is checked against the hash GitHub names, and Android takes none that Visor's key did not sign.
 */
@Singleton
class UpdateInstall @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: EventLog,
    private val live: Lazy<LiveStream>,
    private val media: Lazy<MediaImport>,
    private val assistant: Lazy<Assistant>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences("update_install", Context.MODE_PRIVATE)
    private val downloads = context.getSystemService(DownloadManager::class.java)
    private val folder: File? = context.getExternalFilesDir(FOLDER)

    private var release: Release? = null
    private var taken = false
    private var following: Job? = null
    private val _step = MutableStateFlow<UpdateStep>(UpdateStep.Out)
    val step: StateFlow<UpdateStep>? = _step.asStateFlow().takeIf { folder != null }

    val inUse: Flow<InUse?> by lazy { combine(live.get().running, assistant.get().liveAiPhase, media.get().importing, ::inUse) }

    private fun inUse(live: Boolean, liveAi: LiveAiPhase, importing: Boolean) = when {
        liveAi != LiveAiPhase.OFF -> InUse.LIVE_AI
        live -> InUse.LIVE
        importing -> InUse.IMPORT
        else -> null
    }

    private fun file(release: Release) = File(folder, "visor-${release.version}.apk")
    private fun part(release: Release) = File(folder, file(release).name + ".part")

    /** The release to install is [next]; what came of another one goes, such as the one that runs now. */
    @Synchronized
    fun take(next: Release?) {
        val same = taken && next?.version == release?.version
        release = next
        taken = true
        if (same) return
        following?.cancel()
        if (prefs.getString(KEY_VERSION, null) != next?.version) forget()
        folder?.listFiles()?.forEach { if (next == null || (it != file(next) && it != part(next))) it.delete() }
        _step.value = if (next != null && whole(next)) UpdateStep.Ready else UpdateStep.Out
        if (next != null && prefs.contains(KEY_DOWNLOAD)) follow(next)
    }

    // Named so only once it was checked.
    private fun whole(release: Release) = file(release).length().let { it > 0 && it == release.bytes }

    private fun forget() {
        prefs.getLong(KEY_DOWNLOAD, -1).takeIf { it >= 0 }?.let { downloads.remove(it) }
        prefs.edit().remove(KEY_DOWNLOAD).remove(KEY_VERSION).apply()
    }

    @Synchronized
    fun get(anyNetwork: Boolean) {
        val release = release ?: return
        if (whole(release)) {
            _step.value = UpdateStep.Ready
            return
        }
        stop()
        val request = DownloadManager.Request(Uri.parse(release.url))
            .setTitle("Visor ${release.version}")
            .setAllowedOverMetered(anyNetwork).setAllowedOverRoaming(false)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(context, FOLDER, part(release).name)
        val id = try {
            downloads.enqueue(request)
        } catch (_: IllegalArgumentException) {
            // The person has turned the phone's download manager off.
            _step.value = UpdateStep.Failed()
            return
        }
        prefs.edit().putLong(KEY_DOWNLOAD, id).putString(KEY_VERSION, release.version).apply()
        _step.value = UpdateStep.Coming(0)
        follow(release)
    }

    @Synchronized
    fun stop() {
        following?.cancel()
        forget()
        release?.let { part(it).delete() }
        _step.value = UpdateStep.Out
    }

    @Synchronized
    private fun follow(release: Release) {
        val id = prefs.getLong(KEY_DOWNLOAD, -1)
        following = scope.launch {
            while (isActive) {
                var now = look(id)
                if (now == UpdateStep.Checking) {
                    if (!settle(now)) return@launch
                    val right = part(release).length() == release.bytes && (release.sha256.isEmpty() || hash(part(release)) == release.sha256)
                    if (!isActive) return@launch
                    now = if (right && part(release).renameTo(file(release))) UpdateStep.Ready else UpdateStep.Failed()
                    if (now != UpdateStep.Ready) log.add("Update: Visor ${release.version} came but is not the file it should be")
                }
                if (!settle(now) || now !is UpdateStep.Coming) return@launch
                delay(LOOK_MS)
            }
        }
    }

    // False when Stop, or another release, came in between: the record of a download may be the next one's by now.
    private fun CoroutineScope.settle(now: UpdateStep): Boolean = synchronized(this@UpdateInstall) {
        if (!isActive) return false
        if (now !is UpdateStep.Coming && now != UpdateStep.Checking) forget()
        _step.value = now
        true
    }

    private fun look(id: Long): UpdateStep = downloads.query(DownloadManager.Query().setFilterById(id)).use { row ->
        // Cancelled from its notification.
        if (row == null || !row.moveToFirst()) return UpdateStep.Out
        fun number(column: String) = row.getLong(row.getColumnIndexOrThrow(column))
        val done = number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR).coerceAtLeast(0)
        val why = number(DownloadManager.COLUMN_REASON).toInt()
        when (number(DownloadManager.COLUMN_STATUS).toInt()) {
            DownloadManager.STATUS_SUCCESSFUL -> UpdateStep.Checking
            DownloadManager.STATUS_FAILED -> UpdateStep.Failed(noSpace = why == DownloadManager.ERROR_INSUFFICIENT_SPACE)
            DownloadManager.STATUS_PAUSED -> UpdateStep.Coming(done, forWifi = why == DownloadManager.PAUSED_QUEUED_FOR_WIFI, stalled = why != DownloadManager.PAUSED_QUEUED_FOR_WIFI)
            else -> UpdateStep.Coming(done)
        }
    }

    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(file.inputStream(), digest).use { input ->
            val buffer = ByteArray(1 shl 20)
            while (input.read(buffer) >= 0) { }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Hands the file to Android, whose install ends Visor: not while something runs that this would cut off. */
    fun install() {
        val release = release ?: return
        if (_step.value == UpdateStep.Installing) return
        if (inUse(live.get().running.value, assistant.get().liveAiPhase.value, media.get().importing.value) != null) return
        _step.value = UpdateStep.Installing
        scope.launch {
            try {
                commit(release)
            } catch (e: Exception) {
                log.add("Update: Android did not take Visor ${release.version}: ${e.message}")
                _step.value = UpdateStep.NotInstalled
                return@launch
            }
            // Its dialog was left without an answer.
            delay(ANSWER_MS)
            _step.compareAndSet(UpdateStep.Installing, UpdateStep.Ready)
        }
    }

    private fun commit(release: Release) {
        val file = file(release)
        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            // Android asks all the same when it wants to, such as the first time.
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite(file.name, 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            // Written at once: the install ends this process.
            prefs.edit().putString(KEY_STARTED, release.version).commit()
            // Android fills in its answer, so the intent must be mutable.
            val answer = Intent(context, InstallAnswer::class.java)
            session.commit(PendingIntent.getBroadcast(context, id, answer, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
        }
    }

    internal fun answered(intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val ask = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                runCatching { context.startActivity(checkNotNull(ask).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { _step.value = UpdateStep.NotInstalled }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> _step.value = UpdateStep.Ready
            else -> {
                log.add("Update: Android did not install it ($status: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)})")
                _step.value = if (status == PackageInstaller.STATUS_FAILURE_STORAGE) UpdateStep.Failed(noSpace = true) else UpdateStep.NotInstalled
            }
        }
    }

    /** Whether Visor itself installed [version], which runs now. True once. */
    fun installed(version: String): Boolean {
        val started = prefs.getString(KEY_STARTED, null)
        prefs.edit().remove(KEY_STARTED).apply()
        return started == version
    }

    private companion object {
        const val FOLDER = "update"
        const val KEY_DOWNLOAD = "download"
        const val KEY_VERSION = "version"
        const val KEY_STARTED = "started"
        const val LOOK_MS = 500L
        const val ANSWER_MS = 180_000L
    }
}

/** Android's answers to an install: that it wants to ask the person, or how it ended. */
@AndroidEntryPoint
class InstallAnswer : BroadcastReceiver() {
    @Inject lateinit var install: UpdateInstall

    override fun onReceive(context: Context, intent: Intent) = install.answered(intent)
}
