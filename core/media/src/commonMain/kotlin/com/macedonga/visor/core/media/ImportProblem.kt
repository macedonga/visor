package com.macedonga.visor.core.media

/**
 * Why an import did not bring [handles] over, for a person to read. It belongs to those captures: it goes once they are
 * saved, and the next import starts without it.
 */
data class ImportProblem(val kind: Kind, val handles: Set<String> = emptySet()) {
    enum class Kind {
        /** Android's Wi-Fi Direct took no call at all: only turning Wi-Fi off and on brings it back. */
        WIFI_STUCK,
        WIFI_FAILED,
        GLASSES_DID_NOT_JOIN,
        NO_WIFI_SESSION,
        WIFI_OFF,
        NOT_ALLOWED,
        FAILED,

        /** The glasses went quiet or away halfway: asleep in the closed case, or out of reach. */
        CUT_OFF,
        QUEUE_EMPTY,

        /** A file failed its checksum. The glasses count it delivered all the same. */
        DAMAGED,

        /** Everything came, but the phone's gallery would not take it. */
        NOT_SAVED,

        /** Wi-Fi to the glasses is held by the Live or the Display's mirror, so the import did not start. */
        WIFI_BUSY,
    }
}
