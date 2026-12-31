package com.macedonga.visor

import kotlinx.serialization.Serializable

/** A place in the app. Android's back stack keeps them as its navigation keys; an iPhone keeps a list of them. */
expect interface PlaceKey

@Serializable
data object HomeKey : PlaceKey

@Serializable
data object DeviceKey : PlaceKey

/** The setup: from the welcome on the first run, otherwise straight to what is left to do. */
@Serializable
data class OnboardingKey(val welcome: Boolean = false, val login: Boolean = false, val address: String? = null) : PlaceKey

@Serializable
data object LoginKey : PlaceKey

@Serializable
data object EventLogKey : PlaceKey

@Serializable
data object MediaKey : PlaceKey

@Serializable
data object SettingsKey : PlaceKey

@Serializable
data class SettingsGroupKey(val group: String) : PlaceKey

@Serializable
data object MetaAiKey : PlaceKey

@Serializable
data object LiveKey : PlaceKey

@Serializable
data object MirrorKey : PlaceKey

@Serializable
data object FlagsKey : PlaceKey

@Serializable
data object ConversationFocusKey : PlaceKey

@Serializable
data object HearingCorrectionKey : PlaceKey

@Serializable
data object HearingTestKey : PlaceKey

@Serializable
data object WakeWordKey : PlaceKey

@Serializable
data object LiveSettingsKey : PlaceKey

@Serializable
data object LanguageKey : PlaceKey

@Serializable
data object AssistantSettingsKey : PlaceKey

@Serializable
data object MemoriesKey : PlaceKey

/** The programs and agents that reach the glasses over the local network, where they have a page of their own. */
@Serializable
data object ProgramsKey : PlaceKey

@Serializable
data object IntegrationsKey : PlaceKey

@Serializable
data class IntegrationKey(val id: String) : PlaceKey

@Serializable
data object AgentsKey : PlaceKey

/** The models that answer on the phone itself. */
@Serializable
data object OnPhoneKey : PlaceKey

/** One agent by its id; [MUSE_AGENT] is the wearer's Muse. */
@Serializable
data class AgentKey(val id: String) : PlaceKey

const val MUSE_AGENT = "muse"

@Serializable
data class LiveSessionKey(val conversation: String) : PlaceKey

@Serializable
data class TopicKey(val name: String) : PlaceKey

@Serializable
data object GlassesKey : PlaceKey

@Serializable
data object AdvancedKey : PlaceKey

@Serializable
data object AppsKey : PlaceKey

@Serializable
data class BackupKey(val onboarding: Boolean = false) : PlaceKey

@Serializable
data object AboutKey : PlaceKey

@Serializable
data object PhoneAccessKey : PlaceKey

@Serializable
data object ComputersKey : PlaceKey

@Serializable
data object NotifyAppsKey : PlaceKey

@Serializable
data object PrompterKey : PlaceKey

@Serializable
data object GesturesKey : PlaceKey

@Serializable
data object CaptionsKey : PlaceKey

@Serializable
data object RequestLogKey : PlaceKey

@Serializable
data object WifiNetworksKey : PlaceKey

@Serializable
data object AccountsKey : PlaceKey

@Serializable
data object SwitchesKey : PlaceKey
