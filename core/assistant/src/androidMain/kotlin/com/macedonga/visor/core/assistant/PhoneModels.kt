package com.macedonga.visor.core.assistant

import android.app.ActivityManager
import android.app.DownloadManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.StatFs
import java.security.MessageDigest
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The models an Android phone runs by itself. Android's own download manager brings them, which goes on without Visor and
 * after a restart; each is checked against its known hash before it is used.
 */
class PhoneModels(private val context: Context) : OnPhone {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences("phone_models", Context.MODE_PRIVATE)
    private val downloads = context.getSystemService(DownloadManager::class.java)
    private val networks = context.getSystemService(ConnectivityManager::class.java)
    private val folder: java.io.File? = context.getExternalFilesDir(FOLDER)

    override val models: List<PhoneModel> = if (folder != null && runs()) listOf(GEMMA) else emptyList()

    private fun file(model: PhoneModel) = File(folder, model.url.substringAfterLast('/'))
    private fun part(model: PhoneModel) = File(folder, file(model).name + ".part")

    private val _state = MutableStateFlow(
        models.associate { it.id to if (file(it).length() == it.bytes) (if (prefs.getInt(CPU_TRIES, 0) >= TRIES) ModelState.Broken else ModelState.Ready) else ModelState.Absent },
    )
    override val state: StateFlow<Map<String, ModelState>> = _state.asStateFlow()

    private val _online = MutableStateFlow(networks.getNetworkCapabilities(networks.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true)
    override val online: StateFlow<Boolean> = _online.asStateFlow()
    override val metered: Boolean get() = networks.isActiveNetworkMetered

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 16)
    override val notes: Flow<String> = _notes.asSharedFlow()

    init {
        if (models.isNotEmpty()) networks.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            // Not whether Android could verify it: where its check is blocked, that says no on a network that works.
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                _online.value = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }

            override fun onLost(network: Network) {
                _online.value = false
            }
        })
        models.filter { prefs.contains(DOWNLOAD + it.id) }.forEach(::follow)
    }

    private fun set(model: PhoneModel, now: ModelState) = _state.update { it + (model.id to now) }

    override fun lacks(model: PhoneModel): Long =
        (model.bytes + SPARE_BYTES - part(model).length() - StatFs(checkNotNull(folder).path).availableBytes).coerceAtLeast(0)

    @Synchronized
    override fun get(model: PhoneModel, anyNetwork: Boolean) {
        if (file(model).length() == model.bytes) {
            // It is here and did not start: the person has it try again.
            prefs.edit().remove(GPU_TRIES).remove(CPU_TRIES).apply()
            set(model, ModelState.Ready)
            return warm(model.id)
        }
        remove(model)
        val request = DownloadManager.Request(Uri.parse(model.url))
            .setTitle(model.title)
            .setAllowedOverMetered(anyNetwork).setAllowedOverRoaming(false)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(context, FOLDER, part(model).name)
        val id = try {
            downloads.enqueue(request)
        } catch (_: IllegalArgumentException) {
            // The person has turned the phone's download manager off.
            return set(model, ModelState.Failed())
        }
        prefs.edit().putLong(DOWNLOAD + model.id, id).apply()
        set(model, ModelState.Coming(0))
        follow(model)
    }

    @Synchronized
    override fun remove(model: PhoneModel) {
        following.remove(model.id)?.cancel()
        prefs.getLong(DOWNLOAD + model.id, -1).takeIf { it >= 0 }?.let { downloads.remove(it) }
        prefs.edit().remove(DOWNLOAD + model.id).remove(GPU_TRIES).remove(CPU_TRIES).apply()
        set(model, ModelState.Absent)
        scope.launch { running.withLock { if (runningId == model.id) stop() } }
        file(model).delete()
        part(model).delete()
    }

    private val following = HashMap<String, Job>()

    @Synchronized
    private fun follow(model: PhoneModel) {
        val id = prefs.getLong(DOWNLOAD + model.id, -1)
        following[model.id] = scope.launch {
            while (isActive) {
                val now = look(id)
                if (now == ModelState.Checking) {
                    set(model, now)
                    val whole = part(model).length() == model.bytes && hash(part(model)) == model.sha256
                    if (!isActive) return@launch
                    val kept = whole && part(model).renameTo(file(model))
                    if (!kept) part(model).delete()
                    if (!kept) _notes.tryEmit("${model.title} came but is not the file it should be")
                    set(model, if (kept) ModelState.Ready else ModelState.Failed())
                } else set(model, now)
                if (now !is ModelState.Coming) {
                    prefs.edit().remove(DOWNLOAD + model.id).apply()
                    downloads.remove(id)
                    return@launch
                }
                delay(LOOK_MS)
            }
        }
    }

    /** How the download [id] goes; [ModelState.Checking] once all of it is here. */
    private fun look(id: Long): ModelState = downloads.query(DownloadManager.Query().setFilterById(id)).use { row ->
        // Cancelled from its notification.
        if (row == null || !row.moveToFirst()) return ModelState.Absent
        fun number(column: String) = row.getLong(row.getColumnIndexOrThrow(column))
        val done = number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR).coerceAtLeast(0)
        val why = number(DownloadManager.COLUMN_REASON).toInt()
        when (number(DownloadManager.COLUMN_STATUS).toInt()) {
            DownloadManager.STATUS_SUCCESSFUL -> ModelState.Checking
            DownloadManager.STATUS_FAILED -> ModelState.Failed(noSpace = why == DownloadManager.ERROR_INSUFFICIENT_SPACE)
            DownloadManager.STATUS_PAUSED -> ModelState.Coming(done, forWifi = why == DownloadManager.PAUSED_QUEUED_FOR_WIFI, stalled = why != DownloadManager.PAUSED_QUEUED_FOR_WIFI)
            else -> ModelState.Coming(done)
        }
    }

    private suspend fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 20)
        file.inputStream().use { input ->
            while (true) {
                kotlinx.coroutines.yield()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    // --- running -------------------------------------------------------------

    private val running = Mutex()
    private var lite: LiteModel? = null
    private var runningId = ""
    private var rest: Job? = null

    override fun warm(id: String) {
        if (state.value[id] == ModelState.Ready) scope.launch { runCatching { running.withLock { start(id) } } }
    }

    override suspend fun respond(id: String, body: JSONObject, heard: (JSONObject) -> Unit): JSONObject {
        val model = running.withLock { start(id) }
        rest?.cancel()
        return try {
            model.respond(body, heard)
        } finally {
            restSoon()
        }
    }

    /** The memory goes back a while after the last question. */
    private fun restSoon() {
        rest?.cancel()
        rest = scope.launch {
            delay(REST_AFTER)
            running.withLock { stop() }
        }
    }

    private suspend fun stop() {
        lite?.closeAfter()
        lite = null
        runningId = ""
    }

    private suspend fun start(id: String): LiteModel {
        lite?.takeIf { runningId == id }?.let { return it }
        stop()
        val model = models.first { it.id == id }
        val path = file(model).path
        val cache = File(context.cacheDir, FOLDER).apply { mkdirs() }.path
        // A driver can take the whole app down with it: a start is counted before it is tried, and one that ends clears it.
        for ((gpu, tries) in listOf(true to GPU_TRIES, false to CPU_TRIES)) {
            val before = prefs.getInt(tries, 0)
            if (before >= TRIES) continue
            prefs.edit().putInt(tries, before + 1).commit()
            val chip = if (gpu) "graphics chip" else "processor"
            val began = System.nanoTime()
            try {
                val started = LiteModel(path, cache, gpu)
                prefs.edit().putInt(tries, 0).commit()
                lite = started
                _notes.tryEmit("${model.title} started on the $chip in ${(System.nanoTime() - began) / 1_000_000} ms")
                runningId = id
                restSoon()
                return started
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _notes.tryEmit("${model.title} does not start on the $chip: ${e.message}")
                // One that refuses does so every time.
                prefs.edit().putInt(tries, TRIES).commit()
            }
        }
        set(model, ModelState.Broken)
        error("${model.title} does not start on this phone")
    }

    private fun runs(): Boolean {
        if (Build.SUPPORTED_64_BIT_ABIS.isEmpty()) return false
        val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        return memory.totalMem >= MIN_MEMORY
    }

    private companion object {
        const val FOLDER = "models"
        const val DOWNLOAD = "download_"
        const val GPU_TRIES = "gpu_tries"
        const val CPU_TRIES = "cpu_tries"
        const val TRIES = 2
        const val LOOK_MS = 1_000L
        const val SPARE_BYTES = 500_000_000L
        val REST_AFTER = 10.minutes

        // A phone sold with 8 GB says a good deal less.
        const val MIN_MEMORY = 6_800_000_000L

        val GEMMA = PhoneModel(
            "gemma-4-e2b", "Gemma 4", 2_481_831_936,
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/c6a1202a829ddd234650c1adaebfa7215c935c8b/gemma-4-E2B-it.litertlm",
            "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415",
        )
    }
}
