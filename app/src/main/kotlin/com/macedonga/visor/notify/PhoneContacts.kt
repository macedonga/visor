package com.macedonga.visor.notify

import android.Manifest
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.util.Log
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.settings.ContactSync
import com.macedonga.visor.core.settings.GlassesContact
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.ui.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

/** This phone's address book for [ContactSync]: every contact with a number that has a normalised form, by its Android id. */
@Singleton
class PhoneContacts @Inject constructor(
    @ApplicationContext private val context: Context,
    connection: GlassesConnection,
    settings: GlassesSettings,
) {
    private val contacts = ContactSync(connection, settings, log = { Log.i("Visor", it) }) {
        if (context.allows(Manifest.permission.READ_CONTACTS)) withContext(Dispatchers.IO) { read() } else null
    }

    fun start(scope: CoroutineScope) {
        contacts.start(scope)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = contacts.changed()
        }
        runCatching { context.contentResolver.registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true, observer) }
        scope.coroutineContext.job.invokeOnCompletion { runCatching { context.contentResolver.unregisterContentObserver(observer) } }
    }

    suspend fun sync(): String = contacts.sync()

    // Phone rows with a contact id, a name and a normalised number.
    private fun read(): List<GlassesContact> {
        val byId = LinkedHashMap<String, GlassesContact>()
        val columns = arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NORMALIZED_NUMBER, Phone.TYPE, Phone.LABEL, Phone.STARRED)
        context.contentResolver.query(Phone.CONTENT_URI, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)?.takeIf { it.isNotBlank() } ?: continue
                val name = c.getString(1)?.takeIf { it.isNotBlank() } ?: continue
                val number = c.getString(2)?.takeIf { it.isNotBlank() } ?: continue
                val type = c.getInt(3)
                val label = (if (type == Phone.TYPE_CUSTOM) c.getString(4) else Phone.getTypeLabel(context.resources, type, "")?.toString())
                    .orEmpty().ifBlank { "phone" }
                val n = GlassesContact.Number(typeCode(type), label, number)
                val old = byId[id]
                byId[id] = old?.copy(numbers = (old.numbers + n).distinctBy { it.number })
                    ?: GlassesContact(id, name, listOf(n), favorite = c.getInt(5) != 0)
            }
        }
        return byId.values.toList()
    }

    private companion object {
        // Android's phone type to the glasses': home 1, mobile 2, work 0, anything else 3.
        fun typeCode(type: Int) = when (type) {
            Phone.TYPE_HOME -> 1
            Phone.TYPE_MOBILE -> 2
            Phone.TYPE_WORK -> 0
            else -> 3
        }
    }
}
