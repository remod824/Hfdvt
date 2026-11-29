package com.nexadev.studio.ai

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import kotlin.concurrent.thread
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class AiProviderClientTest {
    @Test fun streamsContentDeltasAsTheyArrive() {
        ServerSocket(0).use { server ->
            server.soTimeout = 15_000
            val worker = thread {
                server.accept().use { socket ->
                    socket.soTimeout = 15_000
                    val input = socket.getInputStream()
                    val headers = ByteArrayOutputStream()
                    var marker = 0
                    while (marker < 4) {
                        val next = input.read()
                        if (next < 0) error("Incomplete HTTP headers")
                        headers.write(next)
                        marker = when {
                            marker == 0 && next == 13 -> 1
                            marker == 1 && next == 10 -> 2
                            marker == 2 && next == 13 -> 3
                            marker == 3 && next == 10 -> 4
                            next == 13 -> 1
                            else -> 0
                        }
                    }
                    val headerText = headers.toString(Charsets.UTF_8.name())
                    val contentLength = Regex("(?im)^Content-Length:\\s*(\\d+)").find(headerText)?.groupValues?.get(1)?.toInt() ?: 0
                    repeat(contentLength) { if (input.read() < 0) error("Incomplete request body") }
                    val body = listOf(
                        """data: {"choices":[{"delta":{"content":"Hel"}}]}""",
                        """data: {"choices":[{"delta":{"content":"lo"}}]}""",
                        """data: {"choices":[],"usage":{"prompt_tokens":12,"completion_tokens":7}}""",
                        "data: [DONE]",
                        "",
                    ).joinToString("\n")
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    val output = socket.getOutputStream()
                    output.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: " + bytes.size + "\r\nConnection: close\r\n\r\n").toByteArray())
                    output.write(bytes)
                    output.flush()
                }
            }
            val chunks = mutableListOf<String>()
            val result = AiProviderClient(readTimeoutMs = 15_000).completeWithToolsStreaming(
                "http://127.0.0.1:" + server.localPort + "/v1",
                "test-key",
                "test-model",
                """[{"role":"user","content":"hello"}]""",
            ) { chunks += it }
            worker.join(20_000)
            assertTrue("SSE test server did not finish", !worker.isAlive)
            assertTrue(result.isSuccess)
            assertEquals("Hello", result.getOrThrow().text)
            assertEquals(12, result.getOrThrow().promptTokens)
            assertEquals(7, result.getOrThrow().completionTokens)
            assertEquals(listOf("Hel", "lo"), chunks)
            assertTrue(result.getOrThrow().toolCalls.isEmpty())
        }
    }

    @Test fun streamsMultipleToolCallsAndEnablesBatchProposals() {
        ServerSocket(0).use { server ->
            server.soTimeout = 15_000
            val requestBody = AtomicReference("")
            val worker = thread {
                server.accept().use { socket ->
                    socket.soTimeout = 15_000
                    val input = socket.getInputStream()
                    val headers = ByteArrayOutputStream()
                    var marker = 0
                    while (marker < 4) {
                        val next = input.read()
                        if (next < 0) error("Incomplete HTTP headers")
                        headers.write(next)
                        marker = when {
                            marker == 0 && next == 13 -> 1
                            marker == 1 && next == 10 -> 2
                            marker == 2 && next == 13 -> 3
                            marker == 3 && next == 10 -> 4
                            next == 13 -> 1
                            else -> 0
                        }
                    }
                    val headerText = headers.toString(Charsets.UTF_8.name())
                    val contentLength = Regex("(?im)^Content-Length:\\s*(\\d+)")
                        .find(headerText)?.groupValues?.get(1)?.toInt() ?: error("Missing request length")
                    val request = ByteArray(contentLength)
                    var offset = 0
                    while (offset < request.size) {
                        val count = input.read(request, offset, request.size - offset)
                        if (count < 0) error("Incomplete request body")
                        offset += count
                    }
                    requestBody.set(request.toString(Charsets.UTF_8))
                    fun call(index: Int, id: String, path: String, content: String) =
                        JSONObject().put("index", index).put("id", id).put("type", "function")
                            .put("function", JSONObject().put("name", "propose_write")
                                .put("arguments", JSONObject().put("path", path).put("content", content).toString()))
                    val delta = JSONObject().put("choices", org.json.JSONArray().put(
                        JSONObject().put("delta", JSONObject().put("tool_calls",
                            org.json.JSONArray().put(call(0, "call_a", "a.txt", "A"))
                                .put(call(1, "call_b", "b.txt", "B")))
                        )
                    ))
                    val body = ("data: " + delta.toString() + "\ndata: [DONE]\n").toByteArray(Charsets.UTF_8)
                    socket.getOutputStream().apply {
                        write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: " +
                            body.size + "\r\nConnection: close\r\n\r\n").toByteArray())
                        write(body)
                        flush()
                    }
                }
            }
            val result = AiProviderClient(readTimeoutMs = 15_000).completeWithToolsStreaming(
                "http://127.0.0.1:" + server.localPort + "/v1",
                "test-key", "test-model",
                """[{"role":"user","content":"change two files"}]""",
            ) {}
            worker.join(15_000)
            assertTrue("SSE test server did not finish", !worker.isAlive)
            assertTrue(result.isSuccess)
            assertTrue(JSONObject(requestBody.get()).getBoolean("parallel_tool_calls"))
            val calls = result.getOrThrow().toolCalls
            assertEquals(2, calls.size)
            assertEquals("call_a", calls[0].id)
            assertEquals("a.txt", calls[0].arguments.getString("path"))
            assertEquals("call_b", calls[1].id)
            assertEquals("b.txt", calls[1].arguments.getString("path"))
        }
    }

    @Test fun rejectsInvalidModelBeforeNetworkRequest() {
        val result = AiProviderClient().completeWithToolsStreaming(
            "http://127.0.0.1:1/v1",
            "test-key",
            "bad\nmodel",
            """[{"role":"user","content":"hello"}]""",
        ) {}
        assertTrue(result.isFailure)
    }

    @Test fun cancellingActiveStreamDoesNotPoisonTheNextRequest() {
        ServerSocket(0).use { server ->
            server.soTimeout = 15_000
            val firstRequestReceived = CountDownLatch(1)
            val serverFailure = AtomicReference<Throwable?>(null)
            val worker = thread {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 15_000
                        val input = socket.getInputStream()
                        val headers = ByteArrayOutputStream()
                        var marker = 0
                        while (marker < 4) {
                            val next = input.read()
                            if (next < 0) error("Incomplete first HTTP headers")
                            headers.write(next)
                            marker = when {
                                marker == 0 && next == 13 -> 1
                                marker == 1 && next == 10 -> 2
                                marker == 2 && next == 13 -> 3
                                marker == 3 && next == 10 -> 4
                                next == 13 -> 1
                                else -> 0
                            }
                        }
                        val headerText = headers.toString(Charsets.UTF_8.name())
                        val contentLength = Regex("(?im)^Content-Length:\\s*(\\d+)")
                            .find(headerText)?.groupValues?.get(1)?.toInt() ?: 0
                        repeat(contentLength) { if (input.read() < 0) error("Incomplete first request body") }
                        firstRequestReceived.countDown()
                        // The client is waiting for a response. Cancellation should close this socket.
                        while (input.read() >= 0) Unit
                    }
                    server.accept().use { socket ->
                        socket.soTimeout = 15_000
                        val input = socket.getInputStream()
                        val headers = ByteArrayOutputStream()
                        var marker = 0
                        while (marker < 4) {
                            val next = input.read()
                            if (next < 0) error("Incomplete second HTTP headers")
                            headers.write(next)
                            marker = when {
                                marker == 0 && next == 13 -> 1
                                marker == 1 && next == 10 -> 2
                                marker == 2 && next == 13 -> 3
                                marker == 3 && next == 10 -> 4
                                next == 13 -> 1
                                else -> 0
                            }
                        }
                        val headerText = headers.toString(Charsets.UTF_8.name())
                        val contentLength = Regex("(?im)^Content-Length:\\s*(\\d+)")
                            .find(headerText)?.groupValues?.get(1)?.toInt() ?: 0
                        repeat(contentLength) { if (input.read() < 0) error("Incomplete second request body") }
                        val body = """data: {"choices":[{"delta":{"content":"second-ok"}}]}
data: [DONE]
"""
                        val bytes = body.toByteArray(Charsets.UTF_8)
                        socket.getOutputStream().apply {
                            write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray())
                            write(bytes)
                            flush()
                        }
                    }
                } catch (failure: Throwable) {
                    serverFailure.set(failure)
                }
            }

            val client = AiProviderClient(readTimeoutMs = 15_000)
            val firstResult = AtomicReference<Result<AiCompletion>?>(null)
            val firstCall = thread {
                firstResult.set(client.completeWithToolsStreaming(
                    "http://127.0.0.1:${server.localPort}/v1",
                    "test-key", "test-model",
                    """[{"role":"user","content":"first"}]""",
                ) {})
            }

            assertTrue("First request never reached the test server", firstRequestReceived.await(10, TimeUnit.SECONDS))
            client.cancelCurrentRequest()
            firstCall.join(10_000)
            assertTrue("Cancelled request did not return", !firstCall.isAlive)
            assertTrue("Cancelled request should fail", firstResult.get()?.isFailure == true)

            val second = client.completeWithToolsStreaming(
                "http://127.0.0.1:${server.localPort}/v1",
                "test-key", "test-model",
                """[{"role":"user","content":"second"}]""",
            ) {}
            worker.join(10_000)
            assertTrue("Test server did not finish", !worker.isAlive)
            serverFailure.get()?.let { throw AssertionError("Test server failed", it) }
            assertTrue(second.isSuccess)
            assertEquals("second-ok", second.getOrThrow().text)
        }
    }

    @Test fun conversationHistoryIsBoundedProjectScopedAndDoesNotPersistCredentials() {
        val root = java.nio.file.Files.createTempDirectory("nexadev-history").toFile()
        val projectA = java.io.File(root, "project-a").apply { mkdirs() }
        val projectB = java.io.File(root, "project-b").apply { mkdirs() }
        val directory = java.io.File(root, "private")
        try {
            val storeA = AiConversationStore(directory, projectA)
            val storeB = AiConversationStore(directory, projectB)
            val history = org.json.JSONArray()
                .put(JSONObject().put("role", "system").put("content", "system prompt"))
                .put(JSONObject().put("role", "user").put("content", "hello"))
                .put(JSONObject().put("role", "assistant").put("content", "world"))
            storeA.save("provider-a", "model-a", history)
            assertEquals(3, storeA.load("provider-a", "model-a")?.length())
            assertEquals(null, storeA.load("provider-b", "model-a"))
            assertEquals(null, storeB.load("provider-a", "model-a"))
            assertTrue(!directory.listFiles()!!.single().readText().contains("api-secret"))
            assertEquals(null, storeA.load("provider-a", "other-model"))
            storeA.clear()
            assertEquals(null, storeA.load("provider-a", "model-a"))
        } finally { root.deleteRecursively() }
    }

    @Test fun conversationHistoryRejectsInvalidRolesAndOversizedMessages() {
        val root = java.nio.file.Files.createTempDirectory("nexadev-history-invalid").toFile()
        try {
            val store = AiConversationStore(root, root)
            val invalid = org.json.JSONArray()
                .put(JSONObject().put("role", "system").put("content", "ok"))
                .put(JSONObject().put("role", "developer").put("content", "not allowed"))
            assertTrue(runCatching { store.save("provider-a", "model-a", invalid) }.isFailure)
            val oversized = org.json.JSONArray().put(JSONObject().put("role", "system")
                .put("content", "x".repeat(520 * 1024)))
            assertTrue(runCatching { store.save("provider-a", "model-a", oversized) }.isFailure)
        } finally { root.deleteRecursively() }
    }

    @Test fun providerErrorMessagesNeverEchoApiCredentials() {
        ServerSocket(0).use { server ->
            server.soTimeout = 10_000
            val worker = thread {
                server.accept().use { socket ->
                    socket.soTimeout = 10_000
                    var marker = 0
                    while (marker < 4) {
                        val next = socket.getInputStream().read()
                        if (next < 0) error("Incomplete HTTP request")
                        marker = when {
                            marker == 0 && next == 13 -> 1
                            marker == 1 && next == 10 -> 2
                            marker == 2 && next == 13 -> 3
                            marker == 3 && next == 10 -> 4
                            next == 13 -> 1
                            else -> 0
                        }
                    }
                    val body = """{"error":"api-secret must not be echoed"}""".toByteArray(Charsets.UTF_8)
                    socket.getOutputStream().apply {
                        write(("HTTP/1.1 401 Unauthorized\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray())
                        write(body)
                        flush()
                    }
                }
            }
            val result = AiProviderClient().discoverModels(
                "http://127.0.0.1:${server.localPort}/v1", "api-secret",
            )
            worker.join(10_000)
            assertTrue("Error test server did not finish", !worker.isAlive)
            assertTrue(result.isFailure)
            assertTrue(!result.exceptionOrNull()?.message.orEmpty().contains("api-secret"))
        }
    }

}
