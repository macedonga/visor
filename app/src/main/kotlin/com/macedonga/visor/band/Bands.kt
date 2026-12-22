package com.macedonga.visor.band

import android.content.Context
import android.util.Base64
import android.util.Log
import com.macedonga.visor.core.connection.objects
import com.macedonga.visor.core.identity.KeystoreSealer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** The bands set up here, in bands.json with their owner keys sealed by the Keystore. */
@Singleton
class Bands @Inject constructor(@ApplicationContext context: Context) : BandBook {
    private val file = File(context.filesDir, "bands.json")
    private val sealer = KeystoreSealer(alias = "visor.band")
    // Set when bands.json exists but cannot be read; the next write keeps it aside as bands.json.bad first.
    private var unreadable = false
    private val _all = MutableStateFlow(read())
    override val all: StateFlow<List<BandRecord>> = _all.asStateFlow()

    override fun forGlasses(serial: String?): BandRecord? = serial?.let { s -> _all.value.firstOrNull { it.glasses == s } }

    @Synchronized
    override fun save(band: BandRecord) {
        // One band per Display.
        _all.value = _all.value.filter { it.serial != band.serial && (band.glasses == null || it.glasses != band.glasses) } + band
        write()
    }

    private fun read(): List<BandRecord> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val list = JSONArray(file.readText())
            list.objects().map { o ->
                BandRecord(
                    serial = o.getString("serial"),
                    address = o.getString("address"),
                    publicKey = o.optString("public_key").takeIf { it.isNotEmpty() }?.let { Base64.decode(it, Base64.NO_WRAP) },
                    glasses = o.optString("glasses").takeIf { it.isNotEmpty() },
                    key = o.optString("key").takeIf { it.isNotEmpty() }?.let { sealer.unseal(Base64.decode(it, Base64.NO_WRAP)) },
                )
            }
        }.getOrElse {
            Log.w("Visor", "bands.json cannot be read", it)
            unreadable = true
            emptyList()
        }
    }

    private fun write() {
        if (unreadable) {
            runCatching { file.copyTo(File(file.parentFile, "${file.name}.bad"), overwrite = true) }.onFailure {
                Log.w("Visor", "bands.json could not be kept aside", it)
                return
            }
            unreadable = false
        }
        val list = JSONArray()
        for (b in _all.value) {
            list.put(
                JSONObject().put("serial", b.serial).put("address", b.address).put("glasses", b.glasses ?: "")
                    .put("public_key", b.publicKey?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: "")
                    .put("key", b.key?.let { Base64.encodeToString(sealer.seal(it), Base64.NO_WRAP) } ?: ""),
            )
        }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(list.toString())
        tmp.renameTo(file)
    }
}
