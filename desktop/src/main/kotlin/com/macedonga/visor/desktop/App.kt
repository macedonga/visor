package com.macedonga.visor.desktop

import com.macedonga.visor.core.link.Dialer
import com.macedonga.visor.core.link.LinkCode
import com.macedonga.visor.core.link.LinkStore
import com.macedonga.visor.core.link.PhoneLink
import com.macedonga.visor.desktop.fake.FakePhone
import com.macedonga.visor.desktop.update.Updates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** Everything that lives as long as the app does. With [fake], the phone is one made of nothing on this computer. */
class App(val dir: File, fake: Boolean, desk: Desk = Desk.own) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fakePhone = if (fake) FakePhone(dir).also { it.start() } else null
    val log = Log(File(dir, "logs"))
    private val said = log.area("app")
    val store = LinkStore(dir)
    val dialer = Dialer(store.identity, Platform.version, Platform.computerName, Platform.osName)

    // The link names its own lines: the ones about the code go under their own area.
    private val linkLog: (String) -> Unit = { line -> if (line.startsWith("Pairing: ")) log.area("pair")(line) else log.area("link")(line) }
    val link = if (fakePhone != null) {
        PhoneLink(store, dialer, Platform.version, look = { listOf(fakePhone.address) }, networks = { "" }, log = linkLog)
    } else {
        PhoneLink(store, dialer, Platform.version, log = linkLog)
    }
    // The fake phone's drawings stay out of the person's pictures.
    val prefs = if (fake) Prefs(File(dir, "prefs.json"), File(dir, "Pictures")) else Prefs(File(dir, "prefs.json"))
    val ledger = Ledger(File(dir, "imported.json"))
    val phone = Phone(link, scope, File(dir, "last.json"), ledger::local, log.area("glasses"))

    /** What can be made again, and so may be emptied: the small pictures and what was fetched to look at. */
    val caches = if (fake) listOf(File(dir, "thumbs"), File(dir, "cache")) else listOf(File(Platform.cache, "thumbs"), File(Platform.cache, "view"))
    val importer = Importer(phone, dialer, prefs, ledger, scope, log.area("import"))
    val thumbs = Thumbs(phone, dialer, ledger, caches[0], scope, log.area("thumbs"))
    val views = Views(phone, dialer, ledger, caches[1])
    val player = Player(scope)
    val camera = Camera(prefs, dir, scope, log.area("webcam"))
    val live = LiveCamera(phone, camera, scope, log.area("live"))
    val local = Local(prefs, phone, importer, ledger, live, scope, log.area("api"))
    val automations = Automations(File(dir, "automations.json"), phone, importer, prefs, ledger, live, { local.liveAddress }, scope, log.area("auto"))
    val assist = Assist(prefs, phone, importer, ledger, live, automations, scope, log.area("assist"), desk)
    val updates = Updates(Platform.version, scope, { prefs.value.value.autoCheck }, log.area("update"))
    val diagnostics = Diagnostics(this)

    /** What stands between the person and leaving a page with work not kept. */
    val leave = Leave()

    fun start() {
        // The log of before there were several of them.
        File(dir, Log.NAME).delete()
        speak(prefs.value.value.language)
        log.detailed = prefs.value.value.detailedUntil > System.currentTimeMillis()
        log.start()
        fun p(name: String) = System.getProperty(name).orEmpty()
        said.i("start: Visor ${Platform.version} on ${p("os.name")} ${p("os.version")} ${p("os.arch")}, Java ${p("java.vendor")} ${p("java.version")}, as ${Platform.computerName}, data in $dir" + if (log.detailed) ", detailed" else "")
        // A window that dies with nothing said is the worst kind of failure: whatever kills a thread is written down.
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            said.e("uncaught on ${thread.name}", error)
            log.flush()
        }
        // The details end by themselves, a day after they were asked for.
        scope.launch {
            while (true) {
                val until = prefs.value.value.detailedUntil
                if (until != 0L && until <= System.currentTimeMillis()) detail(false)
                delay(DETAIL_TICK_MS)
            }
        }
        link.start(scope)
        phone.start()
        importer.start()
        thumbs.start()
        camera.start()
        // A computer that slept wakes with a dead link: a clock that jumped says so, and the phone is asked at once.
        scope.launch {
            var last = System.currentTimeMillis()
            while (true) {
                delay(WAKE_TICK_MS)
                val now = System.currentTimeMillis()
                if (now - last > WAKE_TICK_MS * 5) {
                    said.i("awake after ${(now - last) / 1000} s with the clock stopped: asking for the phone")
                    link.retry()
                }
                last = now
            }
        }
        automations.start()
        assist.start()
        local.start()
        updates.start()
    }

    /** A new code for the pairing screen. The fake phone reads it by itself after a moment, as a person would. */
    fun code(): LinkCode = LinkCode.fresh(store.identity).also { code ->
        fakePhone?.let { phone ->
            scope.launch {
                delay(FAKE_READS_MS)
                phone.read(code)
            }
        }
    }

    /** How much the small pictures and what was fetched to look at take on the disk. */
    suspend fun cached(): Long = withContext(Dispatchers.IO) {
        caches.sumOf { dir -> runCatching { dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L) }
    }

    /** Empties them: all of it can be made again. False when nothing could be taken away. */
    suspend fun emptyCaches(): Boolean {
        val before = cached()
        withContext(Dispatchers.IO) {
            for (dir in caches) runCatching { dir.walkBottomUp().filter { it.isFile }.forEach { it.delete() } }
        }
        val after = cached()
        said.i("cache emptied: ${before / 1024} KB before, ${after / 1024} KB left")
        return after < before || before == 0L
    }

    /** The log with its details, for a day from now, or without them again. */
    fun detail(on: Boolean) {
        prefs.change { it.copy(detailedUntil = if (on) System.currentTimeMillis() + DETAIL_MS else 0) }
        if (on) log.detailed = true
        said.i(if (on) "detailed logging on for 24 h" else "detailed logging off")
        if (!on) log.detailed = false
    }

    fun close() {
        said.i("stop after ${(System.currentTimeMillis() - log.began) / 1000} s")
        log.flush()
        // The glasses' camera does not stay on for a program that is gone.
        live.stop()
        camera.close()
        local.close()
        player.close()
        scope.cancel()
        fakePhone?.stop()
    }

    private companion object {
        const val FAKE_READS_MS = 2_500L
        const val WAKE_TICK_MS = 2_000L
        const val DETAIL_MS = 24L * 60 * 60 * 1000
        const val DETAIL_TICK_MS = 30_000L
    }
}

/**
 * A page with work not kept answers here before the person is taken elsewhere. It says true when it has asked them,
 * and goes on with what it was handed once they have answered.
 */
class Leave {
    var ask: ((then: () -> Unit) -> Boolean)? = null
}
