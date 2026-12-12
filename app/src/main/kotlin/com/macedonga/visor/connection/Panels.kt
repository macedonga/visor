package com.macedonga.visor.connection

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import android.os.SystemClock
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.core.protocol.Wire
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.DataXMessage
import com.macedonga.visor.core.session.Responder
import com.macedonga.visor.dat.BriefingCards
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.log.responderScope
import com.macedonga.visor.login.MetaLogin
import com.macedonga.visor.ui.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPOutputStream
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** svc9002, the Display home's Briefing panel: Meta's XFBGlanceablesQuery cards, then apps' own, gzipped as Bloks. */
@Singleton
class Panels @Inject constructor(
    @ApplicationContext private val context: Context,
    private val login: Provider<MetaLogin>,
    private val apps: BriefingCards,
    private val requests: RequestLog,
    private val log: EventLog,
    private val location: BriefingLocation,
) : Responder {
    private val scope = responderScope(log, "Panels")

    // The last click scripts Meta's cards carried, for when Meta's fetch fails.
    @Volatile private var template: Template? = null

    @Volatile private var meta: Cached? = null

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val reply = DataXConnection.mirror(message.info.channelId)
        when (message.info.messageType) {
            MT_GET_ENABLED -> connection.send(reply, Wire.fieldBytes(1, briefingInfo()), messageType = MT_ENABLED)
            MT_OPEN -> {
                val host = runCatching { Host.decode(Wire.parse(message.payload)) }.getOrNull() ?: return
                scope.launch { open(host, reply, connection) }
            }
            MT_PREWARM -> connection.send(reply, Wire.fieldVarint(1, 0), messageType = MT_PREWARMED)
        }
    }

    /** PanelInfo: 1 id, 2 name, 3 ttl s, 4 renderer (Bloks), 5 data provider (DataX), 6 cache policy (enabled). */
    private fun briefingInfo(): ByteArray =
        Wire.fieldVarint(1, BRIEFING.toLong()) + Wire.fieldString(2, "Briefing") + Wire.fieldVarint(3, TTL_S) +
            Wire.fieldVarint(4, RENDERER_BLOKS) + Wire.fieldVarint(5, PROVIDER_DATAX) + Wire.fieldVarint(6, CACHE_ENABLED)

    private suspend fun open(host: Host, reply: Int, mux: DataXConnection) {
        val id = requests.start("bloks://glanceables", RequestSource.META)
        val started = System.nanoTime()
        try {
            val ours = apps.all.value
            // Meta's cards failing leaves the apps' ones.
            val g = runCatching { metaCards(host) }.getOrElse { if (ours.isEmpty()) throw it else JSONObject() }
            val hashes = mutableMapOf<String, String>()
            val payloads = g.optJSONArray("l1_payload_list") ?: JSONArray()
            var bloks = ByteArray(0)
            for (i in 0 until payloads.length()) {
                val p = payloads.getJSONObject(i)
                val cardId = p.optString("id")
                val hash = p.optString("content_hash")
                hashes[cardId] = hash
                bloks += Wire.fieldBytes(1, Wire.fieldString(1, cardId) + Wire.fieldString(2, p.optString("payload")) + Wire.fieldString(3, hash))
            }
            Template.of(payloads)?.let { template = it }
            val template = template
            for (card in ours) {
                val payload = if (card.detail != null && template != null) template.onto(card) else card.payload
                // The Display keeps a card while its hash stays: the hash of what it gets, click scripts and all.
                hashes[card.key] = md5(payload)
                bloks += Wire.fieldBytes(1, Wire.fieldString(1, card.key) + Wire.fieldString(2, payload) + Wire.fieldString(3, hashes.getValue(card.key)))
            }
            bloks += Wire.fieldString(2, g.optString("preview"))
            val gz = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bloks) } }.toByteArray()

            var data = Wire.fieldBytes(1, gz)
            val cards = g.optJSONArray("all_glanceables") ?: JSONArray()
            for (i in 0 until cards.length()) {
                val c = cards.getJSONObject(i)
                val name = c.optString("name")
                data += Wire.fieldBytes(
                    2,
                    Wire.fieldString(1, c.optString("id")) + Wire.fieldString(2, name) +
                        Wire.fieldString(3, "Shows ${name.lowercase()} information") + Wire.fieldVarint(4, if (c.optBoolean("enabled")) 1 else 0) +
                        Wire.fieldString(6, hashes[c.optString("id")].orEmpty()) + Wire.fieldString(7, c.optString("icon_uri")),
                )
            }
            for (card in ours) {
                data += Wire.fieldBytes(
                    2,
                    Wire.fieldString(1, card.key) + Wire.fieldString(2, card.name) + Wire.fieldString(3, "Shows ${card.name}") +
                        Wire.fieldVarint(4, 1) + Wire.fieldString(6, hashes[card.key].orEmpty()) + Wire.fieldString(7, "drawable://${card.icon}_filled_32"),
                )
            }
            // With apps' cards on it, the Display asks again within seconds, so an app's live card keeps up.
            val fresh = g.optLong("fresh_ttl", FRESH_S).let { if (ours.isEmpty()) it else minOf(it, APPS_FRESH_S) }
            data += Wire.fieldVarint(3, fresh) + Wire.fieldVarint(4, g.optLong("ttl", TTL_S))
            val ms = (System.nanoTime() - started) / 1_000_000f
            val stats = Wire.fieldVarint(1, OS_ANDROID) + Wire.fieldFloat(3, ms)
            val command = Wire.fieldVarint(1, COMMAND_CREATE) + Wire.fieldVarint(2, WIDGET_DATAPAYLOAD) + Wire.fieldBytes(3, stats) + Wire.fieldBytes(10, data)
            mux.send(reply, command, messageType = MT_OPEN)
            requests.finish(id, "from Meta, ${payloads.length()} cards, and ${ours.size} of apps", failed = false, bytes = gz.size.toLong())
        } catch (error: Exception) {
            requests.finish(id, "failed: ${error.message}", failed = true)
            val details = Wire.fieldString(1, error.message ?: "failed")
            runCatching { mux.send(reply, Wire.fieldVarint(1, COMMAND_ERROR) + Wire.fieldBytes(11, details), messageType = MT_OPEN) }
        }
    }

    /**
     * Meta's cards for [host], from Meta or from its last answer to the same question while that is fresh: with apps'
     * cards the Display asks every few seconds, and Meta's change far less often.
     */
    private fun metaCards(host: Host): JSONObject {
        // One reading of the switch for the question and its cache key: they must agree, and a change mid-fetch must
        // not produce a key that says one thing and a request that did another.
        val shareLocation = location.enabled.value
        val key = listOf(
            shareLocation, host.versioningId, host.designSystem, host.persist,
            host.cards.filter { it.enabled }.map { it.id to it.hash },
        ).toString()
        meta?.takeIf { it.key == key && SystemClock.elapsedRealtime() < it.until }?.let { return it.glanceables }
        val g = fetch(host, shareLocation)
        meta = Cached(key, g, SystemClock.elapsedRealtime() + g.optLong("fresh_ttl", FRESH_S) * 1_000)
        return g
    }

    private class Cached(val key: String, val glanceables: JSONObject, val until: Long)

    private fun fetch(host: Host, shareLocation: Boolean): JSONObject {
        val vars = JSONObject()
            .put("bloks_version_id", host.versioningId)
            .put("device_type", if (host.device == DEVICE_WRIST) "WRIST" else "GREATWHITE")
            .put("design_system_version", host.designSystem)
            .put("timezone", TimeZone.getDefault().id)
            .put("request_id", host.requestId)
            .put("assistant_locale", Locale.getDefault().toString())
            .put("display_locale", Locale.getDefault().toString())
        if (shareLocation) here()?.let { (lat, lon) -> vars.put("latitude", lat).put("longitude", lon) }
        if (host.persist) {
            vars.put("enabled_glanceables", JSONArray(host.cards.filter { it.enabled }.map { JSONObject().put("id", it.id).put("name", it.name).put("cached_hash", it.hash) }))
        }
        val answer = login.get().graphql("XFBGlanceablesQuery", GLANCEABLES_DOC, vars.toString())
        val json = JSONObject(answer)
        json.optJSONArray("errors")?.let { error(it.optJSONObject(0)?.optString("message") ?: "Meta refused it") }
        val data = json.optJSONObject("data") ?: error(json.optJSONObject("error")?.optString("message") ?: answer.take(300))
        // Debug builds keep the last answer, the model for cards of Visor's own.
        if (BuildConfig.DEBUG) runCatching { context.filesDir.resolve("glanceables.json").writeText(answer) }
        return data.getJSONObject("xfb_glanceables")
    }

    /** The phone's last known place, for the weather; none without the permission. */
    @SuppressLint("MissingPermission")
    private fun here(): Pair<Double, Double>? {
        if (!context.allows(Manifest.permission.ACCESS_COARSE_LOCATION)) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        // The newest fix of any enabled provider: fused alone often has none of its own.
        val best = lm.getProviders(true).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time } ?: return null
        // Two decimals, as the Display itself sends them: a kilometre is plenty for the weather.
        return Math.round(best.latitude * 100) / 100.0 to Math.round(best.longitude * 100) / 100.0
    }

    /**
     * The click of one of Meta's cards: scripts on its root that open the Briefing's detail screen, preloaded with the
     * card's name and the hash of its detail. Written for the Display's Bloks version, so they come from Meta's cards
     * of the day. Stocks' carry no location or spoken label.
     */
    private class Template(val name: String, val hash: String, val extensions: JSONArray) {
        /** [card]'s payload with these scripts on its root, naming it and its detail instead. */
        fun onto(card: BriefingCards.Card): String {
            val payload = JSONObject(card.payload)
            val tree = payload.getJSONObject("layout").getJSONObject("bloks_payload").getJSONObject("tree")
            val root = tree.getJSONObject(tree.keys().next())
            val scripts = JSONArray(extensions.toString().replace("\\\"$name\\\"", "\\\"${card.key}\\\"").replace(hash, card.detailHash))
            root.put(EXTENSIONS, scripts)
            return payload.toString()
        }

        companion object {
            private val EXTENSIONS = String(Character.toChars(133))
            private val HASH = Regex("[0-9a-f]{32}")

            fun of(payloads: JSONArray): Template? = (0 until payloads.length()).mapNotNull { i ->
                runCatching {
                    val p = payloads.getJSONObject(i)
                    val tree = JSONObject(p.getString("payload")).getJSONObject("layout").getJSONObject("bloks_payload").getJSONObject("tree")
                    val scripts = tree.getJSONObject(tree.keys().next()).getJSONArray(EXTENSIONS)
                    Template(p.getString("id"), HASH.find(scripts.toString())!!.value, scripts)
                }.getOrNull()
            }.sortedBy { it.name != "Stocks" }.firstOrNull()
        }
    }

    private fun md5(text: String) = MessageDigest.getInstance("MD5").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }

    private class Card(val id: String, val name: String, val enabled: Boolean, val hash: String)

    /** OpenPanel 2 HostInfo: 1 device, 4 Bloks version, 5 design system, 7 panel configs, 8 persist them, 9 request id. */
    private class Host(val device: Long, val versioningId: String, val designSystem: String, val cards: List<Card>, val persist: Boolean, val requestId: String) {
        companion object {
            fun decode(open: Wire.Fields): Host {
                val h = Wire.parse(open.bytes(2))
                val cards = h.repeatedBytes(7).map { Wire.parse(it) }.filter { it.varint(5) == BRIEFING.toLong() }.map {
                    Card(it.bytes(1).decodeToString(), it.bytes(2).decodeToString(), it.varint(4) != 0L, it.bytes(6).decodeToString())
                }
                return Host(h.varint(1), h.bytes(4).decodeToString(), h.bytes(5).decodeToString(), cards, h.varint(8) != 0L, h.bytes(9).decodeToString())
            }
        }
    }

    companion object {
        const val SVC = 9002
        private const val MT_OPEN = 0
        private const val MT_GET_ENABLED = 1
        private const val MT_ENABLED = 2
        private const val MT_PREWARM = 3
        private const val MT_PREWARMED = 4
        private const val BRIEFING = 30
        private const val TTL_S = 3600L
        private const val FRESH_S = 300L
        private const val APPS_FRESH_S = 15L
        private const val RENDERER_BLOKS = 2L
        private const val PROVIDER_DATAX = 1L
        private const val CACHE_ENABLED = 1L
        private const val COMMAND_CREATE = 0L
        private const val COMMAND_ERROR = 3L
        private const val WIDGET_DATAPAYLOAD = 5L
        private const val OS_ANDROID = 1L
        private const val DEVICE_WRIST = 2L
        private const val GLANCEABLES_DOC = "168198258811666417495687582669"
    }
}
