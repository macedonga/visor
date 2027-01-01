package com.macedonga.visor.shared

import com.macedonga.visor.update.Release
import com.macedonga.visor.update.UpdateModel
import com.macedonga.visor.update.newerThan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import platform.Foundation.NSUserDefaults

/**
 * The iPhone's look for a newer Visor, twice a day while Visor runs: the newest of GitHub's releases that carry an IPA,
 * and its page to open. A build no release came from never looks.
 */
internal class IphoneUpdates(private val current: String, override val looks: Boolean, private val scope: CoroutineScope) : UpdateModel {
    private val defaults = NSUserDefaults.standardUserDefaults

    private val _enabled = MutableStateFlow(defaults.objectForKey(KEY_ENABLED) == null || defaults.boolForKey(KEY_ENABLED))
    override val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _newer = MutableStateFlow(if (looks && _enabled.value) saved()?.takeIf { newerThan(it.version, current) } else null)
    override val newer: StateFlow<Release?> = _newer.asStateFlow()

    private val _noted = MutableStateFlow(if (looks) saved()?.takeIf(::telling) else null)
    override val noted: StateFlow<Release?> = _noted.asStateFlow()
    override val otherPhone = "Android"

    init {
        if (looks) scope.launch {
            while (true) {
                if (_enabled.value && (nowMillis() - defaults.doubleForKey(KEY_CHECKED) > EVERY_MS || defaults.stringForKey(KEY_NOTES) == null)) check()
                delay(TICK_MS)
            }
        }
    }

    override fun setEnabled(on: Boolean) {
        _enabled.value = on
        defaults.setBool(on, KEY_ENABLED)
        if (on) scope.launch { check() } else _newer.value = null
    }

    private suspend fun check() {
        if (!looks) return
        // Offline or rate limited: the next tick tries again.
        val body = get(RELEASES, accept = "application/vnd.github+json") ?: return
        val all = runCatching { Json.parseToJsonElement(body.decodeToString()).jsonArray }.getOrNull() ?: return
        // A pre-release hears of later pre-releases; a release only of releases.
        val early = '-' in current
        val newest = all.mapNotNull { item ->
            val r = item.jsonObject
            val tag = r["tag_name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith(TAG) } ?: return@mapNotNull null
            val page = r["html_url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            // The releases before 4.0.0 were the Android app's alone.
            val assets = r["assets"]?.jsonArray.orEmpty().mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }
            if (assets.none { it.endsWith(".ipa") }) return@mapNotNull null
            if (r["draft"]?.jsonPrimitive?.booleanOrNull == true) return@mapNotNull null
            if (r["prerelease"]?.jsonPrimitive?.booleanOrNull == true && !early) return@mapNotNull null
            Release(tag.removePrefix(TAG), page, notes = r["body"]?.jsonPrimitive?.contentOrNull.orEmpty())
        }.reduceOrNull { a, b -> if (newerThan(b.version, a.version)) b else a } ?: return
        defaults.setDouble(nowMillis().toDouble(), KEY_CHECKED)
        defaults.setObject(newest.version, KEY_VERSION)
        defaults.setObject(newest.url, KEY_URL)
        defaults.setObject(newest.notes, KEY_NOTES)
        _noted.value = newest.takeIf(::telling)
        if (_enabled.value) _newer.value = newest.takeIf { newerThan(it.version, current) }
    }

    private fun saved(): Release? {
        val version = defaults.stringForKey(KEY_VERSION) ?: return null
        return Release(version, defaults.stringForKey(KEY_URL) ?: return null, notes = defaults.stringForKey(KEY_NOTES).orEmpty())
    }

    // Notes of a release behind this build are old news.
    private fun telling(release: Release) = release.version == current || newerThan(release.version, current)

    private companion object {
        // Newest first.
        const val RELEASES = "https://api.github.com/repos/macedonga/visor/releases?per_page=100"
        const val TAG = "v"
        const val EVERY_MS = 12 * 60 * 60 * 1000.0
        const val TICK_MS = 60 * 60 * 1000L
        const val KEY_ENABLED = "update.enabled"
        const val KEY_CHECKED = "update.checked"
        const val KEY_VERSION = "update.version"
        const val KEY_URL = "update.url"
        const val KEY_NOTES = "update.notes"
    }
}
