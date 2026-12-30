package com.macedonga.visor.settings

import android.content.Context
import android.content.Intent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import com.macedonga.visor.LoginKey
import com.macedonga.visor.OnboardingKey
import com.macedonga.visor.connection.GlassesService
import com.macedonga.visor.connection.LinkKind
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.connection.GlassesTarget
import com.macedonga.visor.core.identity.IdentityStore
import com.macedonga.visor.home.LastSeen
import com.macedonga.visor.home.SeenBook
import com.macedonga.visor.login.MetaLogin
import com.macedonga.visor.login.WebLoginActivity
import com.macedonga.visor.pairs.KnownPair
import com.macedonga.visor.pairs.Looks
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class GlassesPageModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: GlassesConnection,
    val login: MetaLogin,
    kind: LinkKind,
    private val store: IdentityStore,
    override val looks: Looks,
    private val lastSeen: LastSeen,
) : ViewModel(), GlassesModel {
    override val state get() = connection.state
    override val running get() = connection.running
    override val seen: SeenBook get() = lastSeen
    override val overLe = kind.overLe
    override val account: StateFlow<MetaAccount> = login.status.map(::accountOf).stateIn(viewModelScope, SharingStarted.Eagerly, accountOf(login.status.value))

    private val _pairs = MutableStateFlow<List<KnownPair>>(emptyList())

    /** The glasses set up on this phone. */
    override val pairs: StateFlow<List<KnownPair>> = _pairs.asStateFlow()

    override fun refresh() {
        login.refresh()
        // The page asks Meta again for a look it does not have yet.
        if (looks.look.value == null && !looks.asking.value) looks.retry()
        viewModelScope.launch(Dispatchers.IO) { reload() }
    }

    override fun connect(pair: KnownPair?) =
        GlassesService.start(context, pair?.let { GlassesTarget(GlassesLink.Bluetooth(it.address), it.serial) })

    override fun disconnect() = GlassesService.disconnect(context)

    override fun forget(serial: String, then: () -> Unit) {
        GlassesService.stop(context)
        viewModelScope.launch(Dispatchers.IO) {
            store.remove(serial)
            lastSeen.forget(serial)
            reload()
            withContext(Dispatchers.Main) { then() }
        }
    }

    override fun logOut() = login.logOut()

    private fun reload() {
        _pairs.value = runCatching { store.all() }.getOrDefault(emptyList()).map { KnownPair(it.serial, it.glassesAddress) }
    }
}

private fun accountOf(status: MetaLogin.Status) = when (status) {
    MetaLogin.Status.LoggedIn -> MetaAccount.IN
    MetaLogin.Status.Working -> MetaAccount.WORKING
    else -> MetaAccount.OUT
}

/** The Glasses page over this app's services, leading to its login and setup. */
@Composable
fun GlassesRoute(open: (NavKey) -> Unit, model: GlassesPageModel = hiltViewModel()) = GlassesPage(
    model,
    // The login page reads the request begin() leaves pending.
    onLogin = { model.login.begin(); open(LoginKey) },
    onWebLogin = LocalContext.current.let { context -> { context.startActivity(Intent(context, WebLoginActivity::class.java)) } },
    onChangeOwner = { open(OnboardingKey(login = true, address = it)) },
    onSetUp = { open(OnboardingKey()) },
)
