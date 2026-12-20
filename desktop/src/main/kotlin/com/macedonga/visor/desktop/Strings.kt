package com.macedonga.visor.desktop

import java.util.Locale

/**
 * The app's words. English is written here; another language gives its own for the ones it has, by name, and the
 * rest stay English. `%1$s` and `%1$d` are filled in when a line is shown.
 */
data class Strings(
    val home: String = "Home",
    val gallery: String = "Gallery",
    val settings: String = "Settings",
    val glasses: String = "Glasses",
    val preferences: String = "Preferences",

    val pairTitle: String = "Link your phone",
    val pairStep1: String = "Open Visor on your phone.",
    val pairStep2: String = "Go to Settings, then Computers, then Link a computer.",
    val pairStep3: String = "Point the camera at this code.",
    val pairSameWifi: String = "The phone and this computer must be on the same Wi-Fi.",

    val phoneNotFound: String = "%1\$s is not answering",
    val phoneNotFoundFix: String = "It must be on the same Wi-Fi as this computer, with Visor running.",
    val tryAgain: String = "Try again",
    val unlinkedOnPhone: String = "This computer was unlinked on the phone",
    val linkAgain: String = "Link again",
    val updateThis: String = "Visor on this computer is too old for the phone",
    val updateThisFix: String = "Get the update",
    val updatePhone: String = "Visor on the phone is too old for this computer",
    val updatePhoneFix: String = "Update Visor on the phone.",
    val refused: String = "The phone turned this computer away",

    val connected: String = "Ready",
    val connecting: String = "Looking for your glasses",
    val notConnected: String = "Not connected",
    val outOfReach: String = "Out of reach",
    val batteryLow: String = "Battery low",
    val charging: String = "Charging",
    val recording: String = "Recording",
    val noGlasses: String = "No glasses yet",
    val caseBattery: String = "Case",

    val newCount: String = "%1\$d new",
    val allImported: String = "Everything is on this computer",
    val importAll: String = "Import",
    val importCount: String = "Import %1\$d",
    val importing: String = "Importing %1\$d of %2\$d",
    val fromGlasses: String = "From the glasses to the phone",
    val waitingForPhone: String = "Waiting for the phone",
    val stop: String = "Stop",
    val openFolder: String = "Open folder",
    val notImported: String = "%1\$d did not come over",
    val whyGone: String = "No longer on the phone",
    val whyGlasses: String = "The glasses did not hand it over",
    val whyDisk: String = "This computer could not save it",
    val whyLink: String = "The link kept dropping",
    val dismiss: String = "Dismiss",

    val selected: String = "%1\$d selected",
    val clear: String = "Clear",
    val onGlasses: String = "On the glasses",
    val imported: String = "Imported",
    val galleryEmpty: String = "No photos or videos yet",
    val today: String = "Today",
    val yesterday: String = "Yesterday",
    val close: String = "Close",

    val search: String = "Search",
    val pinned: String = "Pinned",
    val noResults: String = "Nothing found",
    val settingsLocked: String = "Connect the glasses to change settings",
    val noAnswer: String = "The glasses did not answer",
    val settingsEmpty: String = "The phone has not sent the settings yet",

    val name: String = "Name",
    val model: String = "Model",
    val serial: String = "Serial number",
    val firmware: String = "Firmware",
    val battery: String = "Battery",
    val pairs: String = "Your glasses",
    val use: String = "Use",
    val inUse: String = "In use",

    val importTo: String = "Import to",
    val choose: String = "Choose",
    val autoImport: String = "Import new photos and videos as they arrive",
    val originals: String = "Keep what the glasses sent",
    val originalsNote: String = "The full photo, the motion log and the clip, in a folder of their own.",
    val background: String = "Keep running when the window is closed",
    val phone: String = "Phone",
    val unlink: String = "Unlink",
    val unlinkAsk: String = "Unlink %1\$s?",
    val cancel: String = "Cancel",
    val version: String = "Version",
    val updateTo: String = "Update to %1\$s",

    val openVisor: String = "Open Visor",
    val quit: String = "Quit",
)

/** The words for this computer's language. */
val T: Strings = TRANSLATIONS[Locale.getDefault().language] ?: Strings()

fun String.fill(vararg values: Any): String = String.format(Locale.getDefault(), this, *values)
