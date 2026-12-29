package com.macedonga.visor.shared

import com.macedonga.visor.core.media.AccessoryJoin
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.glasses_title
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import org.jetbrains.compose.resources.getString
import platform.Foundation.NSBundle
import platform.Foundation.NSNumber

/** A way to join the glasses' own network as an accessory's, which the Swift shell brings. */
interface AccessoryWifi {
    /** Joins [ssid], showing the glasses as [name] where iOS asks, which it does only with [ask]; [reply] says how it went, once. */
    fun join(ssid: String, passphrase: String, name: String, ask: Boolean, reply: AccessoryReply)
}

/** How an accessory join went. */
class AccessoryReply internal constructor(private val done: (String?) -> Unit) {
    fun joined() = done(null)
    fun failed(why: String) = done(why)
}

private var accessoryWifi: AccessoryWifi? = null

/** Before launch, where this copy may join networks itself: the accessory join, tried before the one every copy has. */
fun useAccessoryWifi(join: AccessoryWifi) {
    accessoryWifi = join
}

/** The accessory join for the import, where this build has one. */
internal fun accessoryJoin(): AccessoryJoin? = accessoryWifi?.let { wifi ->
    AccessoryJoin { ssid, passphrase, ask ->
        val name = getString(Res.string.glasses_title)
        suspendCancellableCoroutine { waiting -> wifi.join(ssid, passphrase, name, ask, AccessoryReply { why -> if (waiting.isActive) waiting.resume(why) }) }
    }
}

/** The App Store's build, which its Info.plist says it is: no update of its own to look for. */
internal val appStoreBuild: Boolean = (NSBundle.mainBundle.objectForInfoDictionaryKey("VisorAppStore") as? NSNumber)?.boolValue == true
