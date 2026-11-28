package com.nexadev.studio.ai

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Minimal OpenAI-compatible transport used by configured providers and local gateways. */
class AiProviderClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 60_000,
) {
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
        try {
            if (body != null) connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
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
        }
    }

    private companion object { const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024 }
}
