package com.macedonga.visor.pairs

import androidx.compose.ui.graphics.ImageBitmap
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.identity.look.GlassesLook
import com.macedonga.visor.core.identity.look.fetchGlassesLook
import com.macedonga.visor.core.identity.look.fetchPairPictures
import com.macedonga.visor.core.identity.token.WebLoginSource
import com.macedonga.visor.core.identity.token.withToken
import com.macedonga.visor.ui.nowMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Texts and times a phone keeps across launches, each under a key. */
interface Kept {
    /** Every text whose key starts with [prefix], by its key. */
    fun texts(prefix: String): Map<String, String>
    fun text(key: String): String?

    /** A null [text] takes the key away. */
    fun put(key: String, text: String?)

    /** 0 when there is none. */
    fun time(key: String): Long
    fun putTime(key: String, at: Long)
}

/**
 * Each pair's look from Meta's records, asked for once and kept; a failure is tried again, no record a day later.
 * [scope] is where Meta is asked, off the screen's thread. [loginChanges] says something whenever the login does.
 * [locale] is the phone's language and country as Meta takes them, such as it_IT; [lensName] the phone's word for one
 * of [LENS_WORDS]; [download] the picture at an address.
 */
open class MetaLooks(
    private val scope: CoroutineScope,
    private val kept: Kept,
    pair: StateFlow<String?>,
    state: StateFlow<GlassesState>,
    private val login: WebLoginSource,
    loginChanges: Flow<*>,
    private val log: (String) -> Unit,
    private val locale: () -> String,
    private val lensName: (String) -> String?,
    private val download: (String) -> ImageBitmap,
) : LookBook {
    private val lock = Mutex()
    private var serial: String? = null
    private val _look = MutableStateFlow<GlassesLook?>(null)
    private val _asking = MutableStateFlow(false)
    private val _problem = MutableStateFlow<LookProblem?>(null)

    override val look: StateFlow<GlassesLook?> = _look.asStateFlow()
    override val asking: StateFlow<Boolean> = _asking.asStateFlow()
    override val problem: StateFlow<LookProblem?> = _problem.asStateFlow()

    private val _all = MutableStateFlow(
        kept.texts(LOOK).mapNotNull { (key, text) -> decode(text)?.let { key.removePrefix(LOOK).let { s -> s to applied(s, it) } } }.toMap(),
    )

    /** Every pair's look known so far, by serial: the home shows each pair as it is. */
    override val all: StateFlow<Map<String, GlassesLook>> = _all.asStateFlow()

    init {
        scope.launch {
            combine(pair, state.map { it.info?.serial }.distinctUntilChanged(), loginChanges) { pair, told, _ -> pair ?: told }
                .collect { serial -> if (serial != null) ensure(serial, force = false) }
        }
    }

    override fun lensChoice(serial: String): String? = kept.text(LENS + serial)

    /**
     * Sets [serial]'s lenses to [lens], one of [LENS_WORDS], or back to Meta's record with null: lenses swapped at an
     * optician's, such as prescription ones, are not in Meta's records.
     */
    override fun setLens(serial: String, lens: String?) {
        kept.put(LENS + serial, lens)
        val meta = kept.text(LOOK + serial)?.let(::decode) ?: return
        val look = applied(serial, meta)
        _all.value = _all.value + (serial to look)
        if (this.serial == serial) _look.value = look
    }

    /** Meta's [look] with the lenses the person chose for [serial], if any. */
    private fun applied(serial: String, look: GlassesLook): GlassesLook {
        val lens = lensChoice(serial) ?: return look
        return look.copy(lens = lens, lensName = lensName(lens) ?: lens)
    }

    override fun retry() {
        val serial = serial ?: return
        scope.launch { ensure(serial, force = true) }
    }

    private val _pictures = MutableStateFlow<Map<String, ImageBitmap>>(emptyMap())

    /** Each pair as Meta pictures it, by serial: only in memory, asked for again at each launch. */
    override val pictures: StateFlow<Map<String, ImageBitmap>> = _pictures.asStateFlow()
    private val picturing = Mutex()
    private val askedPictures = mutableSetOf<String>()

    /** Ask Meta once per launch for the pictures of [serials]; a failed query is asked again. */
    override fun wantPictures(serials: List<String>) {
        scope.launch {
            picturing.withLock {
                val missing = serials.filter { it !in _pictures.value && it !in askedPictures }
                if (missing.isEmpty() || !login.hasCachedLogin) return@withLock
                val where = runCatching { login.withToken { fetchPairPictures(it, missing) } }
                    .onFailure { log("Pictures: ${it.message}") }.getOrNull() ?: return@withLock
                askedPictures += missing
                for ((serial, picture) in where) {
                    // The app is dark: the picture made for a dark background.
                    val bitmap = runCatching { download(picture.dark ?: picture.light) }.onFailure { log("Pictures: $serial: ${it.message}") }.getOrNull()
                    if (bitmap != null) _pictures.value = _pictures.value + (serial to bitmap)
                }
            }
        }
    }

    /** Debug builds: a demo pair's look and Meta's picture at [picture], in memory only; a null look takes them away. */
    fun demo(serial: String, look: GlassesLook?, picture: String?) {
        if (look == null) {
            _all.value = _all.value - serial
            _pictures.value = _pictures.value - serial
            return
        }
        _all.value = _all.value + (serial to look)
        picture ?: return
        scope.launch {
            runCatching { download(picture) }.onSuccess { _pictures.value = _pictures.value + (serial to it) }
                .onFailure { log("Pictures: demo: ${it.message}") }
        }
    }

    /** Ask for another pair's look, if it is not known yet; the current pair's stays as it is. */
    override fun want(serial: String) {
        if (serial in _all.value) return
        scope.launch { lock.withLock { fetch(serial, force = false) } }
    }

    private suspend fun ensure(serial: String, force: Boolean) = lock.withLock {
        this.serial = serial
        val known = _all.value[serial]
        _look.value = known
        if (known != null) {
            _problem.value = null
            return@withLock
        }
        _asking.value = true
        val (look, problem) = fetch(serial, force)
        // The pair may have changed while Meta answered.
        if (this.serial == serial) {
            if (look != null) _look.value = look
            _problem.value = problem
        }
        _asking.value = false
    }

    /** [serial]'s look from Meta, or why there is none. */
    private fun fetch(serial: String, force: Boolean): Pair<GlassesLook?, LookProblem?> {
        if (!login.hasCachedLogin) return null to LookProblem.LOGGED_OUT
        val now = nowMillis()
        if (!force && now - kept.time(NO_RECORD + serial) < RETRY_MS) return null to LookProblem.NO_RECORD
        return runCatching { login.withToken { fetchGlassesLook(it, serial, locale()) } }.fold(
            onSuccess = { look ->
                if (look == null) {
                    log("Look: Meta has no record of $serial")
                    kept.putTime(NO_RECORD + serial, now)
                    null to LookProblem.NO_RECORD
                } else {
                    log("Look: ${look.style} ${look.color} ${look.lens}")
                    kept.put(LOOK + serial, encode(look))
                    val shown = applied(serial, look)
                    _all.value = _all.value + (serial to shown)
                    shown to null
                }
            },
            onFailure = {
                log("Look: ${it.message}")
                null to LookProblem.FAILED
            },
        )
    }

    private fun encode(l: GlassesLook) = buildJsonObject {
        l.style?.let { put("style", it) }
        l.styleName?.let { put("styleName", it) }
        l.color?.let { put("color", it) }
        l.colorName?.let { put("colorName", it) }
        l.lens?.let { put("lens", it) }
        l.lensName?.let { put("lensName", it) }
        l.size?.let { put("size", it) }
    }.toString()

    private fun decode(text: String): GlassesLook? = runCatching {
        val o = Json.parseToJsonElement(text).jsonObject
        fun s(k: String) = o[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }
        GlassesLook(s("style"), s("styleName"), s("color"), s("colorName"), s("lens"), s("lensName"), s("size"))
    }.getOrNull()

    private companion object {
        const val LOOK = "look_"
        const val LENS = "lens_"
        const val NO_RECORD = "no_record_"
        const val RETRY_MS = 24 * 60 * 60 * 1000L
    }
}
