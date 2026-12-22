package com.macedonga.visor.core.assistant.mcp

import com.macedonga.visor.core.assistant.JSONObject

/** A tool a server offers. */
data class McpTool(
    val name: String,
    val title: String,
    val description: String,
    val schema: JSONObject,
    // It only reads: what it did is not worth showing under the answer.
    val readOnly: Boolean,
)

/** What a tool gave back, as text for the model. */
data class ToolResult(val text: String, val isError: Boolean)

/** A tool as the model sees it, under a name unique across servers. */
data class ExposedTool(val name: String, val server: McpServer, val tool: McpTool)

/** The tools for one answer, and what the model should know about them. */
class Toolbox(val tools: List<ExposedTool>, val prompt: String) {
    fun find(name: String): ExposedTool? = tools.firstOrNull { it.name == name }
}

/** Something the assistant did through a tool, for the diary. [kind] and [subject] name Visor's own tools for the app to word; empty for a server's. */
data class ToolAction(val server: String, val what: String, val ok: Boolean, val kind: String = "", val subject: String = "")

/** What the model writes as an argument's value to hand a tool the glasses' photo: as base64, or as a data URL. */
const val PHOTO_BASE64 = "visor:photo"
const val PHOTO_DATA_URL = "visor:photo-url"

/** The servers' tools, for the model: an MCP hub on Android. */
interface ToolServers {
    /** The tools for an answer; a server that cannot be reached is left out. */
    suspend fun toolbox(): Toolbox

    /** Runs [t] with [photo] in place of its placeholders. A failure comes back as text the model can say. */
    suspend fun call(t: ExposedTool, arguments: JSONObject, photo: ByteArray? = null): Pair<ToolResult, ToolAction?>
}
