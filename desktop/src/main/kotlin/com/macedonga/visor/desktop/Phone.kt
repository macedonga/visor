package com.macedonga.visor.desktop

import com.macedonga.visor.core.link.Changed
import com.macedonga.visor.core.link.HomeFollow
import com.macedonga.visor.core.link.HomeState
import com.macedonga.visor.core.link.LibraryFetch
import com.macedonga.visor.core.link.LibraryFetching
import com.macedonga.visor.core.link.LibraryItem
import com.macedonga.visor.core.link.LibraryPage
import com.macedonga.visor.core.link.LibraryQuery
import com.macedonga.visor.core.link.Link
import com.macedonga.visor.core.link.LinkSession
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.core.link.PhoneLink
import com.macedonga.visor.core.link.SettingsTopics
import com.macedonga.visor.desktop.stage.Follower
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.CaptureProgress
import com.macedonga.visor.kit.protocol.GlassesPair
import com.macedonga.visor.kit.protocol.GlassesSetting
import com.macedonga.visor.kit.protocol.GlassesStatus
import com.macedonga.visor.kit.protocol.Methods
import com.macedonga.visor.kit.protocol.PairSelection
import com.macedonga.visor.kit.protocol.SettingWrite
import com.macedonga.visor.kit.protocol.SettingsQuery
import com.macedonga.visor.kit.protocol.Topics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/**
 * What the phone says, kept for the screens. The phone holds the truth: every connection starts from a full read and
 * then follows the phone's topics, and what was read stays on show, marked as old, while the phone is away. It is
 * kept in [file] too, so a start without the phone shows what it last said and not nothing. With nothing kept, the
 * gallery starts from [here]: what this computer already holds.
 */
class Phone(
    private val link: PhoneLink, private val scope: CoroutineScope, private val file: File? = null,
    here: () -> List<LibraryItem> = { emptyList() },
    private val log: (String) -> Unit = {},
) {
    val state: StateFlow<LinkState> = link.state

    @Serializable
    private data class Last(
        val phone: String = "",
        val status: GlassesStatus? = null,
        val pairs: List<GlassesPair> = emptyList(),
        val home: HomeState? = null,
        val library: List<LibraryItem>? = null,
        val settings: List<GlassesSetting> = emptyList(),
        val layout: SettingsTopics? = null,
    )

    // Only of the phone that is linked now: another phone starts from nothing.
    private val last: Last? = file?.takeIf { it.isFile }
        ?.let { runCatching { JSON.decodeFromString(Last.serializer(), it.readText()) }.getOrNull() }
        ?.takeIf { it.phone == link.phone?.id }

    private val _status = MutableStateFlow(last?.status)
    val status: StateFlow<GlassesStatus?> = _status.asStateFlow()

    private val _pairs = MutableStateFlow(last?.pairs.orEmpty())
    val pairs: StateFlow<List<GlassesPair>> = _pairs.asStateFlow()

    private val _settings = MutableStateFlow(last?.settings.orEmpty().associateBy { it.key })
    val settings: StateFlow<Map<String, GlassesSetting>> = _settings.asStateFlow()

    private val _layout = MutableStateFlow(last?.layout)

    /** How the phone lays the settings out. Null until the phone said. */
    val layout: StateFlow<SettingsTopics?> = _layout.asStateFlow()

    private val _home = MutableStateFlow(last?.home)

    /** What the phone's Home says of the glasses. Null for a phone that does not say. */
    val home: StateFlow<HomeState?> = _home.asStateFlow()

    private val _library = MutableStateFlow(last?.library ?: here().takeIf { it.isNotEmpty() && link.phone != null })

    /** The phone's gallery, newest first. Null until it was read once and this computer holds nothing. */
    val library: StateFlow<List<LibraryItem>?> = _library.asStateFlow()

    private val _arriving = MutableStateFlow<Map<String, CaptureProgress>>(emptyMap())

    /** Captures on their way from the glasses to the phone, by capture id. */
    val arriving: StateFlow<Map<String, CaptureProgress>> = _arriving.asStateFlow()

    private val _failed = MutableStateFlow<Set<String>>(emptySet())

    /** Captures the phone could not bring from the glasses, by capture id, until they are asked for again. */
    val failed: StateFlow<Set<String>> = _failed.asStateFlow()

    private val _wanted = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Settings the person just changed, until the glasses confirm or the change is given up. */
    val wanted: StateFlow<Map<String, String>> = _wanted.asStateFlow()

    /** The pair on the phone's Home, frame by frame, while [watch] asks for it. */
    val poses = Follower()
    private val watching = MutableStateFlow(0)

    /** Asks the phone how the pair on its Home stands, for as long as the Home here shows that pair. */
    fun watch(on: Boolean) = watching.update { (it + if (on) 1 else -1).coerceAtLeast(0) }

    val session: LinkSession? get() = (state.value as? LinkState.Connected)?.session

    fun start() = scope.launch {
        if (file != null) launch { keep(file) }
        link.state.collectLatest { state ->
            when (state) {
                is LinkState.Connected -> follow(state.session)
                // Unlinked: nothing of that phone stays, the next one starts from nothing.
                LinkState.Unlinked -> {
                    _status.value = null
                    _pairs.value = emptyList()
                    _settings.value = emptyMap()
                    _layout.value = null
                    _home.value = null
                    _library.value = null
                    _arriving.value = emptyMap()
                    _failed.value = emptySet()
                    _wanted.value = emptyMap()
                    file?.delete()
                }
                // Away: the last values stay; a write or a copy in flight has no one to confirm it.
                else -> {
                    _wanted.value = emptyMap()
                    _arriving.value = emptyMap()
                }
            }
        }
    }

    /** Writes what the phone said once it has been quiet for a moment, while the phone is there to say it. */
    private suspend fun keep(file: File) {
        merge(_status, _pairs, _home, _library, _settings, _layout).collectLatest {
            delay(KEEP_MS)
            val phone = (state.value as? LinkState.Connected)?.phone?.id ?: return@collectLatest
            val now = Last(phone, _status.value, _pairs.value, _home.value, _library.value, _settings.value.values.toList(), _layout.value)
            runCatching { save(file, JSON.encodeToString(Last.serializer(), now)) }
        }
    }

    private suspend fun follow(session: LinkSession) = coroutineScope {
        launch {
            // What the phone says of the pair in use, each time it is no longer what was last written down.
            var told = ""
            _status.collect { now ->
                val line = now?.let {
                    "pair ${it.serial ?: "none"} ${it.model.orEmpty()} link=${it.link.id} firmware=${it.firmware ?: "?"}" +
                        " battery=${it.battery?.let { level -> level / 10 * 10 } ?: "?"}%" + (if (it.charging == true) " charging" else "") +
                        (if (it.worn == true) " worn" else "") + (if (it.folded == true) " folded" else "")
                } ?: "no pair"
                if (line != told) log(line)
                told = line
            }
        }
        launch {
            quietly { _status.value = session.call(Methods.GLASSES_STATUS) }
            quietly { session.events(Topics.GLASSES_STATUS).collect { _status.value = it } }
        }
        launch {
            quietly { _pairs.value = session.call(Methods.GLASSES_PAIRS) }
            quietly { session.events(Topics.GLASSES_PAIRS).collect { _pairs.value = it } }
        }
        launch {
            quietly {
                session.events(Topics.SETTINGS_CHANGES, SettingsQuery()).collect { one -> _settings.update { it + (one.key to one) } }
            }
        }
        launch {
            // Twice: a change that fell between the first read and the topic's start is in the second.
            repeat(2) {
                quietly { _settings.value = session.call(Methods.SETTINGS_LIST, SettingsQuery()).associateBy { it.key } }
                delay(SETTLE_MS)
            }
        }
        launch { quietly { session.events(Topics.CAPTURES_PROGRESS).collect { p -> _arriving.update { it + (p.id to p) } } } }
        launch { quietly { session.events(Topics.CAPTURES_IMPORTED).collect { c -> _arriving.update { it - c.id } } } }
        launch {
            quietly {
                session.events(Topics.CAPTURES_FAILED).collect { f ->
                    _arriving.update { it - f.id }
                    _failed.update { it + f.id }
                }
            }
        }
        if (session.serves(Link.HOME_FOLLOW)) {
            launch { session.poses.collect { poses.add(it, System.nanoTime()) } }
            launch {
                var told = false
                watching.map { it > 0 }.distinctUntilChanged().collect { on ->
                    if (on != told) quietly { session.call(Link.HOME_FOLLOW, JSON.encodeToJsonElement(HomeFollow.serializer(), HomeFollow(on))) }
                    told = on
                    if (!on) poses.clear()
                }
            }
        }
        launch { readLayout(session) }
        launch { readHome(session) }
        launch { readLibrary(session) }
        launch { session.changes.filter { it == Changed.HOME }.conflate().collect { readHome(session) } }
        launch { session.changes.filter { it == Changed.SETTINGS }.conflate().collect { readLayout(session) } }
        launch {
            session.changes.filter { it == Changed.LIBRARY }.conflate().collect {
                readLibrary(session)
                delay(LIBRARY_PAUSE_MS)
            }
        }
    }

    private suspend fun readLayout(session: LinkSession) = quietly {
        if (session.serves(Link.SETTINGS_TOPICS)) _layout.value = JSON.decodeFromJsonElement(SettingsTopics.serializer(), session.call(Link.SETTINGS_TOPICS))
    }

    private suspend fun readHome(session: LinkSession) = quietly {
        if (session.serves(Link.HOME)) _home.value = JSON.decodeFromJsonElement(HomeState.serializer(), session.call(Link.HOME))
    }

    private suspend fun readLibrary(session: LinkSession) = quietly {
        val all = ArrayList<LibraryItem>()
        var after: String? = null
        do {
            val query = JSON.encodeToJsonElement(LibraryQuery.serializer(), LibraryQuery(after, PAGE))
            val page = JSON.decodeFromJsonElement(LibraryPage.serializer(), session.call(Link.LIBRARY_LIST, query, LIST_MS))
            all += page.items
            after = page.next
        } while (after != null)
        _library.value = all
    }

    /** Reads the gallery again now, for a screen that wants the latest. */
    suspend fun refresh() {
        session?.let { readLibrary(it) }
    }

    /**
     * Has the phone bring [captures] from the glasses, all in one import: asked for one at a time, each would stop the
     * phone's Bluetooth link to the glasses and start it again. False when the phone could not be asked.
     */
    suspend fun fetch(captures: List<String>): Boolean {
        val session = session ?: return false
        _failed.update { it - captures.toSet() }
        return try {
            val answer = session.call(Link.LIBRARY_FETCH, JSON.encodeToJsonElement(LibraryFetch.serializer(), LibraryFetch(captures)))
            val gone = JSON.decodeFromJsonElement(LibraryFetching.serializer(), answer).gone
            if (gone.isNotEmpty()) log("the phone says ${gone.size} of ${captures.size} captures are gone from the glasses")
            _failed.update { it + gone }
            true
        } catch (e: KitException) {
            log("fetch of ${captures.size} captures refused: ${e.code} ${e.message}")
            false
        } catch (e: IOException) {
            log("fetch of ${captures.size} captures failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        } catch (e: kotlinx.serialization.SerializationException) {
            log("fetch of ${captures.size} captures: the answer could not be read")
            false
        }
    }

    /**
     * Changes a setting. True once the glasses hold the new value; false when they refuse or stay silent, and the
     * row slides back.
     */
    suspend fun set(key: String, value: String): Boolean {
        val session = session ?: return false
        _wanted.update { it + (key to value) }
        try {
            val answer = try {
                session.call(Methods.SETTINGS_SET, SettingWrite(key, value))
            } catch (e: KitException) {
                log("setting $key refused: ${e.code} ${e.message}")
                return false
            } catch (e: IOException) {
                log("setting $key failed: ${e.javaClass.simpleName}: ${e.message}")
                return false
            }
            _settings.update { it + (key to answer) }
            // Done only when the glasses say so: the phone's own echo still says "pending".
            val done = withTimeoutOrNull(CONFIRM_MS) { _settings.first { it[key]?.let { now -> !now.pending && same(now.value, value) } == true } } != null
            // The key and not the value: a value may be the person's own words.
            log(if (done) "setting $key written" else "setting $key: the glasses did not confirm in ${CONFIRM_MS / 1000} s")
            return done
        } finally {
            _wanted.update { it - key }
        }
    }

    /**
     * Makes [serial] the pair in use. True once the phone has that pair connected: it leaves one pair and looks for
     * the other, which takes a while. False when the phone refuses, or the pair does not come.
     */
    suspend fun use(serial: String): Boolean {
        val session = session ?: return false
        try {
            session.call(Methods.GLASSES_SELECT, PairSelection(serial))
        } catch (e: KitException) {
            log("switch to pair $serial refused: ${e.code} ${e.message}")
            return false
        } catch (e: IOException) {
            log("switch to pair $serial failed: ${e.javaClass.simpleName}: ${e.message}")
            return false
        }
        log("switching to pair $serial")
        return withTimeoutOrNull(USE_MS) {
            combine(_pairs, _status, state) { pairs, status, link ->
                link is LinkState.Connected && pairs.any { it.serial == serial && it.active } && status?.serial == serial &&
                    status.link == com.macedonga.visor.kit.protocol.Link.CONNECTED
            }.first { it }
        } != null
    }

    // The glasses may say a number their own way: "5" for "5.0". A text they do not hold is empty.
    private fun same(a: String?, b: String): Boolean = a.orEmpty() == b || (a?.toDoubleOrNull()?.let { it == b.toDoubleOrNull() } ?: false)

    // A call that fails here fails because the link is going: the next connection reads everything again.
    private suspend fun quietly(work: suspend () -> Unit) {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: KitException) {
            log("a read was refused: ${e.code} ${e.message}")
        } catch (e: IOException) {
            log("a read failed: ${e.javaClass.simpleName}: ${e.message}")
        } catch (e: kotlinx.serialization.SerializationException) {
            log("a read could not be understood: ${e.message?.lineSequence()?.firstOrNull()}")
        }
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
        const val PAGE = 400
        const val LIST_MS = 30_000L
        const val SETTLE_MS = 2_000L
        const val LIBRARY_PAUSE_MS = 400L
        const val CONFIRM_MS = 8_000L
        const val USE_MS = 45_000L
        const val KEEP_MS = 3_000L
    }
}
