package com.macedonga.visor.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.settings.SettingsBook
import com.macedonga.visor.core.settings.SettingsState
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.VisorIcons
import org.jetbrains.compose.resources.StringResource

/** The curated settings, by what they are about, in the sections a topic page shows. */
enum class Topic(val title: StringResource, val icon: ImageVector, val sections: List<Pair<StringResource?, List<String>>> = emptyList()) {
    META_AI(
        Res.string.topic_meta_ai, VisorIcons.Voice,
        listOf(
            null to listOf(
                "assistant_enabled", "wakeword_enabled", "wakeword_sound_enabled", "assistant_follow_up_enabled",
                "natural_invocation_enabled", "live_ai_enabled", "detailed_responses_live_ai_enabled", "live_ai_voice_only",
                "blv_scene_reader_enabled",
            ),
        ),
    ),
    LANGUAGE(Res.string.topic_language, VisorIcons.Globe, listOf(null to listOf("tts_speak_speed"))),
    NOTIFICATIONS(
        Res.string.topic_notifications, VisorIcons.Bell,
        listOf(
            Res.string.section_on_glasses to listOf("sg_do_not_disturb", "attention_deferral_user_enabled", "notification_led_brightness", "smart_reply_enabled"),
            Res.string.section_calls to listOf("user_setup_ica_toggle_enabled", "enable_calling_with_meta_ai", "mute_announcements_default_duration"),
            Res.string.section_calendar to listOf("enable_calendar_event_alert", "enable_calendar_event_alert_announce_details"),
        ),
    ),
    CONTROLS(
        Res.string.topic_controls, VisorIcons.Touch,
        listOf(
            Res.string.section_capture_button to listOf(
                "capture_button_short_long_press", "capture_mode", "assignable_action_button_short_press_mapping", "assignable_action_button_long_press_mapping",
                "action_button_assistant_custom_prompt", "action_button_assistant_custom_prompt_long_press",
            ),
            Res.string.section_touchpad to listOf(
                "captouch_enabled", "tap_and_hold_mapping", "tap_and_hold_assistant_custom_prompt", "quick_actions", "sg_captouch_invert_swipe_direction_horizontal",
                "sg_captouch_invert_swipe_direction_vertical", "wake_handedness", "spotify_tap_enabled",
            ),
        ),
    ),
    // The Display's: the band itself, then what the glasses do with it.
    BAND(Res.string.topic_band, VisorIcons.Pulse, listOf(Res.string.section_on_glasses to listOf("sg_emg_display_off"))),
    // Spatial audio is the feature row: the setting does nothing while Meta's switch is off.
    SOUND(
        Res.string.topic_sound, VisorIcons.Speaker,
        listOf(Res.string.section_on_glasses to listOf("notification_volume", "avc_enabled", "mono_audio_enabled", "sg_headphone_mode_enabled")),
    ),
    // Conversation focus, hearing correction and group conversations, all the glasses' hearing app.
    HEARING(Res.string.topic_hearing, VisorIcons.Ear),
    WEAR(
        Res.string.topic_wear, VisorIcons.Battery,
        listOf(null to listOf("battery_saver_mode_enabled", "wear_detection_enabled", "auto_play_pause_on_don_doff", "water_eject_enabled")),
    ),
    CAMERA(
        Res.string.topic_camera, VisorIcons.Camera,
        listOf(
            Res.string.section_video to listOf(
                "resolution_and_framerate", "eis_mode", "video_duration_ms", "capture_aspect_ratio", "motion_blur_reduction_enabled",
            ),
            Res.string.section_picture to listOf(
                "quick_clips_photo_capture_enabled", "media_auto_leveling_enabled", "media_occlusion_removal_enabled", "occlusion_detection_enabled", "capture_auto_review",
            ),
            Res.string.section_audio to listOf("audio_playback_during_capture_enabled", "music_concurrency_enabled", "audio_noise_reduction_enabled"),
        ),
    ),
    PHOTOS(Res.string.topic_photos, VisorIcons.Gallery),
    LIVE(Res.string.topic_live, VisorIcons.Live),
    PRIVACY(
        Res.string.topic_privacy, VisorIcons.Shield,
        listOf(
            Res.string.section_location to listOf("location_global_enabled", "location_chatbot_enabled"),
            Res.string.section_camera to listOf("passive_visual_capture_enabled"),
            Res.string.section_data to listOf(
                "assistant_store_voice_recordings", "assistant_store_voice_transcripts", "cloud_media_processing_enabled",
                "media_cloud_enabled", "device_share_additional_data_enabled",
            ),
            Res.string.section_phone to listOf("passive_phone_unlock_enabled", "verified_session_enabled"),
        ),
    ),
    PHONE(Res.string.topic_phone, VisorIcons.Phone),
    ;

    /** The glasses' keys on this topic, in page order. */
    val keys: List<String> = sections.flatMap { it.second }

    companion object {
        /** The main page's cards. */
        val CARDS = listOf(
            listOf(META_AI, LANGUAGE),
            listOf(NOTIFICATIONS, CONTROLS, BAND, SOUND, HEARING, WEAR),
            listOf(CAMERA, PHOTOS, LIVE),
            listOf(PRIVACY, PHONE),
        )

        fun of(key: String): Topic? = entries.firstOrNull { key in it.keys }
    }
}

// Each prompt with the presses that can ask it, and the action of theirs that does.
private val PROMPTS = mapOf(
    "action_button_assistant_custom_prompt" to
        listOf("assignable_action_button_short_press_mapping" to "6", "assignable_action_button_long_press_mapping" to "6"),
    "action_button_assistant_custom_prompt_long_press" to listOf("assignable_action_button_long_press_mapping" to "6"),
    "tap_and_hold_assistant_custom_prompt" to listOf("tap_and_hold_mapping" to "10"),
)

/** Whether [key] has a use as the glasses are set: a prompt is on its topic only while a press is set to ask it (#282). */
fun SettingsState.inUse(key: String, settings: SettingsBook): Boolean =
    PROMPTS[key]?.any { (press, asks) -> valueOf(press, settings.catalogue[press])?.trim() == asks } ?: true

/** Groups the firmware keeps for glasses with a display; they matter only to a model that has one. */
val DISPLAY_GROUPS = setOf("Display", "Neural band gestures")

/** The selected pair's model: as read now, else as it last said. */
@Composable
fun rememberProduct(deck: SettingsDeck): Int? {
    val state by deck.settings.state.collectAsStateWithLifecycle()
    val seen by deck.seen.product.collectAsStateWithLifecycle()
    return state.product ?: seen
}
