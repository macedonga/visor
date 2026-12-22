@file:OptIn(KitInternal::class)

package com.macedonga.visor.outside

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.macedonga.visor.computers.LiveAnswers
import com.macedonga.visor.core.media.LiveSettingsStore
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.LivePhoto
import com.macedonga.visor.kit.server.Caller
import com.macedonga.visor.log.EventLog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** The Live for VDK apps, as for a computer; an app on this phone reads a photo from a content URI it is given. */
@Singleton
class KitLive @Inject constructor(
    @ApplicationContext private val context: Context,
    live: LiveStream,
    settings: LiveSettingsStore,
    log: EventLog,
) : LiveAnswers(live, { settings.settings.value }, log::add) {

    override fun handOver(caller: Caller, heic: ByteArray): LivePhoto {
        val folder = File(context.cacheDir, FOLDER).apply { mkdirs() }
        val now = System.currentTimeMillis()
        // An app has a few minutes to read its photo.
        folder.listFiles()?.filter { now - it.lastModified() > KEEP_MS }?.forEach(File::delete)
        val file = File(folder, "live-$now.heic").apply { writeBytes(heic) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        context.grantUriPermission(caller.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return LivePhoto(HEIC, uri = uri.toString())
    }

    private companion object {
        const val FOLDER = "kit"
        const val KEEP_MS = 10 * 60_000L
    }
}
