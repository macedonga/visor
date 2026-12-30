package com.macedonga.visor.login

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.identity.bloks.BloksHost
import com.macedonga.visor.core.identity.bloks.BloksSession
import com.macedonga.visor.core.identity.bloks.Button
import com.macedonga.visor.core.identity.bloks.Event
import com.macedonga.visor.core.identity.bloks.Field
import com.macedonga.visor.core.identity.bloks.Flat
import com.macedonga.visor.core.identity.bloks.Heading
import com.macedonga.visor.core.identity.bloks.Paragraph
import com.macedonga.visor.core.identity.token.AuthorizeRequest
import com.macedonga.visor.settings.SheetAnswers
import com.macedonga.visor.settings.SheetBody
import com.macedonga.visor.settings.VisorSheet
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

@HiltViewModel
class NativeLoginViewModel @Inject constructor(val login: MetaLogin, @ApplicationContext private val context: Context) : ViewModel() {
    private var session: BloksSession? = null
    private var startedFor: AuthorizeRequest? = null
    private val _state = MutableStateFlow<BloksSession.State?>(null)
    val state: StateFlow<BloksSession.State?> = _state.asStateFlow()

    /** What a screen asked of the window (no screenshots, screen kept on) and a date it asked for. */
    val secure = MutableStateFlow(false)
    val keepOn = MutableStateFlow(false)
    val dateAsk = MutableStateFlow<DateAsk?>(null)

    class DateAsk(val initialSeconds: Long?, val done: (Long?) -> Unit)

    private val host = object : BloksHost {
        override fun openUrl(url: String) {
            runCatching {
                val tab = CustomTabsIntent.Builder().build()
                tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                tab.launchUrl(context, Uri.parse(url))
            }
        }

        override fun haptic() {
            runCatching {
                val vibrator = context.getSystemService(VibratorManager::class.java)?.defaultVibrator
                vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            }
        }

        override fun shareText(text: String) {
            runCatching { com.macedonga.visor.ui.shareText(context, text) }
        }

        override fun dial(number: String) {
            runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }

        override fun copy(text: String) = com.macedonga.visor.ui.copy(context, text)

        override fun secure(on: Boolean) {
            secure.value = on
        }

        override fun keepScreenOn(on: Boolean) {
            keepOn.value = on
        }

        override fun pickDate(initialSeconds: Long?, withTime: Boolean, done: (Long?) -> Unit) {
            dateAsk.value = DateAsk(initialSeconds, done)
        }

        override val apiLevel: Int get() = Build.VERSION.SDK_INT
        override val fontScale: Float get() = context.resources.configuration.fontScale
        override val densityDpi: Int get() = context.resources.displayMetrics.densityDpi
        override val screenReader: Boolean
            get() = context.getSystemService(AccessibilityManager::class.java)?.let { it.isEnabled && it.isTouchExplorationEnabled } == true
        override val reduceMotion: Boolean
            get() = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }

    /** Starts once per login request; the session outlives recomposition and rotation with this model. */
    fun start(onDone: () -> Unit): BloksSession? {
        val request = login.pending ?: return null
        session?.takeIf { startedFor === request }?.let { return it }
        session?.close()
        startedFor = request
        _state.value = null
        secure.value = false
        keepOn.value = false
        dateAsk.value = null
        return login.nativeSession(darkMode = true, host = host).also { s ->
            session = s
            s.onState = { _state.value = it }
            s.onOutcome = { outcome ->
                Handler(Looper.getMainLooper()).post {
                    if (login.pending === request) {
                        login.finishNative(outcome)
                        onDone()
                    }
                }
            }
            s.start(request.url)
        }
    }

    override fun onCleared() {
        session?.close()
        if (startedFor != null && login.pending === startedFor) login.finishNative(BloksSession.Outcome.Cancelled)
    }
}

/** Meta's login screens on the shared login page, each reduced to its title, lines, fields and buttons. */
@Composable
fun NativeLoginPage(onDone: () -> Unit, model: NativeLoginViewModel = hiltViewModel()) {
    val session = remember { model.start(onDone) }
    if (session == null) {
        LaunchedEffect(Unit) { onDone() }
        return
    }
    WindowFlags(model)
    DateAsked(model)
    val ok = stringResource(android.R.string.ok)
    val scope = rememberCoroutineScope()
    val login = remember(session, ok) { BloksLogin(session, model.state, ok, scope) }
    MetaLoginPage(login)
}

/** The login page's model over a Bloks session: each state Meta draws, as the shared page's step. */
private class BloksLogin(private val session: BloksSession, state: StateFlow<BloksSession.State?>, private val ok: String, scope: CoroutineScope) : LoginModel {
    override val step: StateFlow<LoginStep?> = state.map { it?.let(::stepOf) }.stateIn(scope, SharingStarted.Eagerly, state.value?.let(::stepOf))

    override fun back() = session.back()
    override fun stuck() = session.stuck()
    override fun dismissDialog() = session.dismissDialog()

    private fun stepOf(s: BloksSession.State): LoginStep {
        val screen = Flat.of(s.ui, s.title)
        val items = screen.items.map { item ->
            when (item) {
                is Heading -> LoginItem.Heading(item.text)
                is Paragraph -> LoginItem.Paragraph(item.spans.map { span -> LoginSpan(span.text, span.onClick?.let { e -> { session.run(e) } }) }, item.error)
                is Field -> {
                    val input = item.input
                    LoginItem.Field(
                        label = item.label, text = input.text, hint = input.hint, keyboard = input.keyboard.orEmpty(), secret = input.secret,
                        maxLength = input.maxLength, enabled = input.enabled,
                        onText = { text ->
                            session.setText(input.node, text)
                            input.onChange?.let(session::run)
                        },
                        onSubmit = input.onSubmit?.let { e -> { session.run(e) } },
                        onFocus = { focused -> (if (focused) input.onFocus else input.onBlur)?.let(session::run) },
                    )
                }
                is Button -> LoginItem.Button(item.label, item.primary, item.enabled) { session.run(item.event) }
            }
        }
        val dialog = s.dialog?.let { d ->
            LoginDialog(d.title, d.message, d.failed, d.buttons.map { (label, handler) ->
                (label ?: ok) to {
                    session.dismissDialog()
                    handler?.let { session.invoke(it, listOf(null, null)) }
                }
            })
        }
        return LoginStep(
            s.version, s.depth, items, s.busy, screen.back?.let { e -> { session.run(e) } }, dialog,
            s.toast, s.toastCount, s.toastMillis,
        )
    }
}

/** A screen's window wishes: no screenshots while it shows a secret, the screen kept on while it waits. */
@Composable
private fun WindowFlags(model: NativeLoginViewModel) {
    val secure by model.secure.collectAsStateWithLifecycle()
    val keepOn by model.keepOn.collectAsStateWithLifecycle()
    val window = (LocalActivity.current as? ComponentActivity)?.window ?: return
    DisposableEffect(secure, keepOn) {
        if (secure) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}

/** A date a screen asks for (a birthday), answered in unix seconds. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateAsked(model: NativeLoginViewModel) {
    val ask by model.dateAsk.collectAsStateWithLifecycle()
    val current = ask ?: return
    val picker = rememberDatePickerState(initialSelectedDateMillis = current.initialSeconds?.times(1000))
    val answer = { seconds: Long? ->
        model.dateAsk.value = null
        current.done(seconds)
    }
    VisorSheet({ answer(null) }) {
        SheetBody { DatePicker(picker, title = null, headline = null, showModeToggle = false, colors = DatePickerDefaults.colors(containerColor = Visor.colors.surface)) }
        SheetAnswers(stringResource(R.string.settings_save), { answer(picker.selectedDateMillis?.div(1000)) }, stringResource(R.string.cancel), { answer(null) })
    }
}

private fun BloksSession.run(event: Event) = invoke(event.handler, event.args)
