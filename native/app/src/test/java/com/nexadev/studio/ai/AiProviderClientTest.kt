package com.nexadev.studio.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import kotlin.concurrent.thread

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
            assertEquals(listOf("Hel", "lo"), chunks)
            assertTrue(result.getOrThrow().toolCalls.isEmpty())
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
}
