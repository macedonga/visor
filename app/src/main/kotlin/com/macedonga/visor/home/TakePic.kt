package com.macedonga.visor.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.R
import com.macedonga.visor.core.connection.Shutter
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.media.Capture
import com.macedonga.visor.core.media.MediaImport
import com.macedonga.visor.settings.SIDE
import com.macedonga.visor.settings.SheetBody
import com.macedonga.visor.settings.SheetTitle
import com.macedonga.visor.settings.VisorSheet
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

enum class SnapStep { TAKING, BRINGING, DESCRIBING }

/** Where the Take pic tile is: a step under way, the photo with what Google says of it, or why it stopped. */
sealed interface PhotoLook {
    data class Working(val step: SnapStep) : PhotoLook
    class Described(val jpeg: ByteArray, val text: String) : PhotoLook
    data class Failed(val why: String) : PhotoLook
}

/** A photo taken on the glasses and brought to the phone, as the gallery imports it. */
@Singleton
class GlassesSnapshot @Inject constructor(
    @ApplicationContext private val context: Context,
    private val shutter: Shutter,
    private val media: MediaImport,
) {
    /** The new photo as a JPEG, upright, at most [maxSide] px on its long side. Throws with the reason when it cannot. */
    suspend fun take(maxSide: Int = 1568, onStep: (SnapStep) -> Unit = {}): ByteArray {
        onStep(SnapStep.TAKING)
        val before = media.captures.value.mapTo(HashSet()) { it.handle }
        check(shutter.photo()) { "The glasses did not take the photo." }
        onStep(SnapStep.BRINGING)
        // The glasses list a photo only once it is processed, and say nothing when it is: ask until it shows.
        val capture = withTimeoutOrNull(LIST_WAIT_MS) {
            var found: Capture? = null
            while (found == null) {
                delay(LIST_POLL_MS)
                media.refresh()
                found = media.captures.value.firstOrNull { it.handle !in before && it.still != null }
            }
            found
        } ?: error("The photo did not show up on the glasses.")
        // Auto-import may bring it first; either way it lands in the gallery index.
        if (capture.handle !in media.index.entries.value) media.import(listOf(capture))
        val kept = withTimeoutOrNull(IMPORT_WAIT_MS) { media.index.entries.mapNotNull { it[capture.handle] }.first() }
            ?: error("The photo did not come over to the phone.")
        return withContext(Dispatchers.IO) { jpegOf(Uri.parse(kept.uri), maxSide) }
    }

    // ImageDecoder applies the Exif orientation, so the photo comes out upright.
    private fun jpegOf(uri: Uri, maxSide: Int): ByteArray {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val scale = maxSide.toFloat() / maxOf(info.size.width, info.size.height)
            if (scale < 1f) decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    private companion object {
        const val LIST_POLL_MS = 2_000L
        const val LIST_WAIT_MS = 45_000L
        const val IMPORT_WAIT_MS = 90_000L
    }
}

/** Google's Gemini, asked what a photo shows. The key is google.api.key in local.properties. */
object GoogleVision {
    private const val API = "https://generativelanguage.googleapis.com/v1beta"
    private const val MODEL = "gemini-flash-latest"
    private const val PROMPT = "Describe what this photo shows in two or three sentences."

    suspend fun describe(jpeg: ByteArray, prompt: String = PROMPT): String = withContext(Dispatchers.IO) {
        val key = BuildConfig.GOOGLE_API_KEY
        check(key.isNotBlank()) { "No Google API key: add google.api.key to local.properties and build again." }
        val parts = JSONArray()
            .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))))
            .put(JSONObject().put("text", prompt))
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
        val http = URL("$API/models/$MODEL:generateContent").openConnection() as HttpURLConnection
        try {
            http.requestMethod = "POST"
            http.connectTimeout = 15_000
            http.readTimeout = 60_000
            http.doOutput = true
            http.setRequestProperty("Content-Type", "application/json")
            http.setRequestProperty("x-goog-api-key", key)
            http.outputStream.use { it.write(body.toString().toByteArray()) }
            val ok = http.responseCode in 200..299
            val text = (if (ok) http.inputStream else http.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            check(ok) {
                val why = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull() ?: text.take(200)
                "Google answered ${http.responseCode}: $why"
            }
            val answer = JSONObject(text).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
            (0 until answer.length()).joinToString("") { answer.getJSONObject(it).optString("text") }.trim()
                .ifEmpty { error("Google sent no description.") }
        } finally {
            http.disconnect()
        }
    }
}

@Composable
fun PhotoLookSheet(look: PhotoLook, onClose: () -> Unit) {
    VisorSheet(onClose) {
        SheetBody {
            val sub = when (look) {
                is PhotoLook.Working -> stringResource(
                    when (look.step) {
                        SnapStep.TAKING -> R.string.take_pic_taking
                        SnapStep.BRINGING -> R.string.take_pic_bringing
                        SnapStep.DESCRIBING -> R.string.take_pic_describing
                    },
                )
                is PhotoLook.Failed -> look.why
                is PhotoLook.Described -> null
            }
            SheetTitle(stringResource(R.string.home_place_take_photo), sub)
            if (look is PhotoLook.Described) {
                val image = remember(look) { BitmapFactory.decodeByteArray(look.jpeg, 0, look.jpeg.size)?.asImageBitmap() }
                if (image != null) {
                    Image(
                        image, null,
                        Modifier.padding(horizontal = SIDE).fillMaxWidth().clip(RoundedCornerShape(16.dp)),
                        contentScale = ContentScale.FillWidth,
                    )
                }
                Text(look.text, style = Visor.type.body, color = Visor.colors.textPrimary, modifier = Modifier.padding(horizontal = SIDE).padding(top = 16.dp))
            }
        }
    }
}
