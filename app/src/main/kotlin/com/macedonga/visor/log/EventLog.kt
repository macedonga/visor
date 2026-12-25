package com.macedonga.visor.log

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.connection.DataFetcher
import com.macedonga.visor.connection.PhoneInternet
import com.macedonga.visor.connection.words
import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.ChatGptPlan
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.assistant.SVC_ASSISTANT
import com.macedonga.visor.core.assistant.Timers
import com.macedonga.visor.core.assistant.mcp.McpHub
import com.macedonga.visor.core.assistant.muse.MuseAccount
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesWifi
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.connection.Shutter
import com.macedonga.visor.core.media.Albums
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.core.media.MediaImport
import com.macedonga.visor.core.media.SVC_HN_SCREENCAST
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.transport.LeKeeper
import com.macedonga.visor.phone.PhoneActions
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.RandomAccessFile
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** What happened, in order, on this run and the ones before it. A debug build keeps every line between runs. */
@Singleton
class EventLog private constructor(context: Context, file: File) :
    FoldedLog(DiskLog(file), if (BuildConfig.DEBUG) null else KEPT) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(context, File(context.filesDir, "events.log"))

    init {
        // Read before the first line is written: an end older than the file is not the last run's.
        val ended = lastEnd(context, file.lastModified())
        add("Visor ${BuildConfig.VERSION_NAME} started" + ended?.let { ". The last run ended: $it" }.orEmpty())
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                add("App: crashed, ${crashWords(error)}")
                save()
            }
            next?.uncaughtException(thread, error)
        }
    }

    override fun add(text: String) {
        // Debug builds mirror the log to logcat, so a run can be followed over adb.
        if (BuildConfig.DEBUG) Log.i("Visor", text)
        super.add(text)
    }
}

private class DiskLog(private val file: File) : LogFile {
    override fun read(): String = if (file.exists()) file.readText() else ""

    override fun write(at: Long, bytes: ByteArray) = RandomAccessFile(file, "rw").use {
        it.seek(at)
        it.write(bytes)
        it.setLength(at + bytes.size)
    }
}

/** What broke and where. Not the error's message, which can quote what a person wrote. */
private fun crashWords(error: Throwable): String {
    val cause = generateSequence(error) { it.cause }.last()
    val place = cause.stackTrace.firstOrNull { it.className.startsWith("com.macedonga.visor") } ?: cause.stackTrace.firstOrNull()
    return "${cause.javaClass.name} at $place"
}

/** Why Android ended the last run, which wrote its last line at [written]; null before the first run. */
private fun lastEnd(context: Context, written: Long): String? {
    val exit = runCatching {
        context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 0).firstOrNull { it.processName == context.packageName }
    }.getOrNull()
    if (exit == null || exit.timestamp < written) {
        val started = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        return if (written == 0L) null else if (written < started) "the phone was off or restarted" else "Android does not say why"
    }
    val at = Instant.ofEpochMilli(exit.timestamp).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
    return "${endWords(exit)} at $at" + exit.description?.let { " ($it)" }.orEmpty()
}

private fun endWords(exit: ApplicationExitInfo): String = when (exit.reason) {
    ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "it crashed"
    ApplicationExitInfo.REASON_ANR -> "it stopped answering"
    ApplicationExitInfo.REASON_LOW_MEMORY -> "the phone was low on memory"
    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Android found it used too much"
    ApplicationExitInfo.REASON_USER_REQUESTED -> "it was stopped, closed or updated by hand"
    ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "it was updated"
    ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "a permission changed"
    ApplicationExitInfo.REASON_SIGNALED -> "signal ${exit.status}"
    else -> "reason ${exit.reason}, status ${exit.status}"
}

/** A responder's scope: a failed job leaves the others running and logs "[name]: failed". */
fun responderScope(log: EventLog, name: String, dispatcher: CoroutineDispatcher = Dispatchers.IO) =
    CoroutineScope(SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, e -> log.add("$name: failed: $e") })

/** Puts the notes of the connection, media, settings, assistant and phone parts in the event log. */
@Singleton
class LogFeed @Inject constructor(
    private val log: EventLog,
    private val connection: GlassesConnection,
    keeper: LeKeeper,
    media: MediaImport,
    albums: Albums,
    settings: GlassesSettings,
    wifi: GlassesWifi,
    live: LiveStream,
    assistant: Assistant,
    tools: McpHub,
    timers: Timers,
    hearing: Hearing,
    shutter: Shutter,
    phone: PhoneActions,
    chatGpt: ChatGptPlan,
    muse: MuseAccount,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        scope.launch {
            var last = GlassesState()
            connection.state.collect { state ->
                linkNotes(last, state) { connection.handshake }.forEach(::add)
                last = state
            }
        }
        scope.launch {
            val lines = MessageLines()
            connection.serviceData.collect { data ->
                // svc15 logs itself; the tunnel, the fetcher and screencast chunks are too many to list.
                if (data.serviceId in QUIET) return@collect
                lines.line(data.serviceId, data.messageType, data.payload.size)?.let(::add)
                // Debug builds also print the bytes, so a service Visor does not answer can be read over adb.
                if (BuildConfig.DEBUG) {
                    Log.i("VisorSvc", "svc ${data.serviceId} type ${data.messageType} " + data.payload.toHexString(0, minOf(400, data.payload.size)))
                }
            }
        }
        listOf(
            "Warning: " to connection.warnings,
            "Media: " to media.notes,
            "Albums: " to albums.notes,
            "Settings: " to settings.notes,
            "Wi-Fi networks: " to wifi.notes,
            "Live: " to live.notes,
            "Assistant: " to assistant.notes,
            "Tools: " to tools.notes,
            "" to keeper.notes,
            "Timers: " to timers.notes,
            "Hearing: " to hearing.notes,
            "Capture: " to shutter.notes,
            "Phone: " to phone.notes,
            "Custom wake word: " to assistant.wakeWord.notes,
            "ChatGPT: " to chatGpt.notes,
            "Muse: " to muse.notes,
        ).forEach { (tag, notes) -> scope.launch { notes.collect { add(tag + it) } } }
    }

    private fun add(text: String) = log.add(text)

    private companion object {
        val QUIET = setOf(SVC_ASSISTANT, DataFetcher.SVC, PhoneInternet.SVC, SVC_HN_SCREENCAST)
    }
}
