package com.macedonga.visor.desktop

import com.macedonga.visor.core.link.Link
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.core.link.PhoneReport
import com.macedonga.visor.kit.protocol.SettingKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.awt.GraphicsEnvironment
import java.io.File
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone

/**
 * One text file that says what this computer, the phone and the glasses are and what Visor did, for a person to
 * read and attach to a report. Nothing is sent anywhere: the file is theirs. Names, serial numbers and the home
 * folder are replaced on the way out, the same stand-in for the same name all through the file, so its lines can
 * still be followed. Private addresses stay: they are what tells why a phone was not found.
 */
class Diagnostics(private val app: App, private val folders: List<File> = listOf(Platform.downloads, Platform.desktop, app.dir)) {
    /** When the file was last written, in this run. */
    val saved = MutableStateFlow<Long?>(null)

    /** Writes the file and returns it, or null when none of the places for it can be written. */
    suspend fun save(): File? = withContext(Dispatchers.IO) {
        val text = try {
            text()
        } catch (e: Exception) {
            app.log.area("app").e("the diagnostics file could not be put together", e)
            return@withContext null
        }
        val name = "visor-diagnostics-" + NAME.format(OffsetDateTime.now())
        for (folder in folders) {
            try {
                folder.mkdirs()
                var file = File(folder, "$name.txt")
                var n = 2
                while (file.exists()) file = File(folder, "$name-${n++}.txt")
                file.writeText(text)
                app.log.area("app").i("diagnostics saved, ${text.length / 1024} KB")
                saved.value = System.currentTimeMillis()
                return@withContext file
            } catch (e: Exception) {
                app.log.area("app").w("diagnostics not written to $folder: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        null
    }

    /** The address of the form for a report, with what is known already filled in. No name and no serial is in it. */
    fun report(): String {
        val phone = phone()
        val status = app.phone.status.value
        val fields = listOf(
            "template" to "bug_report.yml", "title" to "Desktop: ",
            "desktop" to Platform.version, "version" to phone?.app.orEmpty(),
            "phone" to listOfNotNull(facts["device"], facts["system"]).joinToString(", "),
            "glasses" to listOfNotNull(status?.model, status?.firmware).joinToString(", "),
        ).filter { it.second.isNotEmpty() }
        return ISSUES + "?" + fields.joinToString("&") { (name, value) -> name + "=" + java.net.URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20") }
    }

    private fun phone() = when (val s = app.phone.state.value) {
        is LinkState.Connected -> s.phone
        is LinkState.Searching -> s.phone
        is LinkState.Refused -> s.phone
        LinkState.Unlinked -> null
    }

    internal suspend fun text(): String {
        val names = Names(app)
        val head = buildString {
            part("Visor")
            line("version", Platform.version)
            line("saved", STAMP.format(OffsetDateTime.now()))
            line("running for", span(System.currentTimeMillis() - app.log.began))
            val until = app.prefs.value.value.detailedUntil
            line("detailed logging", if (app.log.detailed) "on until ${STAMP.format(Instant.ofEpochMilli(until).atZone(ZoneId.systemDefault()))}" else "off")
            computer()
            link()
            glasses()
            choices()
            imports()
            changed()
            part("Phone log")
            append(phoneLog()).append('\n')
        }
        val crashes = buildString {
            part("Crashes")
            val files = crashFiles()
            if (files.isEmpty()) append("none\n")
            for (file in files) append("-- ").append(file.name).append(" --\n").append(runCatching { file.readText().take(CRASH_MOST) }.getOrDefault("not readable")).append('\n')
        }
        // The log last, and its newest lines first to be kept: the file stays one a form takes.
        val room = MOST - head.length - crashes.length
        val log = app.log.files().joinToString("") { runCatching { it.readText() }.getOrDefault("") }
        val kept = if (log.length <= room) log else "(the older lines are left out)\n" + log.takeLast(room.coerceAtLeast(0)).substringAfter('\n')
        return names.clean(head + "\n== This computer's log ==\n" + kept + "\n" + crashes).replace("\r\n", "\n")
    }

    private fun StringBuilder.part(name: String) {
        if (isNotEmpty()) append('\n')
        append("== ").append(name).append(" ==\n")
    }

    private fun StringBuilder.line(name: String, value: Any?) {
        append(name).append(": ").append(value ?: "unknown").append('\n')
    }

    private fun StringBuilder.computer() {
        part("This computer")
        fun p(name: String) = System.getProperty(name).orEmpty()
        line("system", "${p("os.name")} ${p("os.version")} ${p("os.arch")}")
        line("java", "${p("java.vendor")} ${p("java.version")} (${p("java.vm.name")})")
        line("renderer", p("skiko.renderApi").ifEmpty { "the default for this system" })
        runCatching {
            if (!GraphicsEnvironment.isHeadless()) {
                for (screen in GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices) {
                    val bounds = screen.defaultConfiguration.bounds
                    line("screen", "${bounds.width}x${bounds.height} at scale ${screen.defaultConfiguration.defaultTransform.scaleX}")
                }
            }
        }
        line("locale", Locale.getDefault().toLanguageTag() + ", words in " + (app.prefs.value.value.language ?: "the system's language"))
        line("time zone", TimeZone.getDefault().id)
        line("free where the data is", size(app.dir.usableSpace))
        line("free where imports go", size(app.prefs.folder.let { generateSequence(it) { up -> up.parentFile }.firstOrNull { up -> up.exists() } }?.usableSpace ?: 0))
        val memory = Runtime.getRuntime()
        line("memory", "${size(memory.totalMemory() - memory.freeMemory())} in use, ${size(memory.maxMemory())} at most")
        // The road out, found without sending anything: a socket that is only pointed somewhere says which address it would use.
        val out = runCatching { DatagramSocket().use { it.connect(InetAddress.getByName("192.0.2.1"), 9); it.localAddress.hostAddress } }.getOrNull()
        runCatching {
            for (card in NetworkInterface.getNetworkInterfaces()) {
                if (!card.isUp || card.isLoopback) continue
                val addresses = card.interfaceAddresses.filter { it.address is Inet4Address }
                if (addresses.isEmpty()) continue
                val told = (card.displayName + " " + card.name).lowercase()
                val kind = when {
                    listOf("tailscale", "wireguard", "vpn", "tun", "tap", "zerotier", "utun").any { it in told } -> "vpn"
                    listOf("wi-fi", "wifi", "wireless", "wlan", "802.11").any { it in told } -> "wi-fi"
                    else -> "wired"
                }
                line("network", "$kind " + addresses.joinToString(", ") { "${it.address.hostAddress}/${it.networkPrefixLength}" } + if (addresses.any { it.address.hostAddress == out }) ", the way out" else "")
            }
        }
    }

    private fun StringBuilder.link() {
        part("Phone link")
        val state = app.phone.state.value
        val phone = phone()
        line("state", when (state) {
            is LinkState.Connected -> "connected at ${state.session.address.hostString}:${state.session.address.port}"
            is LinkState.Searching -> "looking for the phone for ${span(System.currentTimeMillis() - state.since)}"
            is LinkState.Refused -> "refused: ${state.refusal.code}"
            LinkState.Unlinked -> "no phone is linked"
        })
        if (phone == null) return
        line("phone's Visor", phone.app.ifEmpty { "?" })
        if (phone.added > 0) line("linked", STAMP.format(Instant.ofEpochMilli(phone.added).atZone(ZoneId.systemDefault())))
        if (phone.seen > 0) line("last answered", STAMP.format(Instant.ofEpochMilli(phone.seen).atZone(ZoneId.systemDefault())))
        line("where it answered", phone.addresses.joinToString(", ").ifEmpty { "nowhere yet" })
        if (state is LinkState.Connected) {
            line("link version", "${state.session.answer.link}, oldest ${state.session.answer.oldest}")
            line("kit", "protocol=${state.kit.protocol} visor=${state.kit.visor} granted=${state.kit.granted.joinToString(",") { it.id }}")
            line("link methods", state.session.answer.methods.entries.joinToString(" ") { "${it.key}:${it.value}" })
            line("kit methods", state.kit.methods.size.toString() + ", topics " + state.kit.topics.size)
        }
    }

    private fun StringBuilder.glasses() {
        part("Glasses")
        val pairs = app.phone.pairs.value
        val status = app.phone.status.value
        if (pairs.isEmpty() && status == null) append("none known\n")
        for (pair in pairs) {
            line("pair", "${pair.serial} product=${pair.product ?: "?"} display=${pair.display} link=${pair.link.id}" + if (pair.active) " in use" else "")
        }
        if (status != null) {
            line("in use", "${status.serial ?: "none"} model=${status.model ?: "?"} firmware=${status.firmware ?: "?"} link=${status.link.id}" +
                " battery=${status.battery ?: "?"} charging=${status.charging} worn=${status.worn} folded=${status.folded} case=${status.caseBattery ?: "?"}")
        }
    }

    private fun StringBuilder.choices() {
        part("Visor's settings")
        val c = app.prefs.value.value
        val start = runCatching { Autostart.read() }.getOrNull()
        line("import folder", (if (app.prefs.folder.path.startsWith(System.getProperty("user.home").orEmpty())) "in the home folder" else "outside the home folder") + if (app.prefs.folder.isDirectory) "" else ", missing")
        line("import", "by itself=${c.autoImport} originals=${c.originals}")
        line("opens at login", start?.let { "${it.on}" + if (it.on && it.hidden) ", without a window" else "" })
        line("keeps running when closed", c.stays)
        line("checks for updates by itself", c.autoCheck)
        // On or off and where, never the token.
        line("local api", if (c.api) "on, port ${c.port}" else "off")
        line("live", "quality=${c.liveQuality} rate=${c.liveRate} sound=${c.liveAudio} camera switch=${c.camera} camera=${app.camera.state.value}")
        // Which kinds of things the assistant may do here and how it stands; what it did is in the log, by tool and never by what it was asked with.
        line("assistant", (if (c.assistant) "on" else "off") + " without=${c.assistantOff.sorted().joinToString(",").ifEmpty { "nothing" }} state=${app.assist.state.value}")
        val runs = app.automations.runs.value
        val list = app.automations.list.value
        line("automations", list.size)
        // What kinds of things each one waits for and does; never a command, an argument or an address.
        list.forEachIndexed { i, one ->
            val last = runs[one.id]?.maxByOrNull { it.at }
            line(
                "automation-${i + 1}",
                "on=${one.on}" + (if (one.paused) " paused" else "") + " when=${one.triggers.joinToString(",") { it.kind }} conditions=${one.conditions.size}" +
                    " steps=${Auto.flat(one.steps).joinToString(",") { it.kind }}" +
                    (last?.let { " last=${it.state}" + (it.step?.let { n -> " at step $n" } ?: "") + " by ${it.by}, ${it.ms} ms" } ?: " never ran"),
            )
        }
    }

    private fun StringBuilder.imports() {
        part("Imports")
        val marks = app.ledger.marks.value
        line("on this computer", marks.values.distinct().size)
        line("on the phone and not here", app.importer.fresh.value.size)
        app.importer.now.value?.let { line("now", "${it.done} of ${it.total}, ${it.step.name.lowercase()}") }
        val missed = app.importer.missed.value
        line("missed", if (missed.isEmpty()) "none" else missed.groupingBy { it.why.name.lowercase() }.eachCount().entries.joinToString(", ") { "${it.value} ${it.key}" })
    }

    private fun StringBuilder.changed() {
        part("Glasses settings changed")
        val changed = app.phone.settings.value.values.filter { setting ->
            val value = setting.value ?: return@filter false
            val default = setting.default ?: return@filter false
            value.toDoubleOrNull()?.let { it != default.toDoubleOrNull() } ?: (value != default)
        }.sortedBy { it.key }
        if (changed.isEmpty()) append("none\n")
        // A text is the person's own words: that it was changed is said, and what to is not.
        for (setting in changed) line(setting.key, if (setting.kind == SettingKind.STRING && setting.options.isEmpty()) "[text]" else setting.value)
    }

    /** What the phone says of itself and its last lines, as it hands them over. A phone that is away is no failure. */
    private suspend fun phoneLog(): String {
        val state = app.phone.state.value
        if (state !is LinkState.Connected) return if (state is LinkState.Unlinked) "not available: no phone is linked" else "not available: the phone is not connected"
        if (!state.session.serves(Link.REPORT)) return "not available: the phone's Visor is older than this"
        val report = try {
            withTimeoutOrNull(PHONE_MS) { JSON.decodeFromJsonElement(PhoneReport.serializer(), state.session.call(Link.REPORT)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return "not available: ${e.javaClass.simpleName}: ${e.message}"
        }
        if (report == null) return "not available: the phone did not answer in ${PHONE_MS / 1000} s"
        // From another machine: so much of it and no more, and nothing that is not a letter on a line.
        fun plain(text: String) = text.filter { !it.isISOControl() }.take(LINE_MOST)
        facts = report.facts.entries.take(FACTS_MOST).associate { plain(it.key) to plain(it.value) }
        return (facts.map { "${it.key}: ${it.value}" } + report.lines.takeLast(LINES_MOST).map(::plain)).joinToString("\n")
    }

    // What the phone last said of itself: the report's form asks for the phone and its system.
    @Volatile
    private var facts: Map<String, String> = emptyMap()

    // What Java leaves behind when it dies on its own: in the folder it ran in, or with the temporary files.
    private fun crashFiles(): List<File> = listOf(System.getProperty("user.dir"), System.getProperty("java.io.tmpdir")).mapNotNull { it?.let(::File) }.distinct()
        .flatMap { dir -> runCatching { dir.listFiles { file -> file.isFile && CRASH.matches(file.name) }?.toList() }.getOrNull().orEmpty() }
        .filter { System.currentTimeMillis() - it.lastModified() < CRASH_KEEP_MS }
        // Only Visor's own: another program made with Java dies into the same folder.
        .filter { file -> runCatching { file.bufferedReader().use { r -> CharArray(CRASH_LOOK).let { String(it, 0, r.read(it).coerceAtLeast(0)) } } }.getOrDefault("").contains("visor", ignoreCase = true) }
        .sortedBy { it.lastModified() }.takeLast(CRASH_FILES)

    /** What stands in for each name in one file. */
    private class Names(app: App) {
        private val swaps = ArrayList<Pair<String, String>>()

        init {
            fun put(name: String?, with: String) {
                if (name != null && name.length >= 3 && swaps.none { it.first == name }) swaps += name to with
            }
            // A folder the person chose may be named after them, or after what is in it.
            put(app.prefs.folder.path, "[import folder]")
            val home = System.getProperty("user.home").orEmpty()
            put(home, "~")
            put(home.replace('\\', '/'), "~")
            app.phone.pairs.value.forEachIndexed { i, pair ->
                put(pair.serial, "pair-${i + 1}")
                put(pair.name, "pair-${i + 1}")
            }
            app.phone.status.value?.let { status ->
                val n = app.phone.pairs.value.indexOfFirst { it.serial == status.serial }.let { if (it < 0) app.phone.pairs.value.size else it } + 1
                put(status.serial, "pair-$n")
                put(status.name, "pair-$n")
            }
            (app.phone.state.value as? LinkState.Connected)?.let { put(it.phone.name, "phone") }
            (app.phone.state.value as? LinkState.Searching)?.let { put(it.phone.name, "phone") }
            (app.phone.state.value as? LinkState.Refused)?.let { put(it.phone.name, "phone") }
            put(Platform.computerName, "computer")
            app.automations.list.value.forEachIndexed { i, one ->
                put(one.name, "automation-${i + 1}")
                put(one.id, "automation-${i + 1}")
            }
            // The longer name first: one name inside another must not break it.
            swaps.sortByDescending { it.first.length }
        }

        // Versions of four numbers, which are no addresses: Java's, the phone's Visor, the glasses' firmware.
        private val versions = listOfNotNull(
            System.getProperty("java.version"), System.getProperty("java.runtime.version"), Platform.version,
            app.phone.status.value?.firmware, (app.phone.state.value as? LinkState.Connected)?.let { it.kit.visor },
            app.link.phone?.app,
        ).filter { IP.containsMatchIn(it) }.distinct().sortedByDescending { it.length }

        fun clean(text: String): String {
            var out = swaps.fold(text) { now, (name, with) -> now.replace(name, with) }
            versions.forEachIndexed { i, version -> out = out.replace(version, "\u0000$i\u0000") }
            out = MAC.replace(out) { "XX:XX:XX:XX:" + it.value.takeLast(5).replace('-', ':') }
            out = MAIL.replace(out, "[email]")
            out = IP.replace(out) { found ->
                val parts = found.value.split('.').map { it.toInt() }
                if (parts.any { it > 255 } || private(parts)) found.value else "[public ip]"
            }
            versions.forEachIndexed { i, version -> out = out.replace("\u0000$i\u0000", version) }
            return Log.scrub(out)
        }

        private fun private(p: List<Int>) = p[0] == 10 || p[0] == 127 || p[0] == 0 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168) ||
            (p[0] == 100 && p[1] in 64..127) || (p[0] == 169 && p[1] == 254)
    }

    private companion object {
        const val ISSUES = "https://github.com/macedonga/visor/issues/new"

        // A form takes 25 MB: this leaves room, and a text editor still opens it.
        const val MOST = 12 * 1024 * 1024
        const val PHONE_MS = 5_000L
        const val FACTS_MOST = 20
        const val LINES_MOST = 1000
        const val LINE_MOST = 2000
        val JSON = Json { ignoreUnknownKeys = true }
        const val CRASH_MOST = 200_000
        const val CRASH_LOOK = 64 * 1024
        const val CRASH_FILES = 3
        const val CRASH_KEEP_MS = 14L * 24 * 60 * 60 * 1000
        val CRASH = Regex("""hs_err_pid\d+\.log""")
        val NAME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm")
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx")
        val MAC = Regex("""\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b""")
        val MAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")

        // Four numbers and no more: a version of five is no address.
        val IP = Regex("""(?<![\d.])\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}(?![\d]|\.\d)""")

        fun size(bytes: Long): String = if (bytes >= 1L shl 30) "%.1f GB".format(Locale.ROOT, bytes / 1073741824.0) else "%.0f MB".format(Locale.ROOT, bytes / 1048576.0)

        fun span(ms: Long): String = when {
            ms >= 3_600_000 -> "${ms / 3_600_000} h ${ms / 60_000 % 60} min"
            ms >= 60_000 -> "${ms / 60_000} min"
            else -> "${ms / 1000} s"
        }
    }
}
