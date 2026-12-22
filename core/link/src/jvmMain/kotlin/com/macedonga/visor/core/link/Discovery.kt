package com.macedonga.visor.core.link

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/**
 * Finding the phone's door from the computer, without ever listening on a port: a question to DNS-SD from an
 * ordinary socket, so the answers come straight back to it, and a knock on every neighbour of this computer's
 * subnet for networks that drop multicast.
 */
object Discovery {
    /** A door that answered the question. [id] is the phone's id, when its answer carried it. */
    class Door(val address: InetAddress, val port: Int, val id: String?)

    /** Where the phone may be, best first: what DNS-SD answers ([phone]'s own door first), neighbours, the tailnet. */
    suspend fun look(phone: Peer?): List<InetSocketAddress> = coroutineScope {
        val asked = async { ask() }
        val near = async { knock(neighbours()) }
        val far = async { knock(tailnet()) }
        val doors = asked.await().sortedByDescending { it.id != null && it.id == phone?.id }
            .map { InetSocketAddress(it.address, it.port) }
        (doors + (near.await() + far.await()).map { InetSocketAddress(it, Link.PORT) }).distinct()
    }

    /** Asks every network who serves [Link.SERVICE], and waits [waitMs] for answers. */
    suspend fun ask(waitMs: Int = 1_200): List<Door> = withContext(Dispatchers.IO) {
        val question = question()
        val sockets = interfaces().mapNotNull { network ->
            try {
                MulticastSocket(0).apply {
                    networkInterface = network
                    timeToLive = 255
                    send(DatagramPacket(question, question.size, MDNS))
                }
            } catch (e: IOException) {
                null
            }
        }
        try {
            val doors = LinkedHashMap<InetAddress, Door>()
            val buffer = ByteArray(9_000)
            val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs.toLong())
            // The sockets take turns in short slices; answers wait in each socket's own buffer meanwhile.
            while (sockets.isNotEmpty()) {
                val left = TimeUnit.NANOSECONDS.toMillis(until - System.nanoTime())
                if (left <= 0) break
                for (socket in sockets) {
                    try {
                        socket.soTimeout = minOf(left, SLICE_MS).toInt().coerceAtLeast(1)
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        door(packet)?.let { doors.putIfAbsent(it.address, it) }
                    } catch (e: SocketTimeoutException) {
                        // Nothing on this network yet.
                    } catch (e: IOException) {
                        // This network went away.
                    }
                }
            }
            doors.values.toList()
        } finally {
            sockets.forEach { runCatching { it.close() } }
        }
    }

    /** This computer's neighbours: the 254 addresses around each of its own, on real networks. */
    fun neighbours(): List<InetAddress> = interfaces().flatMap { network ->
        network.interfaceAddresses.mapNotNull { it.address as? Inet4Address }.filter { !shared(it) }.flatMap { own ->
            val base = own.address
            (1..254).filter { it != (base[3].toInt() and 0xff) }
                .map { InetAddress.getByAddress(byteArrayOf(base[0], base[1], base[2], it.toByte())) }
        }
    }.distinct()

    /** Those of [addresses] that take a connection on [port]. */
    suspend fun knock(addresses: List<InetAddress>, port: Int = Link.PORT, timeoutMs: Int = 400): List<InetAddress> =
        withContext(KNOCKS) {
            addresses.map { address ->
                async {
                    try {
                        Socket().use { it.connect(InetSocketAddress(address, port), timeoutMs) }
                        address
                    } catch (e: IOException) {
                        null
                    }
                }
            }.awaitAll().filterNotNull()
        }

    /** A text that changes when this computer joins or leaves a network. */
    fun networks(): String = interfaces().flatMap { it.interfaceAddresses }.mapNotNull { (it.address as? Inet4Address)?.hostAddress }
        .sorted().joinToString(",")

    /** Phones on this computer's tailnet that are online, Android or iPhone, when Tailscale is installed. */
    fun tailnet(): List<InetAddress> = try {
        val process = ProcessBuilder("tailscale", "status", "--json").redirectErrorStream(false).start()
        val text = process.inputStream.bufferedReader().use { it.readText() }
        if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroy()
        val peers = (LinkJson.parseToJsonElement(text) as? JsonObject)?.get("Peer") as? JsonObject
        peers.orEmpty().values.mapNotNull { it as? JsonObject }
            .filter { (it["OS"] as? JsonPrimitive)?.content in PHONES && (it["Online"] as? JsonPrimitive)?.booleanOrNull == true }
            .mapNotNull { peer -> (peer["TailscaleIPs"]?.jsonArray?.firstOrNull() as? JsonPrimitive)?.content }
            .filter { ':' !in it }
            .map(InetAddress::getByName)
    } catch (e: Exception) {
        emptyList()
    }

    private fun interfaces(): List<NetworkInterface> = try {
        NetworkInterface.getNetworkInterfaces().toList().filter {
            runCatching { it.isUp && !it.isLoopback && it.interfaceAddresses.any { a -> a.address is Inet4Address } }.getOrDefault(false)
        }
    } catch (e: Exception) {
        emptyList()
    }

    // 100.64/10 is a tailnet or a carrier's network, 169.254/16 a network without a router: no neighbours to knock on.
    private fun shared(address: Inet4Address): Boolean {
        val a = address.address[0].toInt() and 0xff
        val b = address.address[1].toInt() and 0xff
        return (a == 100 && b in 64..127) || (a == 169 && b == 254)
    }

    // One PTR question for the service, with the bit that asks for the answer by unicast.
    private fun question(): ByteArray = ByteArrayOutputStream().apply {
        write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        for (label in "${Link.SERVICE}.local".split('.')) {
            write(label.length)
            write(label.toByteArray(Charsets.US_ASCII))
        }
        write(byteArrayOf(0, 0, TYPE_PTR.toByte(), 0x80.toByte(), 1))
    }.toByteArray()

    /** The door a DNS-SD answer describes: the sender's address, with the SRV record's port and the TXT record's id. */
    private fun door(packet: DatagramPacket): Door? = try {
        val data = packet.data
        val end = packet.length
        fun u16(at: Int) = ((data[at].toInt() and 0xff) shl 8) or (data[at + 1].toInt() and 0xff)
        fun skipName(from: Int): Int {
            var at = from
            while (true) {
                val length = data[at].toInt() and 0xff
                if (length == 0) return at + 1
                if (length and 0xc0 == 0xc0) return at + 2
                at += 1 + length
            }
        }
        val answer = u16(2) and 0x8000 != 0
        var at = 12
        repeat(u16(4)) { at = skipName(at) + 4 }
        var ours = false
        var port = Link.PORT
        var id: String? = null
        repeat(u16(6) + u16(8) + u16(10)) {
            at = skipName(at)
            val type = u16(at)
            val length = u16(at + 8)
            val body = at + 10
            if (body + length > end) return null
            when (type) {
                TYPE_PTR -> ours = ours || String(data, 0, end, Charsets.ISO_8859_1).contains("_visor")
                TYPE_SRV -> port = u16(body + 4)
                TYPE_TXT -> {
                    var text = body
                    while (text < body + length) {
                        val size = data[text].toInt() and 0xff
                        val entry = String(data, text + 1, size, Charsets.UTF_8)
                        if (entry.startsWith("id=")) id = entry.substring(3)
                        text += 1 + size
                    }
                }
            }
            at = body + length
        }
        if (answer && ours) Door(packet.address, port, id) else null
    } catch (e: RuntimeException) {
        // Not an answer this can read.
        null
    }

    private val MDNS = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(224.toByte(), 0, 0, 251.toByte())), 5353)
    private val KNOCKS = Dispatchers.IO.limitedParallelism(96)
    private const val SLICE_MS = 150L
    private const val TYPE_PTR = 12
    private const val TYPE_TXT = 16
    private const val TYPE_SRV = 33

    // Tailscale's names for the systems a phone runs.
    private val PHONES = setOf("android", "iOS")
}
