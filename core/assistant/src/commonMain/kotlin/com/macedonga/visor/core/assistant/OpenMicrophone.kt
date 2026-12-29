package com.macedonga.visor.core.assistant

/** What opened the glasses' microphone for the assistant. */
enum class MicrophoneStart { WAKE_WORD, FOLLOW_UP, LIVE_AI, OTHER }

/** The glasses' microphone while it is open for [interaction]. [start] is null until the glasses said it. */
data class OpenMicrophone(val id: String, val interaction: String, val start: MicrophoneStart?)
