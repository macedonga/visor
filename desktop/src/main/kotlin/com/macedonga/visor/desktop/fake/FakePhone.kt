package com.macedonga.visor.desktop.fake

import com.macedonga.visor.core.link.Changed
import com.macedonga.visor.core.link.HomePose
import com.macedonga.visor.core.link.HomeState
import com.macedonga.visor.core.link.SeenPair
import com.macedonga.visor.core.link.Library
import com.macedonga.visor.core.link.LibraryFile
import com.macedonga.visor.core.link.LibraryItem
import com.macedonga.visor.core.link.LibraryPart
import com.macedonga.visor.core.link.Link
import com.macedonga.visor.core.link.LinkCode
import com.macedonga.visor.core.link.LinkServer
import com.macedonga.visor.core.link.LinkStore
import com.macedonga.visor.core.link.PhoneReport
import com.macedonga.visor.core.link.SettingNote
import com.macedonga.visor.core.link.SettingsSection
import com.macedonga.visor.core.link.SettingsTopic
import com.macedonga.visor.core.link.SettingsTopics
import com.macedonga.visor.kit.protocol.CaptureType
import com.macedonga.visor.kit.protocol.Failure
import com.macedonga.visor.kit.protocol.ImportRequest
import com.macedonga.visor.kit.protocol.Methods
import com.macedonga.visor.kit.server.Peer
import com.macedonga.visor.kit.testing.FakeFiles
import com.macedonga.visor.kit.testing.FakeVisor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.awt.Color
import java.awt.GradientPaint
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * A phone made of nothing, for working on the app without one: the kit's fake glasses behind a real door on this
 * computer, and a gallery of drawn pictures. Started with `--fake`.
 */
class FakePhone(dir: File) {
    val visor = FakeVisor()
    val library = FakeLibrary(visor)
    private val store = LinkStore(File(dir, "phone"))
    private val server = LinkServer(
        store, visor.dispatcher, { visor.caller }, library,
        mapOf(
            Link.SETTINGS_TOPICS to { _: JsonElement? -> Json.encodeToJsonElement(SettingsTopics.serializer(), TOPICS) },
            Link.HOME to { _: JsonElement? -> Json.encodeToJsonElement(HomeState.serializer(), home) },
            Link.REPORT to { _: JsonElement? ->
                Json.encodeToJsonElement(
                    PhoneReport.serializer(),
                    PhoneReport(mapOf("app" to "fake", "system" to "none", "device" to "A phone made of nothing"), listOf("12:00:00.000  Computers: a fake phone has no log")),
                )
            },
        ),
        app = "fake", name = { "Fake phone" }, poses = true,
    )

    /** What the fake phone's Home says of the glasses. Setting it tells the computers. */
    var home = HomeState(
        "connected", closed = false, battery = 82, case = 64, live = true, freeMb = 24_310, volume = 60, temperature = 31.4,
        pairs = listOf(SeenPair(SECOND, folded = true, inCase = true, freeMb = 11_020, volume = 35, temperature = 24.0)),
    )
        set(value) {
            field = value
            server.changed(Changed.HOME)
        }

    // A second pair, away in its case, so the list of pairs has something to pick.
    init {
        visor.pairs.add(SECOND, "Sunglasses")
    }

    // Any free port the first time, then the same one: a real phone's door does not move either.
    private var port = 0

    val address: InetSocketAddress get() = InetSocketAddress(InetAddress.getLoopbackAddress(), port)

    fun start() {
        server.start(port, InetAddress.getLoopbackAddress())
        port = server.port
        if (hand == null) hand = Thread(::hold, "fake-hand").apply { isDaemon = true }.also { it.start() }
    }

    private var hand: Thread? = null

    /** Makes the fake phone stop sending the pose of its pair, as a phone whose Home is not on screen does. */
    @Volatile
    var away = false

    // The pair on the fake Home, as a phone held in a hand shows it: temples as the Home says, a slow drift, and the
    // lean and slide a tilted phone gives, large enough to tell from the computer's own drift.
    private fun hold() {
        var fold = 1f
        val start = System.nanoTime()
        while (true) {
            Thread.sleep(16)
            if (!server.following.value || away) continue
            val now = System.nanoTime()
            val t = (now - start) / 1e9
            fold += ((if (home.closed) 1f else 0f) - fold) * 0.12f
            val side = (14 * sin(t * 1.9)).toFloat()
            val forward = (9 * sin(t * 1.3 + 1.0)).toFloat()
            server.pose(
                HomePose(
                    at = now / 1_000_000, left = fold, right = fold, framing = fold,
                    yaw = -side * 0.55f + (2.2 * sin(t * 2 * PI / 13.7)).toFloat(), pitch = forward * 0.3f, roll = (0.5 * sin(t * 2 * PI / 12.1)).toFloat(),
                    x = -side * 0.00028f, y = forward * 0.00012f,
                ),
            )
        }
    }

    fun stop() = server.stop()

    /** What the phone does when it reads the computer's code. */
    fun read(code: LinkCode) = server.offer(code)

    private companion object {
        const val SECOND = "FAKE-SECOND-PAIR"
        val TOPICS = SettingsTopics(
            product = null,
            topics = listOf(
                SettingsTopic("META_AI", "Meta AI", listOf(SettingsSection(keys = listOf("wakeword_enabled")))),
                SettingsTopic("CONTROLS", "Controls", listOf(SettingsSection(keys = listOf("head_nod_controls_enabled")))),
                SettingsTopic("SOUND", "Sound", listOf(SettingsSection(keys = listOf("notification_volume")))),
                SettingsTopic("CAMERA", "Camera", listOf(SettingsSection("Video", listOf("resolution_and_framerate")))),
            ),
            pins = listOf("wakeword_enabled", "head_nod_controls_enabled"),
            notes = mapOf(
                "wakeword_enabled" to SettingNote("\"Hey Meta\"", "The glasses listen for their wake word."),
                "notification_volume" to SettingNote("Notification volume"),
            ),
        )
    }
}

/** Drawn pictures over a few days, with videos and live photos that play, two of them still on the fake glasses. */
class FakeLibrary(private val visor: FakeVisor) : Library {
    private class Entry(val item: LibraryItem, val hue: Float, val bytes: ByteArray)

    private val entries: List<Entry> = build()

    override suspend fun items(): List<LibraryItem> = entries.map { entry ->
        val capture = entry.item.capture
        if (entry.item.onPhone || capture == null) entry.item else entry.item.copy(onPhone = FakeFiles.get("captures/$capture") != null)
    }

    override suspend fun thumb(key: String, px: Int): ByteArray? = entry(key)?.let { jpeg(picture(px, px * 3 / 4, it.hue)) }

    override fun open(key: String, part: String): LibraryFile? {
        val entry = entry(key) ?: return null
        val listed = entry.item.parts.firstOrNull { it.name == part } ?: return null
        val bytes = if (part == Library.MAIN) entry.bytes else ByteArray(listed.size.toInt()) { (it * 31).toByte() }
        return LibraryFile(listed.file, if (part == Library.MAIN) entry.item.mime else "application/octet-stream", bytes.size.toLong(), entry.item.time) {
            bytes.inputStream()
        }
    }

    private val scope = CoroutineScope(Dispatchers.Default)

    // As a real phone does it: all at once, and they land one after another.
    override suspend fun fetch(captures: List<String>): List<String> {
        val known = entries.mapNotNull { it.item.capture }.toSet()
        scope.launch {
            val glasses = visor.dispatcher.open(visor.caller, Nobody)
            for ((n, capture) in captures.filter { it in known }.withIndex()) {
                delay(LANDS_MS)
                glasses.call(n + 1L, Methods.CAPTURES_IMPORT.name, Json.encodeToString(ImportRequest.serializer(), ImportRequest(capture)))
            }
        }
        return captures.filter { it !in known }
    }

    // The fake glasses do not say when an import lands, so this looks.
    override val changes: Flow<Unit> = flow {
        var landed = 0
        while (true) {
            delay(500)
            val now = entries.count { it.item.capture != null && FakeFiles.get("captures/${it.item.capture}") != null }
            if (now != landed) {
                landed = now
                emit(Unit)
            }
        }
    }

    private fun entry(key: String) = entries.firstOrNull { it.item.key == key }

    private fun build(): List<Entry> {
        val random = Random(7)
        val zone = ZoneId.systemDefault()
        val stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
        val now = LocalDateTime.now().withMinute(12).withSecond(30).withNano(0)
        return (0 until COUNT).map { index ->
            val taken = now.minusDays((index / 6).toLong()).minusHours((index % 6) * 2L).minusMinutes(random.nextLong(50))
            val time = taken.atZone(zone).toInstant().toEpochMilli()
            val hue = random.nextFloat()
            val video = index % 9 == 4
            val live = index % 7 == 3 && !video
            val onGlasses = index < 2
            val name = "Visor_${stamp.format(taken)}"
            val bytes = when {
                video -> CLIP
                live -> motionPhoto(jpeg(picture(1600, 1200, hue)), CLIP)
                else -> jpeg(picture(1600, 1200, hue))
            }
            val type = if (video) CaptureType.VIDEO else if (live) CaptureType.LIVE else CaptureType.PHOTO
            val capture = if (onGlasses) visor.glasses.add(type, bytes, if (video) "video/mp4" else "image/jpeg").id else "capture-$index"
            val parts = buildList {
                add(LibraryPart(Library.MAIN, "$name.${if (video) "mp4" else "jpg"}", bytes.size.toLong()))
                if (!video && !live) add(LibraryPart(Library.STILL, "$name.heic", 48_000))
                add(LibraryPart(Library.IMU, "$name.imu", 6_000))
            }
            val item = LibraryItem(
                key = "fake-$index", type = type.id, time = time, name = parts.first().file,
                mime = if (video) "video/mp4" else "image/jpeg", size = bytes.size.toLong(),
                width = if (video) CLIP_WIDTH else 1600, height = if (video) CLIP_HEIGHT else 1200,
                durationMs = if (video) CLIP_MS else 0, capture = capture, onPhone = !onGlasses, parts = parts,
            )
            Entry(item, hue, bytes)
        }.sortedByDescending { it.item.time }
    }

    // The fake glasses answer to no one here: the gallery sees what landed.
    private object Nobody : Peer {
        override fun result(id: Long, result: String) = true
        override fun failure(id: Long, failure: Failure) = true
        override fun event(subscription: Long, event: String) = true
        override fun ended(subscription: Long, failure: Failure?) = true
        override fun closed() = Unit
    }

    private companion object {
        const val COUNT = 44
        const val LANDS_MS = 1_500L
        // A few seconds of test pattern, small enough to keep with the app.
        val CLIP: ByteArray by lazy { FakeLibrary::class.java.getResourceAsStream("/fake/clip.mp4")!!.use { it.readBytes() } }
        const val CLIP_WIDTH = 640
        const val CLIP_HEIGHT = 480
        const val CLIP_MS = 5_000L

        /** A Motion Photo as the phone keeps a live photo: the picture, a note of the clip's length, then the clip. */
        fun motionPhoto(jpeg: ByteArray, clip: ByteArray): ByteArray {
            val xmp = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">""" +
                """<rdf:Description xmlns:GCamera="http://ns.google.com/photos/1.0/camera/" xmlns:Container="http://ns.google.com/photos/1.0/container/" """ +
                """xmlns:Item="http://ns.google.com/photos/1.0/container/item/" GCamera:MotionPhoto="1" GCamera:MotionPhotoVersion="1">""" +
                """<Container:Directory><rdf:Seq>""" +
                """<rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/></rdf:li>""" +
                """<rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="${clip.size}" Item:Padding="0"/></rdf:li>""" +
                """</rdf:Seq></Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>"""
            val note = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1) + xmp.toByteArray(Charsets.UTF_8)
            val length = note.size + 2
            return ByteArrayOutputStream(jpeg.size + note.size + clip.size + 4).apply {
                // After the picture's first marker, before the rest of it.
                write(jpeg, 0, 2)
                write(0xFF)
                write(0xE1)
                write(length shr 8)
                write(length and 0xFF)
                write(note)
                write(jpeg, 2, jpeg.size - 2)
                write(clip)
            }.toByteArray()
        }

        // A soft sky over a dark ground, in one hue: enough to tell the pictures apart.
        fun picture(width: Int, height: Int, hue: Float): BufferedImage {
            val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
            val g = image.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.paint = GradientPaint(0f, 0f, Color.getHSBColor(hue, 0.45f, 0.95f), 0f, height.toFloat(), Color.getHSBColor((hue + 0.08f) % 1f, 0.6f, 0.35f))
            g.fillRect(0, 0, width, height)
            val sun = width * 0.16f
            g.paint = RadialGradientPaint(
                width * (0.25f + hue * 0.5f), height * 0.38f, sun * 2.2f, floatArrayOf(0f, 0.25f, 1f),
                arrayOf(Color(255, 250, 235, 255), Color(255, 240, 210, 150), Color(255, 240, 210, 0)),
            )
            g.fillRect(0, 0, width, height)
            g.paint = Color.getHSBColor((hue + 0.55f) % 1f, 0.35f, 0.16f)
            g.fillPolygon(
                intArrayOf(0, width * 3 / 10, width * 11 / 20, width * 8 / 10, width, width, 0),
                intArrayOf(height * 7 / 10, height * 11 / 20, height * 13 / 20, height / 2, height * 6 / 10, height, height),
                7,
            )
            g.dispose()
            return image
        }

        fun jpeg(image: BufferedImage): ByteArray = ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
    }
}
