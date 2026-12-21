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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** Everything that lives as long as the app does. With [fake], the phone is one made of nothing on this computer. */
class App(dir: File, fake: Boolean) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fakePhone = if (fake) FakePhone(dir).also { it.start() } else null
    val journal = Journal(File(dir, "visor.log"))
    val store = LinkStore(dir)
    val dialer = Dialer(store.identity, Platform.version, Platform.computerName, Platform.osName)
    val link = if (fakePhone != null) {
        PhoneLink(store, dialer, Platform.version, look = { listOf(fakePhone.address) }, networks = { "" }, log = journal::add)
    } else {
        PhoneLink(store, dialer, Platform.version, log = journal::add)
    }
    // The fake phone's drawings stay out of the person's pictures.
    val prefs = if (fake) Prefs(File(dir, "prefs.json"), File(dir, "Pictures")) else Prefs(File(dir, "prefs.json"))
    val ledger = Ledger(File(dir, "imported.json"))
    val phone = Phone(link, scope, File(dir, "last.json"), ledger::local)
    val importer = Importer(phone, dialer, prefs, ledger, scope)
    val thumbs = Thumbs(phone, dialer, ledger, if (fake) File(dir, "thumbs") else File(Platform.cache, "thumbs"), scope)
    val views = Views(phone, dialer, ledger, if (fake) File(dir, "cache") else File(Platform.cache, "view"))
    val player = Player(scope)
    val camera = Camera(prefs, dir, scope, journal::add)
    val live = LiveCamera(phone, camera, scope, journal::add)
    val local = Local(prefs, phone, importer, ledger, live, scope, journal::add)
    val automations = Automations(File(dir, "automations.json"), phone, importer, prefs, ledger, live, { local.liveAddress }, scope, journal::add)
    val updates = Updates(Platform.version, scope)

    /** What stands between the person and leaving a page with work not kept. */
    val leave = Leave()

    fun start() {
        journal.add("Visor ${Platform.version} on ${System.getProperty("os.name")}, as ${Platform.computerName}")
        // A window that dies with nothing said is the worst kind of failure: whatever kills a thread is written down.
        Thread.setDefaultUncaughtExceptionHandler { thread, error -> journal.add("Uncaught on ${thread.name}", error) }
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
                if (now - last > WAKE_TICK_MS * 5) link.retry()
                last = now
            }
        }
        automations.start()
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

    fun close() {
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
    }
}

/**
 * A page with work not kept answers here before the person is taken elsewhere. It says true when it has asked them,
 * and goes on with what it was handed once they have answered.
 */
class Leave {
    var ask: ((then: () -> Unit) -> Boolean)? = null
}
