package com.macedonga.visor.core.assistant

import kotlinx.coroutines.flow.StateFlow

/** Readiness of an on-device model such as Android's AICore (Gemini Nano). */
sealed interface LocalModelStatus {
    /** This phone does not support the on-device model. */
    data object Unsupported : LocalModelStatus

    /** Querying the on-device service for availability. */
    data object Checking : LocalModelStatus

    /** Downloaded and ready to answer on this phone. */
    data class Ready(val modelName: String) : LocalModelStatus

    /** Supported on this phone, waiting to be downloaded once. */
    data object Downloadable : LocalModelStatus

    /** Downloading the model weights onto this phone. */
    data class Downloading(val bytesDownloaded: Long, val totalBytes: Long? = null) : LocalModelStatus

    /** Supported on this phone, but currently unable to run or download (disk space, system update, etc.). */
    data class Unavailable(val reason: String) : LocalModelStatus

    /** True only when this phone supports the on-device model. */
    val supported: Boolean get() = this !is Unsupported && this !is Checking
}

/** A tool declaration passed to an on-device model. */
data class LocalTool(val name: String, val description: String, val schema: JSONObject)

/** Result of running a tool for an on-device model, with an optional glasses photo from [Brain]. */
class LocalToolOutcome(val text: String, val isError: Boolean, val photo: ByteArray? = null)

/** An on-device model engine behind [Provider.AICORE]. */
interface LocalModel {
    val status: StateFlow<LocalModelStatus>

    /** Checks availability on this phone and updates [status]. */
    suspend fun refresh(): LocalModelStatus

    /** Downloads the model onto this phone, streaming progress on [status]. */
    suspend fun download()

    /** Answers one turn (with optional tool loop) on the device. */
    suspend fun generate(
        system: String,
        past: List<Exchange>,
        question: String,
        image: ByteArray?,
        maxTokens: Int,
        tools: List<LocalTool> = emptyList(),
        noToolsNote: String = "",
        runTool: (suspend (name: String, args: JSONObject) -> LocalToolOutcome)? = null,
    ): String

    fun close() {}
}
