package com.macedonga.visor.desktop

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.LinkedBlockingQueue

/**
 * What Visor did, for whoever has to find out why something broke: a line an event, in English whatever the
 * language on screen, in [dir]. The newest file is `visor.log`; a full one steps down to `visor.1.log` and on, and
 * the fifth goes. Lines are handed to one thread that writes them every moment, so nothing waits on the disk.
 * A secret is never written: what looks like one is cut out on the way in.
 */
class Log(val dir: File) {
    /** Also the D lines: each second of a copy, each request. The person turns it on, and it ends by itself. */
    @Volatile
    var detailed = false

    val began = System.currentTimeMillis()
    private val lines = LinkedBlockingQueue<String>()
    private val file = File(dir, NAME)
    private var writer: Thread? = null

    /** One part of the app, as the lines name it. */
    inner class Area(private val name: String) : (String) -> Unit {
        fun i(message: String) = write('I', name, message)
        fun w(message: String) = write('W', name, message)
        fun e(message: String, error: Throwable? = null) = write('E', name, if (error == null) message else message + ": " + trace(error))

        /** Only while the log is [detailed]: what it says is worked out only then. */
        fun d(message: () -> String) {
            if (detailed) write('D', name, message())
        }

        // A line from a part that names itself: "Link: connected" is "connected" here, the area says the rest. Such a
        // part has one kind of line, so one that tells of a failure is marked by its words.
        override fun invoke(line: String) = write(if (WRONG.containsMatchIn(line)) 'W' else 'I', name, line.replaceFirst(OWN, ""))
    }

    fun area(name: String) = Area(name)

    @Synchronized
    fun start() {
        if (writer != null) return
        runCatching {
            dir.mkdirs()
            // What nobody wrote to for two weeks is of no use to anyone.
            dir.listFiles()?.filter { it.isFile && System.currentTimeMillis() - it.lastModified() > KEEP_MS }?.forEach { it.delete() }
        }
        writer = Thread({
            while (true) {
                try {
                    Thread.sleep(EVERY_MS)
                } catch (e: InterruptedException) {
                    return@Thread
                }
                flush()
            }
        }, "visor-log").apply {
            isDaemon = true
            start()
        }
        Runtime.getRuntime().addShutdownHook(Thread { flush() })
    }

    private fun write(level: Char, area: String, message: String) {
        // More than this waiting means the disk is gone: the app does not fill its memory for a log.
        if (lines.size > WAITING) return
        val stamp = STAMP.format(OffsetDateTime.now())
        lines.add("$stamp $level ${area.padEnd(7)} ${scrub(message).trimEnd().replace("\n", "\n    ")}")
    }

    /** Puts what is waiting on the disk now: before the app goes, and before the files are read. */
    @Synchronized
    fun flush() {
        val batch = ArrayList<String>()
        lines.drainTo(batch)
        if (batch.isEmpty()) return
        try {
            dir.mkdirs()
            if (file.length() > LIMIT) turn()
            file.appendText(batch.joinToString("\n", postfix = "\n"))
        } catch (e: Exception) {
            // A log that cannot be written must not take the app with it.
        }
    }

    private fun turn() {
        File(dir, "visor.$OLDER.log").delete()
        for (n in OLDER - 1 downTo 1) File(dir, "visor.$n.log").renameTo(File(dir, "visor.${n + 1}.log"))
        file.renameTo(File(dir, "visor.1.log"))
    }

    /** Every file of the log, oldest first. */
    fun files(): List<File> {
        flush()
        return ((OLDER downTo 1).map { File(dir, "visor.$it.log") } + file).filter { it.isFile }
    }

    companion object {
        const val NAME = "visor.log"
        private const val LIMIT = 2L * 1024 * 1024
        private const val OLDER = 4
        private const val KEEP_MS = 14L * 24 * 60 * 60 * 1000
        private const val EVERY_MS = 250L
        private const val WAITING = 20_000
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx")
        private val OWN = Regex("^[A-Z][a-z]+: ")
        private val WRONG = Regex("""(?i)\b(fail(ed|s)?|error|could not|cannot|not written|refused|turned .* away|timed out|gave up|is taken|no decoder|ended after)\b""")
        private val SECRETS = listOf(
            Regex("vsr_[A-Za-z0-9_-]{6,}") to "[secret]",
            Regex("(?i)\\b(token|code|secret|password|key)=[^\\s&\"']+") to "$1=[secret]",
            Regex("(?i)\\b(authorization|bearer)(:?\\s+)\\S+(\\s+[A-Za-z0-9._~+/=-]{12,})?") to "$1$2[secret]",
        )

        /** [text] without what opens a door: a token, a code, a header that carries one. */
        fun scrub(text: String): String = SECRETS.fold(text) { now, (what, with) -> what.replace(now, with) }

        fun trace(error: Throwable): String = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString().trim()
    }
}
