package com.macedonga.visor.settings

import com.macedonga.visor.AssistantSettingsKey
import com.macedonga.visor.LanguageKey
import com.macedonga.visor.LiveSettingsKey
import com.macedonga.visor.PhoneAccessKey
import com.macedonga.visor.PlaceKey
import com.macedonga.visor.TopicKey

/** Where a topic's row leads. */
fun placeOf(topic: Topic): PlaceKey = when (topic) {
    Topic.META_AI -> AssistantSettingsKey
    Topic.LANGUAGE -> LanguageKey
    Topic.LIVE -> LiveSettingsKey
    Topic.PHONE -> PhoneAccessKey
    else -> TopicKey(topic.name)
}
