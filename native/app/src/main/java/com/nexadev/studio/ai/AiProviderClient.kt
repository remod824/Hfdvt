package com.nexadev.studio.ai

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** Minimal OpenAI-compatible transport used by configured providers and local gateways. */
class AiProviderClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 60_000,
) {
    private val activeConnections = ConcurrentHashMap.newKeySet<HttpURLConnection>()

    /** Interrupts every currently active request; completed requests are never retained. */
    fun cancelCurrentRequest() {
        activeConnections.toList().forEach { connection ->
            runCatching { connection.disconnect() }
        }
    }

    private fun track(connection: HttpURLConnection) {
        activeConnections.add(connection)
    }

    private fun untrack(connection: HttpURLConnection) {
        activeConnections.remove(connection)
    }

    fun discoverModels(baseUrl: String, apiKey: String): Result<List<String>> = runCatching {
        val root = AiProviderVault.normalizeBaseUrl(baseUrl) ?: error("Invalid provider URL")
        val response = request("$root/models", apiKey, "GET")
        val data = JSONObject(response).optJSONArray("data") ?: JSONArray()
        buildList {
            for (i in 0 until data.length()) {
                val id = data.optJSONObject(i)?.optString("id").orEmpty()
                if (id.isNotBlank() && id.length <= 256 && id.none { it.isISOControl() }) add(id)
            }
        }.distinct().sorted()
    }

    fun complete(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: List<Pair<String, String>>,
    ): Result<String> = runCatching {
        require(model.isNotBlank() && model.length <= 256 && model.none { it.isISOControl() })
        require(messages.isNotEmpty() && messages.size <= 100)
        require(messages.sumOf { it.second.length } <= MAX_REQUEST_BODY_BYTES / 2) {
            "Conversation context is too large"
        }
        val root = AiProviderVault.normalizeBaseUrl(baseUrl) ?: error("Invalid provider URL")
        val body = JSONObject().put("model", model).put("messages", JSONArray().also { array ->
            messages.forEach { (role, content) ->
                require(role in setOf("system", "user", "assistant"))
                require(content.length <= 128_000)
                array.put(JSONObject().put("role", role).put("content", content))
            }
        })
        val response = request("$root/chat/completions", apiKey, "POST", body.toString())
        JSONObject(response).optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.optString("content")
            ?.takeIf { it.isNotBlank() } ?: error("Provider returned no message")
    }

    /** One OpenAI-compatible function-calling turn. Tool execution remains in AiCodingAgent. */
    fun completeWithTools(
        baseUrl: String,
        apiKey: String,
        model: String,
        messagesJson: String,
    ): Result<AiCompletion> = runCatching {
        require(model.isNotBlank() && model.length <= 256 && model.none { it.isISOControl() })
        require(messagesJson.length <= MAX_REQUEST_BODY_BYTES / 2) { "Conversation context is too large" }
        val messages = JSONArray(messagesJson)
        require(messages.length() in 1..100)
        val tools = JSONArray()
            .put(tool("read_file", "Read a UTF-8 text file inside the active project.",
                JSONObject().put("path", stringSchema("Project-relative file path")), listOf("path")))
            .put(tool("search_files", "Search text in project files, excluding generated directories.",
                JSONObject().put("query", stringSchema("Text to find")), listOf("query")))
.put(tool("list_project_files", "List a bounded inventory of non-secret files in the active project.",
                JSONObject(), emptyList()))
            .put(tool("search_symbols", "Find source declarations in the active project using a bounded on-demand symbol scan.",
                JSONObject().put("query", stringSchema("Substring to match in symbol names"))
                    .put("max_results", JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 200)), listOf("query")))
            .put(tool("propose_write", "Prepare a file change. The user must approve it before it is applied.",
                JSONObject().put("path", stringSchema("Project-relative target path"))
                    .put("content", stringSchema("Complete proposed UTF-8 file content")), listOf("path", "content")))
            .put(tool("propose_patch", "Prepare a unique exact-text patch. The user must approve it before it is applied.",
                JSONObject().put("path", stringSchema("Project-relative file path"))
                    .put("find", stringSchema("Exact text to replace; include context so it occurs once"))
                    .put("replace", stringSchema("Replacement text")), listOf("path", "find", "replace")))
            .put(tool("propose_move", "Stage a workspace-local UTF-8 text file move. The user must approve it.",
                JSONObject().put("source_path", stringSchema("Existing project-relative source path"))
                    .put("destination_path", stringSchema("New project-relative destination path")),
                listOf("source_path", "destination_path")))
        val body = JSONObject().put("model", model).put("messages", messages)
            .put("tools", tools).put("tool_choice", "auto")
            .put("parallel_tool_calls", true)
        val root = AiProviderVault.normalizeBaseUrl(baseUrl) ?: error("Invalid provider URL")
        val response = request("$root/chat/completions", apiKey, "POST", body.toString())
        val message = JSONObject(response).optJSONArray("choices")
            ?.optJSONObject(0)?.optJSONObject("message") ?: error("Provider returned no completion")
        val callsJson = message.optJSONArray("tool_calls") ?: JSONArray()
        require(callsJson.length() <= MAX_TOOL_CALLS) { "Provider returned too many tool calls" }
        val calls = buildList {
            for (i in 0 until callsJson.length()) {
                val item = callsJson.getJSONObject(i)
                val function = item.getJSONObject("function")
                val id = item.optString("id")
                val name = function.optString("name")
                require(id.isNotBlank() && id.length <= 128 && id.none { it.isISOControl() })
                require(name in ALLOWED_TOOLS)
                val argsText = function.optString("arguments")
                require(argsText.length <= MAX_TOOL_ARGUMENTS)
                add(AiToolCall(id, name, JSONObject(argsText)))
            }
        }
        AiCompletion(message.optString("content").take(MAX_COMPLETION_CHARS), calls)
    }


    /** Server-sent events transport; content deltas are forwarded as they arrive. */
    fun completeWithToolsStreaming(baseUrl: String, apiKey: String, model: String, messagesJson: String, onText: (String) -> Unit): Result<AiCompletion> = runCatching {
        require(model.isNotBlank() && model.length <= 256 && model.none { it.isISOControl() })
        require(messagesJson.length <= MAX_REQUEST_BODY_BYTES / 2) { "Conversation context is too large" }
        val messages = JSONArray(messagesJson)
        require(messages.length() in 1..100)
        val tools = JSONArray()
            .put(tool("read_file", "Read a UTF-8 text file inside the active project.", JSONObject().put("path", stringSchema("Project-relative file path")), listOf("path")))
            .put(tool("search_files", "Search text in project files.", JSONObject().put("query", stringSchema("Text to find")), listOf("query")))
.put(tool("list_project_files", "List a bounded inventory of non-secret project files.", JSONObject(), emptyList()))
            .put(tool("search_symbols", "Find source declarations in the active project using a bounded on-demand symbol scan.", JSONObject().put("query", stringSchema("Substring to match in symbol names")).put("max_results", JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 200)), listOf("query")))
            .put(tool("propose_write", "Prepare a file change for user approval.", JSONObject().put("path", stringSchema("Project-relative target path")).put("content", stringSchema("Complete proposed UTF-8 file content")), listOf("path", "content")))
            .put(tool("propose_patch", "Prepare a unique exact-text patch for user approval.", JSONObject().put("path", stringSchema("Project-relative file path")).put("find", stringSchema("Exact text to replace; include context so it occurs once")).put("replace", stringSchema("Replacement text")), listOf("path", "find", "replace")))
            .put(tool("propose_move", "Stage a workspace-local UTF-8 text file move for user approval.", JSONObject().put("source_path", stringSchema("Existing project-relative source path")).put("destination_path", stringSchema("New project-relative destination path")), listOf("source_path", "destination_path")))
        val body = JSONObject().put("model", model).put("messages", messages).put("tools", tools)
            .put("tool_choice", "auto").put("parallel_tool_calls", true).put("stream", true)
        val root = AiProviderVault.normalizeBaseUrl(baseUrl) ?: error("Invalid provider URL")
        val connection = (URL("$root/chat/completions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; connectTimeout = connectTimeoutMs; readTimeout = readTimeoutMs
            instanceFollowRedirects = false; doOutput = true
            setRequestProperty("Accept", "text/event-stream")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Authorization", "Bearer $apiKey")
        }
        track(connection)
        val output = StringBuilder()
        data class PartialCall(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder())
        val partialCalls = sortedMapOf<Int, PartialCall>()
        var promptTokens: Int? = null
        var completionTokens: Int? = null
        try {
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_REQUEST_BODY_BYTES)
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            if (status !in 200..299) error("AI provider request failed (HTTP $status)")
            connection.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                var consumed = 0
                lines.forEach { line ->
                    consumed += line.length
                    require(consumed <= MAX_RESPONSE_BYTES) { "AI provider response is too large" }
                    if (!line.startsWith("data:")) return@forEach
                    val payload = line.removePrefix("data:").trim()
                    if (payload.isEmpty() || payload == "[DONE]") return@forEach
                    val event = JSONObject(payload)
                    event.optJSONObject("usage")?.let { usage ->
                        usage.optInt("prompt_tokens", -1).takeIf { it >= 0 }?.let { promptTokens = it }
                        usage.optInt("completion_tokens", -1).takeIf { it >= 0 }?.let { completionTokens = it }
                    }
                    val delta = event.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: return@forEach
                    val content = delta.optString("content").takeIf { it.isNotEmpty() }
                    if (content != null) {
                        output.append(content)
                        require(output.length <= MAX_COMPLETION_CHARS)
                        onText(content)
                    }
                    val calls = delta.optJSONArray("tool_calls") ?: return@forEach
                    for (i in 0 until calls.length()) {
                        val item = calls.optJSONObject(i) ?: continue
                        val partial = partialCalls.getOrPut(item.optInt("index", 0)) { PartialCall() }
                        if (item.has("id")) partial.id += item.optString("id")
                        item.optJSONObject("function")?.let { fn ->
                            partial.name += fn.optString("name")
                            partial.args.append(fn.optString("arguments"))
                        }
                        require(partial.args.length <= MAX_TOOL_ARGUMENTS)
                    }
                }
            }
        } finally {
            connection.disconnect()
            untrack(connection)
        }
        require(partialCalls.size <= MAX_TOOL_CALLS)
        val calls = partialCalls.values.map { item ->
            require(item.id.isNotBlank() && item.id.length <= 128 && item.id.none { it.isISOControl() })
            require(item.name in ALLOWED_TOOLS)
            AiToolCall(item.id, item.name, JSONObject(item.args.toString()))
        }
        AiCompletion(output.toString(), calls, promptTokens, completionTokens)
    }

    private fun stringSchema(description: String) =
        JSONObject().put("type", "string").put("description", description)

    private fun tool(name: String, description: String, properties: JSONObject, required: List<String>) =
        JSONObject().put("type", "function").put("function",
            JSONObject().put("name", name).put("description", description)
                .put("parameters", JSONObject().put("type", "object").put("properties", properties)
                    .put("required", JSONArray(required)).put("additionalProperties", false)))

    private fun request(endpoint: String, apiKey: String, method: String, body: String? = null): String {
        require(apiKey.isNotBlank() && apiKey.length <= 8192 && apiKey.none { it.isISOControl() })
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer $apiKey")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        track(connection)
        return try {
            if (body != null) {
                val requestBytes = body.toByteArray(Charsets.UTF_8)
                require(requestBytes.size <= MAX_REQUEST_BODY_BYTES) { "AI provider request is too large" }
                connection.outputStream.use { it.write(requestBytes) }
            }
            val status = connection.responseCode
            if (status !in 200..299) error("AI provider request failed (HTTP $status)")
            val stream = connection.inputStream
            val output = ByteArrayOutputStream()
            stream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= MAX_RESPONSE_BYTES) { "AI provider response is too large" }
                    output.write(buffer, 0, count)
                }
            }
            output.toString(Charsets.UTF_8.name())
        } finally {
            connection.disconnect()
            untrack(connection)
        }
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
        const val MAX_REQUEST_BODY_BYTES = 2 * 1024 * 1024
        const val MAX_COMPLETION_CHARS = 32_000
        const val MAX_TOOL_ARGUMENTS = 1_100_000
        const val MAX_TOOL_CALLS = 10
        val ALLOWED_TOOLS = setOf("read_file", "search_files", "list_project_files", "search_symbols", "propose_write", "propose_patch", "propose_move")
    }
}
