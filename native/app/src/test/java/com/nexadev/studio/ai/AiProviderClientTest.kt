package com.nexadev.studio.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

class AiProviderClientTest {
    @Test fun streamsContentDeltasAsTheyArrive() {
        ServerSocket(0).use { server ->
            val worker = thread {
                server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    var contentLength = 0
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = line.substringAfter(":").trim().toInt()
                        }
                    }
                    repeat(contentLength) { if (input.read() < 0) error("Incomplete request") }
                    val body = listOf(
                        """data: {"choices":[{"delta":{"content":"Hel"}}]}""",
                        """data: {"choices":[{"delta":{"content":"lo"}}]}""",
                        "data: [DONE]",
                        "",
                    ).joinToString("\n")
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    val output = socket.getOutputStream()
                    output.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: \${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray())
                    output.write(bytes)
                    output.flush()
                }
            }
            val chunks = mutableListOf<String>()
            val result = AiProviderClient().completeWithToolsStreaming(
                "http://127.0.0.1:\${server.localPort}/v1",
                "test-key",
                "test-model",
                """[{"role":"user","content":"hello"}]""",
            ) { chunks += it }
            worker.join()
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
