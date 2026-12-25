package com.macedonga.visor

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.macedonga.visor.connection.GlassesService
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.design.VisorTheme
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.link.DesktopDoor
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.phone.askCompanionOnce
import com.macedonga.visor.phone.observeCompanions
import com.macedonga.visor.settings.AiConsentAsk
import com.macedonga.visor.update.Updates
import com.macedonga.visor.update.openLink
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** Hosts every screen; notifications, shortcuts and the tile open their place here. */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var updates: Updates
    @Inject lateinit var connection: GlassesConnection
    @Inject lateinit var log: EventLog
    @Inject lateinit var computers: DesktopDoor
    @Inject lateinit var assistant: AssistantConfigStore

    private val association = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { }

    /** Places to open, from a notification: each is taken once. */
    private val opens = Channel<String>(Channel.CONFLATED)

    // The demo, in memory only: a new launch opens on the welcome again.
    private val demo = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val open = if (savedInstanceState == null) intent?.let { it.getStringExtra(EXTRA_OPEN) ?: computerOf(it) } else null
        open?.let(::take)
        // The mark opens the app where the system splash leaves it, unless the launch goes straight somewhere else.
        val mark = savedInstanceState == null && open == null
        setContent {
            VisorTheme {
                var left by remember { mutableStateOf(false) }
                if (demo.value) {
                    DemoRoute(onLeave = {
                        left = true
                        demo.value = false
                    })
                } else {
                    VisorNav(opens.receiveAsFlow(), mark && !left, onDemo = { demo.value = true })
                    // Before the assistant sends a service anything, the person says it may.
                    AiConsentAsk(assistant)
                }
            }
        }
        // Connected glasses, with Visor in front: the moment to ask for them as companion device.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                connection.state.map { s -> (s.target?.link as? GlassesLink.Bluetooth)?.address?.takeIf { s.link == LinkState.READY } }
                    .distinctUntilChanged().filterNotNull()
                    .collect { address -> askCompanionOnce(this@MainActivity, address) { association.launch(IntentSenderRequest.Builder(it).build()) } }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        GlassesService.opened(this)
    }

    override fun onStop() {
        super.onStop()
        GlassesService.left()
    }

    // Also after the system's association dialog, which returns here.
    override fun onResume() {
        super.onResume()
        if (demo.value) return
        observeCompanions(this, log)
        GlassesService.hearInBackground(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        (intent.getStringExtra(EXTRA_OPEN) ?: computerOf(intent))?.let(::take)
    }

    // A computer's code, read by a camera app or opened from the site: the Computers page asks whether to link it.
    private fun computerOf(intent: Intent): String? =
        intent.takeIf { it.action == Intent.ACTION_VIEW }?.dataString?.takeIf(computers::read)?.let { OPEN_COMPUTERS }

    // The update notification comes here, not to the browser: a PendingIntent stays explicit.
    private fun take(open: String) {
        if (open == OPEN_UPDATE) updates.newer.value?.let { openLink(this, it.url) } else opens.trySend(open)
    }

    companion object {
        const val OPEN_UPDATE = "update"
        const val EXTRA_OPEN = "open"
        const val OPEN_GALLERY = "gallery"
        const val OPEN_LIVE = "live"
        const val OPEN_META_AI = "metaai"
        const val OPEN_ACCOUNTS = "accounts"
        const val OPEN_COMPUTERS = "computers"
        const val OPEN_REMINDERS = "reminders"
    }
}
