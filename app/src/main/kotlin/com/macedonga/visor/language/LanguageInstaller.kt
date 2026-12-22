package com.macedonga.visor.language

import android.content.Context
import android.content.SharedPreferences
import com.macedonga.visor.core.assistant.PhoneSpeech
import com.macedonga.visor.core.assistant.PhoneSpeechException
import com.macedonga.visor.core.assistant.SpeechModels
import com.macedonga.visor.core.assistant.Voice
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.media.AirshipReceiver
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.login.MetaLogin
import com.macedonga.visor.pairs.pairPrefs
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** The language packs on this phone: its files, its speech and its Wi-Fi Direct to the glasses. */
@Singleton
class LanguageInstaller @Inject constructor(
    @ApplicationContext private val context: Context,
    login: MetaLogin,
    connection: GlassesConnection,
    settings: GlassesSettings,
    live: LiveStream,
    airship: AirshipReceiver,
    private val log: EventLog,
) : LanguageInstall(
    connection, settings, login.source, WifiCarrier(live, airship), PrefsPackMemory(context, "languages"),
    File(context.filesDir, "packs").path, log::add,
) {
    override suspend fun checkPhone(voiceId: String): Boolean {
        if (!isPhoneVoice(voiceId)) return true
        val language = languageOfVoice(voiceId) ?: error("unknown phone voice: $voiceId")
        val locale = language.javaLocale
        val voice = Voice(context)
        return try {
            val recognitionChecked = SpeechModels.supports(context, locale)
            voice.checkLanguage(locale)
            recognitionChecked
        } catch (e: PhoneSpeechException) {
            throw LanguageError(e.message.orEmpty(), when (e.problem) {
                PhoneSpeech.OLD_ANDROID -> Res.string.language_err_old_android
                PhoneSpeech.NO_RECOGNITION -> Res.string.language_err_no_recognition
                PhoneSpeech.NO_RECOGNITION_FOR_LANGUAGE -> Res.string.language_err_no_recognition_for
                PhoneSpeech.NO_VOICE -> Res.string.language_err_no_voice
            })
        } finally {
            voice.close()
        }
    }

    override fun prepare(language: GlassesLanguage) {
        SpeechModels.prepare(context, language.javaLocale) { log.add("Language: $it") }
    }
}

/** Wi-Fi Direct to the glasses, and airship over it. */
class WifiCarrier(private val live: LiveStream, private val airship: AirshipReceiver) : PackCarrier {
    override val data get() = live.wifiData
    override suspend fun overWifi(work: suspend (DataXConnection) -> String?): String? = live.overWifi(work)

    override suspend fun send(session: DataXConnection, namespace: String, name: String, path: String, uuid: ByteArray?, onProgress: (Long) -> Unit): String? =
        airship.send(session, namespace, name, File(path), uuid = uuid, onProgress = onProgress)
}

/** Which packs this phone put on each pair, in that pair's preferences [name]. */
class PrefsPackMemory(private val context: Context, private val name: String) : PackMemory {
    private var pair: String? = null
    private var prefs: SharedPreferences? = null

    @Synchronized
    private fun prefs(pair: String?): SharedPreferences =
        prefs?.takeIf { this.pair == pair } ?: pairPrefs(context, name, pair).also {
            prefs = it
            this.pair = pair
        }

    override fun installed(pair: String?): Set<String> = prefs(pair).getStringSet(INSTALLED, null).orEmpty()

    override fun keep(pair: String?, installed: Set<String>) {
        prefs(pair).edit().putStringSet(INSTALLED, installed).apply()
    }

    private companion object {
        const val INSTALLED = "installed"
    }
}
