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

    val asleep: String = "Asleep",
    val inCase: String = "In the case",
    val importingNow: String = "Importing",
    val glassesDefault: String = "Meta glasses",
    val photo: String = "Photo",
    val livePhoto: String = "Live photo",
    val video: String = "Video",
    val details: String = "Details",
    val file: String = "File",
    val camera: String = "Camera",
    val resolution: String = "Resolution",
    val length: String = "Length",
    val size: String = "Size",
    val where: String = "Where",
    val exposure: String = "Exposure",
    val optics: String = "Optics",
    val onPhone: String = "On the phone",
    val onComputer: String = "On this computer",
    val play: String = "Play",
    val pause: String = "Pause",
    val mute: String = "Mute",
    val unmute: String = "Unmute",
    val previous: String = "Previous",
    val next: String = "Next",
    val showInFolder: String = "Show in folder",
    val fullScreen: String = "Full screen",
    val exitFullScreen: String = "Exit full screen",
    val cantPlay: String = "This computer cannot play this video",
    val openWith: String = "Open in another app",
    val importToSee: String = "Import it to see it in full",
    val megapixels: String = "MP",
    val seconds: String = "s",
    val millimetres: String = "mm",

    val agoNow: String = "just now",
    val agoMinutes: String = "%1\$d min ago",
    val agoHours: String = "%1\$d h ago",
    val agoDays: String = "%1\$d d ago",
    val seenAgo: String = "Seen %1\$s",
    val connect: String = "Connect",
    val factFree: String = "Free space",
    val factVolume: String = "Volume",
    val factTemperature: String = "Temperature",
    val factLastCapture: String = "Last capture",
    val about: String = "About",
    val thisComputer: String = "This computer",
    val phoneLinked: String = "Connected",
    val phoneLooking: String = "Looking for the phone",

    val newItems: String = "%1\$d new",
    val managePairs: String = "Manage glasses…",
    val unreachable: String = "Not reachable",
    val reconnect: String = "Reconnect",
    val live: String = "Live",
    val automations: String = "Automations",
    val api: String = "API",
    val copied: String = "Copied",
    val copy: String = "Copy",
    val connectThese: String = "Connect these glasses to change their settings.",


    val openVisor: String = "Open Visor",
    val quit: String = "Quit",
)

/** The words for this computer's language. */
val T: Strings = TRANSLATIONS[Locale.getDefault().language] ?: Strings()

/**
 * How dates and numbers are written beside the words: in the words' language, the way this computer's region writes
 * them. A system set to one language and another region's formats would else put an English date in an Italian screen.
 */
val WRITTEN: Locale = Locale.Builder()
    .setLanguage(if (Locale.getDefault().language in TRANSLATIONS) Locale.getDefault().language else "en")
    .setRegion(Locale.getDefault(Locale.Category.FORMAT).country)
    .build()

fun String.fill(vararg values: Any): String = String.format(WRITTEN, this, *values)
