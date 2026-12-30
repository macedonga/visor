package com.macedonga.visor.metaai

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/** A permission of the phone's: whether the app has it now, and the way to ask for it. */
class Access(val allowed: Boolean, val ask: () -> Unit)

/** The phone's speech recogniser while the mic is held. */
interface HeldEars {
    /** Listens in [language], a BCP 47 tag. */
    fun start(language: String)

    /** The mic was let go: the last words come back through [Listener.done]. */
    fun stop()
    fun cancel()

    interface Listener {
        fun ready()
        fun heard(text: String)
        fun level(value: Float)

        /** The words when the mic was let go; null when nothing was understood. */
        fun done(text: String?)
    }
}

/** What the assistant's pages ask of the phone they run on, beyond the assistant itself. */
interface AssistantPhone {
    /** Opens [url] in a browser over the app, for a sign-in or a provider's page. */
    fun browse(url: String)
    fun copy(text: String, label: String = "")
    fun paste(): String?

    /** [text] to another app, with the photo at [photo] when there is one. */
    fun share(text: String, photo: String?)

    /** The WAV at [path] to another app, called [name] there; false when it is gone. */
    fun shareSound(path: String, name: String): Boolean

    /** The language the app is shown in, as a BCP 47 tag. */
    @Composable
    fun language(): String

    /** The microphone for the composer: a refusal for good sends the next ask to the app's own page; [onRefused] on each no. */
    @Composable
    fun composerMic(onRefused: () -> Unit): Access

    /** The microphone for the settings, read again when the page comes back. */
    @Composable
    fun settingsMic(): Access

    /** Runs [then] with the microphone allowed or not: the headset fallback of the wake word records with it. */
    @Composable
    fun askMicThen(then: () -> Unit): () -> Unit

    /** Reaching home addresses, read again when the page comes back; [onGranted] when it is given. */
    @Composable
    fun localNetwork(onGranted: () -> Unit = {}): Access

    /** Alarms that ring on the minute, for the reminders; read again when the page comes back. */
    @Composable
    fun exactAlarms(): Access

    /** [url] is on the home network, by its name or by what it resolves to. */
    suspend fun reachesLocalNetwork(url: String): Boolean

    /** The camera over the page, for a QR code: [onRead] says whether a text was the one looked for. */
    @Composable
    fun CodeScan(onRead: (String) -> Boolean, onClose: () -> Unit)

    /** ChatGPT's own page over this one, for a sign-in that a dot's messages then use. */
    @Composable
    fun ChatGptSignIn(onSignedIn: () -> Unit, onClose: () -> Unit)

    /** The speech recogniser for the composer's hold-to-talk; null leaves the composer to typing. */
    @Composable
    fun rememberEars(listener: HeldEars.Listener): HeldEars?
}

/** The phone the assistant's pages run on, provided where they are shown. */
val LocalAssistantPhone = staticCompositionLocalOf<AssistantPhone> { error("no AssistantPhone") }
