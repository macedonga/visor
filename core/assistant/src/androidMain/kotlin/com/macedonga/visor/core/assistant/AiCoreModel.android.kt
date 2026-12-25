@file:OptIn(ExperimentalGenAiApi::class)

package com.macedonga.visor.core.assistant

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.ExperimentalGenAiApi
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.FunctionArgValue
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Candidate
import com.google.mlkit.genai.prompt.Content
import com.google.mlkit.genai.prompt.Feature
import com.google.mlkit.genai.prompt.FunctionCallPart
import com.google.mlkit.genai.prompt.FunctionResponsePart
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.GenerateContentResponse
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.ImagePart
import com.google.mlkit.genai.prompt.SystemInstruction
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.schema.tools.FunctionDeclaration
import com.google.mlkit.genai.schema.tools.FunctionSchema
import com.google.mlkit.genai.schema.tools.FunctionType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** On-device Gemini Nano backed by Android's AICore via ML Kit's GenAI Prompt API. */
class AndroidAiCoreModel(context: Context) : LocalModel {

    private val appContext = context.applicationContext
    private val clientLock = Any()
    private var model: GenerativeModel? = null
    // AICore handles one inference at a time; serialize diary summaries and voice turns.
    private val inferMutex = Mutex()
    // Downloads survive leaving the settings screen.
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null

    private class Capabilities(val systemPrompt: Boolean, val functionCalling: Boolean, val tokenLimit: Int)

    @Volatile
    private var capabilities: Capabilities? = null

    private val _status = MutableStateFlow<LocalModelStatus>(LocalModelStatus.Checking)
    override val status: StateFlow<LocalModelStatus> = _status.asStateFlow()

    private fun client(): GenerativeModel = synchronized(clientLock) {
        model ?: Generation.getClient().also { model = it }
    }

    private fun isAiCoreInstalled(): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.packageManager.getPackageInfo(AICORE_PACKAGE, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            appContext.packageManager.getPackageInfo(AICORE_PACKAGE, 0)
        }
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: Exception) {
        // Fall through to ML Kit's own status check if PackageManager refuses the query.
        true
    }

    override suspend fun refresh(): LocalModelStatus = withContext(Dispatchers.IO) {
        if (offline || !isAiCoreInstalled()) {
            capabilities = null
            return@withContext LocalModelStatus.Unsupported.also { _status.value = it }
        }
        if (synchronized(clientLock) { downloadJob?.isActive == true }) return@withContext _status.value
        if (_status.value !is LocalModelStatus.Ready && _status.value !is LocalModelStatus.Downloadable) {
            _status.value = LocalModelStatus.Checking
        }
        checkAvailability()
    }

    private suspend fun checkAvailability(): LocalModelStatus {
        val next = try {
            val m = client()
            when (m.checkStatus()) {
                FeatureStatus.AVAILABLE -> {
                    val name = runCatching { m.getBaseModelName().trim() }.getOrNull().orEmpty().ifEmpty { DEFAULT_NAME }
                    LocalModelStatus.Ready(name)
                }
                FeatureStatus.DOWNLOADABLE -> LocalModelStatus.Downloadable
                FeatureStatus.DOWNLOADING -> (_status.value as? LocalModelStatus.Downloading) ?: LocalModelStatus.Downloading(0L)
                FeatureStatus.UNAVAILABLE -> LocalModelStatus.Unsupported
                else -> LocalModelStatus.Unsupported
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GenAiException) {
            if (e.isUnsupported) LocalModelStatus.Unsupported else LocalModelStatus.Unavailable(friendlyError(e))
        } catch (_: Exception) {
            LocalModelStatus.Unsupported
        }
        if (next !is LocalModelStatus.Ready) capabilities = null
        _status.value = next
        return next
    }

    override suspend fun download() {
        if (offline) return
        if (!isAiCoreInstalled()) {
            _status.value = LocalModelStatus.Unsupported
            return
        }
        val job = synchronized(clientLock) {
            downloadJob?.takeIf { it.isActive } ?: downloadScope.launch { runDownload() }.also { downloadJob = it }
        }
        job.join()
    }

    private suspend fun runDownload() {
        try {
            var total: Long? = null
            var failed = false
            _status.value = LocalModelStatus.Downloading(0L, null)
            client().download().collect { event ->
                when (event) {
                    is DownloadStatus.DownloadStarted -> {
                        total = event.bytesToDownload.takeIf { it > 0L }
                        _status.value = LocalModelStatus.Downloading(0L, total)
                    }
                    is DownloadStatus.DownloadProgress -> {
                        _status.value = LocalModelStatus.Downloading(event.totalBytesDownloaded.coerceAtLeast(0L), total)
                    }
                    is DownloadStatus.DownloadCompleted -> Unit
                    is DownloadStatus.DownloadFailed -> {
                        failed = true
                        _status.value = if (event.e.isUnsupported) LocalModelStatus.Unsupported
                        else LocalModelStatus.Unavailable(friendlyError(event.e))
                    }
                }
            }
            if (!failed) {
                capabilities = null
                checkAvailability()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GenAiException) {
            _status.value = if (e.isUnsupported) LocalModelStatus.Unsupported
            else LocalModelStatus.Unavailable(friendlyError(e))
        } catch (e: Exception) {
            _status.value = LocalModelStatus.Unavailable(e.message?.takeIf { it.isNotBlank() } ?: "Download failed.")
        }
    }

    override suspend fun generate(
        system: String,
        past: List<Exchange>,
        question: String,
        image: ByteArray?,
        maxTokens: Int,
        tools: List<LocalTool>,
        noToolsNote: String,
        runTool: (suspend (name: String, args: JSONObject) -> LocalToolOutcome)?,
    ): String = withContext(Dispatchers.IO) {
        checkOnline()
        if (!isAiCoreInstalled()) {
            _status.value = LocalModelStatus.Unsupported
            error("AICore is not available on this phone.")
        }
        inferMutex.withLock {
            val m = client()
            val state = try {
                m.checkStatus()
            } catch (e: CancellationException) {
                throw e
            } catch (e: GenAiException) {
                if (e.isUnsupported) _status.value = LocalModelStatus.Unsupported
                throw mappedError(e)
            }
            when (state) {
                FeatureStatus.AVAILABLE -> {
                    if (_status.value !is LocalModelStatus.Ready) {
                        val name = runCatching { m.getBaseModelName().trim() }.getOrNull().orEmpty().ifEmpty { DEFAULT_NAME }
                        _status.value = LocalModelStatus.Ready(name)
                    }
                }
                FeatureStatus.DOWNLOADABLE -> {
                    _status.value = LocalModelStatus.Downloadable
                    error("Gemini Nano is not downloaded yet. Download it in Meta AI settings.")
                }
                FeatureStatus.DOWNLOADING -> {
                    if (_status.value !is LocalModelStatus.Downloading) _status.value = LocalModelStatus.Downloading(0L)
                    error("Gemini Nano is still downloading.")
                }
                else -> {
                    _status.value = LocalModelStatus.Unsupported
                    error("AICore is not available on this phone.")
                }
            }
            val caps = capabilities ?: probeCapabilities(m).also { capabilities = it }
            val useTools = caps.functionCalling && tools.isNotEmpty() && runTool != null
            val declarations = if (useTools) tools.map(::toFunctionDeclaration) else emptyList()
            val effectiveSystem = if (!useTools && noToolsNote.isNotBlank()) "$system $noToolsNote".trim() else system
            runConversation(m, caps, effectiveSystem, past, question, image, maxTokens, declarations, noToolsNote, runTool)
        }
    }

    private suspend fun probeCapabilities(m: GenerativeModel): Capabilities {
        val features = runCatching { m.getAvailableFeatures() }.getOrDefault(emptyList())
        val systemPrompt = Feature.SYSTEM_PROMPT in features
        val functionCalling = Feature.FUNCTION_CALLING in features
        val tokenLimit = runCatching { m.getTokenLimit() }.getOrDefault(0)
        return Capabilities(systemPrompt, functionCalling, tokenLimit)
    }

    private suspend fun runConversation(
        m: GenerativeModel,
        caps: Capabilities,
        system: String,
        past: List<Exchange>,
        question: String,
        image: ByteArray?,
        maxTokens: Int,
        declarations: List<FunctionDeclaration>,
        noToolsNote: String,
        runTool: (suspend (name: String, args: JSONObject) -> LocalToolOutcome)?,
    ): String {
        val bitmaps = ArrayList<Bitmap>()
        try {
            val questionBitmap = image?.let(::decodeBitmap)?.also(bitmaps::add)
            var trimmedPast = past
            var activeTools = declarations
            var activeSystem = system
            var toolsRan = false
            val extraTurns = ArrayList<Content>()
            var said = ""

            fun requestNow(): GenerateContentRequest {
                val contents = buildContents(
                    history = trimmedPast,
                    systemText = activeSystem,
                    inlineSystem = !caps.systemPrompt,
                    question = question,
                    questionBitmap = questionBitmap,
                    extraTurns = extraTurns,
                )
                return GenerateContentRequest.Builder(contents).apply {
                    if (caps.systemPrompt && activeSystem.isNotBlank()) {
                        systemInstruction = SystemInstruction(activeSystem)
                    }
                    maxOutputTokens = maxTokens
                    enableThinking = false
                    if (activeTools.isNotEmpty()) setTools(activeTools)
                }.build()
            }

            suspend fun nextResponse(): GenerateContentResponse {
                while (true) {
                    try {
                        return m.generateContent(requestNow())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: GenAiException) {
                        if (e.isTooLarge && trimmedPast.isNotEmpty()) {
                            trimmedPast = trimmedPast.drop(1)
                            continue
                        }
                        // Drop tools and retry only if no tool has run yet and the device rejected tool schemas or size.
                        val dropTools = !toolsRan && activeTools.isNotEmpty() &&
                            (e.errorCode == GenAiException.ErrorCode.NOT_SUPPORTED || e.isTooLarge)
                        if (dropTools) {
                            activeTools = emptyList()
                            if (noToolsNote.isNotBlank()) activeSystem = "$activeSystem $noToolsNote".trim()
                            continue
                        }
                        if (e.errorCode == GenAiException.ErrorCode.NOT_AVAILABLE ||
                            e.errorCode == GenAiException.ErrorCode.FEATURE_NOT_FOUND ||
                            e.errorCode == GenAiException.ErrorCode.AICORE_INCOMPATIBLE
                        ) {
                            _status.value = LocalModelStatus.Unsupported
                        }
                        throw mappedError(e)
                    }
                }
            }

            repeat(MAX_TOOL_ROUNDS) {
                // Drop oldest history while input exceeds Gemini Nano's context window.
                while (caps.tokenLimit > 0 && trimmedPast.isNotEmpty()) {
                    val tokens = try {
                        m.countTokens(requestNow()).totalTokens
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: GenAiException) {
                        if (e.isTooLarge) {
                            trimmedPast = trimmedPast.drop(1)
                            continue
                        }
                        break
                    } catch (_: Exception) {
                        break
                    }
                    if (tokens <= caps.tokenLimit) break
                    trimmedPast = trimmedPast.drop(1)
                }

                val response = nextResponse()
                val candidate = response.candidates.firstOrNull() ?: error("the model gave no answer")
                val text = candidate.text.orEmpty()
                if (text.isNotBlank()) said = text
                val calls = candidate.functionCalls.orEmpty()
                check(said.isNotBlank() || calls.isNotEmpty() || candidate.finishReason != Candidate.FinishReason.MAX_TOKENS) {
                    "the model used its whole answer thinking"
                }
                if (calls.isEmpty() || runTool == null) return said
                check(activeTools.isNotEmpty()) { "the model requested a tool after tools were disabled" }
                toolsRan = true

                extraTurns += Content.Builder().role(Content.Role.MODEL).apply {
                    if (text.isNotBlank()) addPart(TextPart(text))
                    calls.forEach { addPart(FunctionCallPart.create(it)) }
                }.build()

                val userTurn = Content.Builder().role(Content.Role.USER)
                var photo: ByteArray? = null
                for (call in calls) {
                    val out = runTool(call.name, toJsonObject(call.arguments))
                    val payload = mapOf<String, Any>((if (out.isError) "error" else "result") to out.text)
                    val id = call.id?.takeIf { it.isNotEmpty() }
                    val part = if (id != null) FunctionResponsePart.create(id, call.name, payload)
                    else FunctionResponsePart.create(call.name, payload)
                    userTurn.addPart(part)
                    if (out.photo != null) photo = out.photo
                }
                photo?.let(::decodeBitmap)?.let { bmp ->
                    bitmaps += bmp
                    userTurn.addPart(ImagePart(bmp))
                }
                extraTurns += userTurn.build()
            }
            return said
        } finally {
            bitmaps.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    override fun close() {
        capabilities = null
        val (job, m) = synchronized(clientLock) {
            downloadJob.also { downloadJob = null } to model.also { model = null }
        }
        job?.cancel()
        runCatching { m?.close() }
    }

    private companion object {
        const val AICORE_PACKAGE = "com.google.android.aicore"
        const val DEFAULT_NAME = "Gemini Nano"
        const val MAX_TOOL_ROUNDS = 6

        val GenAiException.isUnsupported: Boolean
            get() = errorCode == GenAiException.ErrorCode.NOT_AVAILABLE ||
                errorCode == GenAiException.ErrorCode.FEATURE_NOT_FOUND ||
                errorCode == GenAiException.ErrorCode.AICORE_INCOMPATIBLE ||
                errorCode == GenAiException.ErrorCode.NOT_SUPPORTED

        val GenAiException.isTooLarge: Boolean
            get() = errorCode == GenAiException.ErrorCode.REQUEST_TOO_LARGE ||
                errorCode == GenAiException.ErrorCode.MAX_TURNS_EXCEEDED

        fun decodeBitmap(bytes: ByteArray): Bitmap? =
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()

        fun buildContents(
            history: List<Exchange>,
            systemText: String,
            inlineSystem: Boolean,
            question: String,
            questionBitmap: Bitmap?,
            extraTurns: List<Content>,
        ): List<Content> = buildList {
            var prefix = if (inlineSystem && systemText.isNotBlank()) "Instructions: $systemText\n\n" else ""
            for (e in history) {
                val asked = prefix + e.asked()
                prefix = ""
                add(Content.Builder().role(Content.Role.USER).addPart(TextPart(asked)).build())
                add(Content.Builder().role(Content.Role.MODEL).addPart(TextPart(e.told())).build())
            }
            val current = Content.Builder().role(Content.Role.USER)
            if (questionBitmap != null) current.addPart(ImagePart(questionBitmap))
            current.addPart(TextPart(prefix + question))
            add(current.build())
            addAll(extraTurns)
        }

        fun toFunctionDeclaration(tool: LocalTool): FunctionDeclaration = FunctionDeclaration(
            name = tool.name,
            description = tool.description,
            parameters = toFunctionSchema(tool.schema, top = true),
        )

        fun toFunctionSchema(schema: JSONObject, top: Boolean): FunctionSchema? {
            var nullable: Boolean? = if (schema.has("nullable") && !schema.isNull("nullable")) schema.optBoolean("nullable") else null
            val rawType = when (val t = schema.opt("type")) {
                is JSONArray -> {
                    val kinds = (0 until t.length()).map { t.optString(it) }
                    if ("null" in kinds) nullable = true
                    kinds.firstOrNull { it != "null" }.orEmpty()
                }
                is String -> t
                null -> ""
                else -> ""
            }
            val properties = schema.optJSONObject("properties")?.let { p ->
                buildMap {
                    for (name in p.keys()) {
                        p.optJSONObject(name)?.let { toFunctionSchema(it, top = false) }?.let { put(name, it) }
                    }
                }
            }?.takeIf { it.isNotEmpty() }
            if (top && properties == null) return null

            val items = schema.optJSONObject("items")?.let { toFunctionSchema(it, top = false) }
            val anyOf = schema.optJSONArray("anyOf")?.let { a ->
                a.objects().mapNotNull { toFunctionSchema(it, top = false) }
            }?.takeIf { it.isNotEmpty() }
            val enumValues = when {
                schema.has("const") && !schema.isNull("const") -> listOf(schema.get("const").toString())
                else -> schema.optJSONArray("enum")?.let { a ->
                    (0 until a.length()).mapNotNull { i ->
                        val v = a.opt(i)
                        if (v == null || v == org.json.JSONObject.NULL) null else v.toString()
                    }
                }?.takeIf { it.isNotEmpty() }
            }
            val required = schema.optJSONArray("required")?.let { r ->
                (0 until r.length()).map { r.optString(it) }.filter { properties?.containsKey(it) == true }
            }?.takeIf { it.isNotEmpty() }
            val type = when (rawType.lowercase()) {
                "string" -> FunctionType.STRING
                "number" -> FunctionType.NUMBER
                "integer" -> FunctionType.INTEGER
                "boolean" -> FunctionType.BOOLEAN
                "array" -> FunctionType.ARRAY
                "object" -> FunctionType.OBJECT
                "null" -> FunctionType.NULL
                else -> when {
                    properties != null -> FunctionType.OBJECT
                    items != null -> FunctionType.ARRAY
                    else -> FunctionType.UNSPECIFIED
                }
            }
            return FunctionSchema(
                type = type,
                description = schema.optString("description").takeIf { it.isNotEmpty() },
                properties = properties,
                required = required,
                enum = enumValues,
                format = schema.optString("format").takeIf { it.isNotEmpty() },
                nullable = nullable,
                items = items,
                minItems = (schema.opt("minItems") as? Number)?.toLong(),
                maxItems = (schema.opt("maxItems") as? Number)?.toLong(),
                minimum = (schema.opt("minimum") as? Number)?.toDouble(),
                maximum = (schema.opt("maximum") as? Number)?.toDouble(),
                minLength = (schema.opt("minLength") as? Number)?.toLong(),
                maxLength = (schema.opt("maxLength") as? Number)?.toLong(),
                pattern = schema.optString("pattern").takeIf { it.isNotEmpty() },
                anyOf = anyOf,
                title = schema.optString("title").takeIf { it.isNotEmpty() },
                minProperties = (schema.opt("minProperties") as? Number)?.toLong(),
                maxProperties = (schema.opt("maxProperties") as? Number)?.toLong(),
            )
        }

        fun toJsonObject(args: Map<String, FunctionArgValue>): JSONObject = JSONObject().apply {
            for ((k, v) in args) put(k, toJsonValue(v))
        }

        fun toJsonValue(v: FunctionArgValue): Any = when (v) {
            is FunctionArgValue.BoolValue -> v.value
            is FunctionArgValue.DoubleValue -> v.value
            is FunctionArgValue.IntValue -> v.value
            is FunctionArgValue.LongValue -> v.value
            is FunctionArgValue.StringValue -> v.value
            is FunctionArgValue.ListValue -> JSONArray().apply { v.values.forEach { put(toJsonValue(it)) } }
            is FunctionArgValue.MapValue -> toJsonObject(v.map)
        }

        fun mappedError(e: GenAiException): Exception =
            if (e.errorCode == GenAiException.ErrorCode.CANCELLED) CancellationException("AICore request cancelled", e)
            else IllegalStateException(friendlyError(e), e)

        fun friendlyError(e: GenAiException): String = when (e.errorCode) {
            GenAiException.ErrorCode.NOT_AVAILABLE,
            GenAiException.ErrorCode.FEATURE_NOT_FOUND,
            GenAiException.ErrorCode.AICORE_INCOMPATIBLE -> "AICore is not available on this phone."
            GenAiException.ErrorCode.NOT_SUPPORTED -> "This request is not supported by Gemini Nano on this phone."
            GenAiException.ErrorCode.BUSY -> "Gemini Nano is busy right now. Try again in a moment."
            GenAiException.ErrorCode.REQUEST_TOO_LARGE,
            GenAiException.ErrorCode.MAX_TURNS_EXCEEDED -> "This question is too long for Gemini Nano."
            GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED -> "Gemini Nano's battery quota for Visor is reached. Try again later."
            GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED -> "Android blocked on-device AI in the background. Open Visor and try again."
            GenAiException.ErrorCode.NOT_ENOUGH_DISK_SPACE -> "Not enough free storage to download Gemini Nano."
            GenAiException.ErrorCode.NEEDS_SYSTEM_UPDATE -> "Update AICore or Android in system settings to use Gemini Nano."
            GenAiException.ErrorCode.INVALID_INPUT_IMAGE -> "Gemini Nano could not read the image."
            else -> e.message?.takeIf { it.isNotBlank() } ?: "Gemini Nano failed (${e.errorCode})."
        }
    }
}
