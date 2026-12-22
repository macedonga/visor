package com.macedonga.visor.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.connection.isDisplayProduct
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.features.Feature
import com.macedonga.visor.home.LastSeen
import com.macedonga.visor.ui.VisorIcons

/** A tile's icon: the setting's own where it has one, else its topic's. */
fun tileIcon(id: String): ImageVector = when (id) {
    "g:sg_do_not_disturb" -> VisorIcons.Moon
    "g:wakeword_enabled", "v:audio_input" -> VisorIcons.Voice
    "v:notifications" -> VisorIcons.Bell
    "g:battery_saver_mode_enabled" -> VisorIcons.Battery
    "g:wear_detection_enabled" -> VisorIcons.Glasses
    "g:camera_use_enabled", "v:always_photo" -> VisorIcons.Camera
    "g:sg_headphone_mode_enabled", "g:spatial_media_enabled" -> VisorIcons.Speaker
    else -> when (val p = pinOf(id)) {
        is GlassesPin -> Topic.of(p.key)?.icon
        is FeaturePin -> Feature.byId(p.id)?.icon
        else -> null
    } ?: VisorIcons.Settings
}

/** The selected pair's model: as read now, else as it last said. */
@Composable
internal fun rememberProduct(settings: GlassesSettings, lastSeen: LastSeen): Int? {
    val state by settings.state.collectAsStateWithLifecycle()
    val seen by lastSeen.product.collectAsStateWithLifecycle()
    return state.product ?: seen
}

/** Whether [product] has anything on this topic: the band is the Display's, and hearing is nothing but features. */
fun Topic.shownOn(product: Int?): Boolean = when (this) {
    Topic.BAND -> isDisplayProduct(product)
    Topic.HEARING -> Feature.entries.any { it.topic == Topic.HEARING && it.offeredOn(product) }
    else -> true
}
