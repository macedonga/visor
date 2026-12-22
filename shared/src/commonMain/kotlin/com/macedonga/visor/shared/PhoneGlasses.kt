package com.macedonga.visor.shared

import com.macedonga.visor.pairs.KnownPair
import com.macedonga.visor.settings.GlassesModel
import com.macedonga.visor.settings.MetaAccount
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The Glasses page's model over a [Phone], with the pairs and their last readings as the [home] has them. */
class PhoneGlasses(private val phone: Phone, private val home: PhoneHome, scope: CoroutineScope) : GlassesModel {
    override val state get() = phone.glasses
    override val running get() = phone.running
    override val pairs get() = home.pairs
    override val seen get() = home.seen
    override val looks get() = phone.looks
    override val account: StateFlow<MetaAccount> =
        phone.loggedIn.map(::accountOf).stateIn(scope, SharingStarted.Eagerly, accountOf(phone.loggedIn.value))

    // An iPhone has the LE link only.
    override val overLe = MutableStateFlow(true)

    override fun refresh() {
        // The page asks Meta again for a look it does not have yet.
        if (looks.look.value == null && !looks.asking.value) looks.retry()
    }

    override fun connect(pair: KnownPair?) = if (pair == null) phone.connect() else phone.choose(pair.serial)
    override fun disconnect() = phone.disconnect()

    override fun forget(serial: String, then: () -> Unit) {
        phone.forget(serial)
        home.memory.forget(serial)
        then()
    }

    override fun logOut() = phone.logOut()
}

private fun accountOf(loggedIn: Boolean) = if (loggedIn) MetaAccount.IN else MetaAccount.OUT
