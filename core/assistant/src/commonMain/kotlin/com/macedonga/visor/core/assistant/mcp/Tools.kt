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

/** What a tool gave back: text for the model, and its [pictures]. */
class ToolResult(val text: String, val isError: Boolean, val pictures: List<ByteArray> = emptyList())

/** A tool as the model sees it, under a name unique across servers. */
data class ExposedTool(val name: String, val server: McpServer, val tool: McpTool)

/** The tools for one answer, and what the model should know about them. */
class Toolbox(val tools: List<ExposedTool>, val prompt: String) {
    fun find(name: String): ExposedTool? = tools.firstOrNull { it.name == name }
}

/**
 * Something the assistant did through a tool, for the diary. [kind] and [subject] name Visor's own tools for the app
 * to word; empty for a server's. [cut]: it was started and never said how it went.
 */
data class ToolAction(
    val server: String, val what: String, val ok: Boolean, val kind: String = "", val subject: String = "", val cut: Boolean = false,
)

// Tools that look things up rather than act: not listed under the answer.
private val LOOKUP = Regex("^(?i:get|list|search|find|read|fetch|query|lookup|describe|show)(?=[_.\\-A-Z]|$)")

/** This tool run with [arguments], for the diary; null when it only looks something up. */
internal fun ExposedTool.action(arguments: JSONObject, ok: Boolean, cut: Boolean = false): ToolAction? =
    if (tool.readOnly || LOOKUP.containsMatchIn(tool.name)) null else ToolAction(server.name, describe(tool, arguments), ok, cut = cut)

/** "Turn on · Kitchen light": the tool's title, or its name made readable, and what it was given. */
private fun describe(t: McpTool, arguments: JSONObject): String {
    val title = t.title.ifEmpty {
        t.name
            .replace(Regex("([a-z0-9])([A-Z])"), "$1 $2").replace('_', ' ').replace('-', ' ').trim()
            .lowercase().replaceFirstChar { it.uppercase() }
    }
    val words = arguments.keys().asSequence()
        .mapNotNull { k -> arguments.opt(k)?.takeIf { it is String || it is Number || it is Boolean }?.toString()?.take(40) }
        .filter { it.isNotBlank() }
        .take(3).joinToString(", ")
    return if (words.isEmpty()) title else "$title · $words"
}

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
