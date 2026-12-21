package com.macedonga.visor.desktop.update

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A release newer than this build. */
data class Release(val version: String, val page: String, val notes: String)

/** Asks GitHub for the latest release of Visor, every six hours while [scope] lives. */
class Updates(
    private val current: String, private val scope: CoroutineScope,
    /** Whether Visor asks by itself. Off, only the person's own check asks. */
    private val auto: () -> Boolean = { true },
    private val log: (String) -> Unit = {},
) {
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
    private val _available = MutableStateFlow<Release?>(null)

    /** The latest release, when it is newer than this build. */
    val available: StateFlow<Release?> = _available.asStateFlow()
    private var loop: Job? = null

    /** Checks now and then every six hours. Only the first call starts the loop. */
    @Synchronized
    fun start() {
        if (loop != null) return
        loop = scope.launch {
            while (true) {
                if (auto()) check()
                delay(EVERY_MS)
            }
        }
    }

    /** A development run has no version to compare, and nothing to check. */
    val checks: Boolean get() = current.firstOrNull()?.isDigit() == true

    enum class Checked { NEWER, CURRENT, FAILED }

    /** One check a person asked for, and what came of it. */
    suspend fun ask(): Checked {
        val latest = try {
            withContext(Dispatchers.IO) { fetch() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            log("asked check failed: ${e.javaClass.simpleName}: ${e.message}")
            null
        } ?: return Checked.FAILED
        val newer = latest.takeIf { newerThan(it.version, current) }
        _available.value = newer
        log("asked check: latest is ${latest.version}, this is $current")
        return if (newer != null) Checked.NEWER else Checked.CURRENT
    }

    /** One check now. Returns the release when it is newer than this build; failures leave [available] as it was. */
    suspend fun check(): Release? {
        // A development run has no version to compare.
        if (current.firstOrNull()?.isDigit() != true) return null
        val latest = try {
            withContext(Dispatchers.IO) { fetch() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            log("check failed: ${e.javaClass.simpleName}: ${e.message}")
            null
        } ?: return null
        val newer = latest.takeIf { newerThan(it.version, current) }
        _available.value = newer
        log("check: latest is ${latest.version}, this is $current")
        return newer
    }

    private fun fetch(): Release? {
        val request = HttpRequest.newBuilder(URI.create(LATEST))
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Visor-Desktop")
            .timeout(Duration.ofSeconds(15))
            .GET()
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() != 200) {
            log("the releases answered ${response.statusCode()}")
            return null
        }
        val latest = json.decodeFromString(Latest.serializer(), response.body())
        if (latest.draft || latest.prerelease) return null
        val tag = latest.tagName ?: return null
        val page = latest.htmlUrl ?: return null
        return Release(tag.removePrefix("v"), page, latest.body.orEmpty())
    }

    @Serializable
    private class Latest(
        @SerialName("tag_name") val tagName: String? = null,
        @SerialName("html_url") val htmlUrl: String? = null,
        val body: String? = null,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
    )

    private companion object {
        const val LATEST = "https://api.github.com/repos/macedonga/visor/releases/latest"
        const val EVERY_MS = 6 * 60 * 60 * 1000L
        val json = Json { ignoreUnknownKeys = true }
    }
}

/** True when [version] is newer than [than]: "1.4.0" > "1.3.9", "1.4.0" > "1.4.0-beta1"; a leading "v" is ignored. */
fun newerThan(version: String, than: String): Boolean {
    fun parts(v: String) = v.removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val x = parts(version)
    val y = parts(than)
    for (i in 0 until maxOf(x.size, y.size)) {
        val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
        if (d != 0) return d > 0
    }
    return '-' !in version && '-' in than
}
