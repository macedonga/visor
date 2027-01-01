package com.macedonga.visor.band

import com.macedonga.visor.core.identity.provision.ProvisionStep
import com.macedonga.visor.core.identity.token.TokenError
import kotlinx.coroutines.flow.StateFlow

/** A Neural Band this phone owns: where it is, the key its lease hints name, the Display it goes with, and its own owner key. */
data class BandRecord(val serial: String, val address: String, val publicKey: ByteArray?, val glasses: String?, val key: ByteArray? = null) {
    override fun equals(other: Any?): Boolean =
        other is BandRecord && serial == other.serial && address == other.address && glasses == other.glasses &&
            publicKey.contentEquals(other.publicKey) && key.contentEquals(other.key)

    override fun hashCode(): Int = serial.hashCode()
}

/** The bands set up here, kept apart from the glasses' identity store so the home never takes one for a pair. */
interface BandBook {
    val all: StateFlow<List<BandRecord>>

    fun forGlasses(serial: String?): BandRecord? = serial?.let { s -> all.value.firstOrNull { it.glasses == s } }

    /** Keeps [band], one per Display. */
    fun save(band: BandRecord)
}

/** Change owner on the Neural Band, as on the glasses: same svc36 steps, same owner key, over its own PSM. */
interface BandSetup {
    sealed interface Status {
        data object Idle : Status
        data class Running(val step: ProvisionStep?) : Status
        data class Done(val serial: String) : Status
        data class Failed(val reason: Reason) : Status
    }

    enum class Reason { NO_GLASSES, NOT_PAIRED, NO_ANSWER, REFUSED, WRONG_OWNER, BLUETOOTH_OFF, LOGGED_OUT, META_UNREACHABLE, META_REFUSED, FAILED }

    companion object {
        /** Why Meta gave no token for the change of owner. */
        fun reason(error: TokenError): Reason = if (error.unreachable) Reason.META_UNREACHABLE else Reason.META_REFUSED
    }

    val status: StateFlow<Status>

    fun start()
}

/** Visor's manifest for a pair put on the glasses and their band, where the phone keeps one. */
interface PairManifest {
    /** Reads the glasses' receipt key when needed, then installs; throws when it did not go in. */
    suspend fun install(glasses: String, address: String, build: String)

    /** Whether [error] from [install] says the band did not answer. */
    fun bandAway(error: Exception): Boolean
}

/** The manifest a pair holds, as the band gets it: the authority's public key, the manifest, its salt and version. */
class HeldManifest(val authority: ByteArray, val manifest: ByteArray, val salt: ByteArray, val version: Long = 0)

/** The band products, as their adverts name them. */
val BAND_PRODUCTS = setOf(1537, 1538)
