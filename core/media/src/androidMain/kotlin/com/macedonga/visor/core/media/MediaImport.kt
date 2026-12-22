package com.macedonga.visor.core.media

import android.content.Context
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.SessionHostFactory
import com.macedonga.visor.core.identity.IdentityStore
import java.io.File

/**
 * The import on Android: the engine over a Wi-Fi Direct group this phone owns, saving to the phone's gallery.
 */
class MediaImport private constructor(
    connection: GlassesConnection,
    receiver: AirshipReceiver,
    store: IdentityStore,
    hosts: SessionHostFactory,
    network: ImportNetwork,
    private val shelf: PhoneShelf,
) : ImportEngine(connection, receiver, store, hosts, network, shelf) {

    constructor(
        context: Context,
        albums: Albums,
        connection: GlassesConnection,
        receiver: AirshipReceiver,
        store: IdentityStore,
        hosts: SessionHostFactory,
    ) : this(connection, receiver, store, hosts, PhoneGroupNetwork(context, connection), PhoneShelf(context, albums))

    /** What each capture brought to this phone became, and its originals. */
    val index: GalleryIndex get() = shelf.index

    /** Where the phone was when the glasses took something. */
    val places: PlaceLog get() = shelf.places

    /** Where photos are edited from their originals. */
    val darkroom: Darkroom get() = shelf.darkroom

    /** Whether a video this size came out of the glasses' own two-stage stabilization. The app sets it from the glasses' settings. */
    var steadiedOnGlasses: (Int, Int) -> Boolean
        get() = shelf.steadiedOnGlasses
        set(value) {
            shelf.steadiedOnGlasses = value
        }

    /** Whether videos the glasses did not steady are steadied on the phone; the app sets it from the user's switch. */
    var steadyOnPhone: () -> Boolean
        get() = shelf.steadyOnPhone
        set(value) {
            shelf.steadyOnPhone = value
        }

    /** [input] steadied or cut as an import would, into [output], with the logs kept for [handle]: for checking by hand. */
    fun finishAgain(input: File, handle: String, output: File, landscape: Boolean, steadiness: Int): String =
        shelf.finishAgain(input, handle, output, landscape, steadiness)
}
