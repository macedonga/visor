package com.macedonga.visor.shared

/**
 * Settings of what an Android phone carries to the glasses itself: its texts, its notifications by app, its contacts,
 * its calls without the phone near. With an iPhone the glasses ask iOS, and these rows have nothing to set.
 */
val ANDROID_CARRIED = setOf(
    "mirrored_notification_app_settings",
    "enable_sms_mms_relay", "default_sms_app_package_name", "has_unmigrated_threads", "carrier_config_max_width_height_message_size",
    "comms_phone_number", "companion_phone_numbers", "enable_phone_to_wearable_contacts_sync",
    "enable_untethered_relay", "telecom_enable_untethered_relay", "companion_untethered_relay_status",
    "wearable_untethered_relay_status", "telecom_wearable_untethered_relay_status", "telecom_wearable_e2ee_pk_uuid",
)
