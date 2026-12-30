package com.macedonga.visor

import android.app.Application
import androidx.core.app.LocaleManagerCompat
import com.macedonga.visor.core.assistant.Reminders
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.transport.FileTrace
import com.macedonga.visor.link.DesktopDoor
import com.macedonga.visor.log.LogFeed
import com.macedonga.visor.outside.KitHost
import com.macedonga.visor.ui.phoneLocale
import com.macedonga.visor.update.Updates
import dagger.hilt.android.HiltAndroidApp
import java.io.File
import java.util.Locale
import javax.inject.Inject

/** Starts the log feed, so the event log records from the first moment, the reminders, the update check, the VDK and the door for computers. */
@HiltAndroidApp
class VisorApp : Application() {

    @Inject
    lateinit var logFeed: LogFeed

    @Inject
    lateinit var reminders: Reminders

    @Inject
    lateinit var updates: Updates

    @Inject
    lateinit var kit: KitHost

    @Inject
    lateinit var computers: DesktopDoor

    override fun onCreate() {
        super.onCreate()
        phoneLocale = { LocaleManagerCompat.getSystemLocales(this)[0] ?: Locale.getDefault() }
        // Debug builds keep every DataX message in files/datax.log.
        if (BuildConfig.DEBUG) DataXConnection.trace = FileTrace(File(filesDir, "datax.log"))
        // An update, a force stop or a permission taken away drops the alarms.
        reminders.check()
        updates.start()
        kit.start()
        computers.start()
    }
}
