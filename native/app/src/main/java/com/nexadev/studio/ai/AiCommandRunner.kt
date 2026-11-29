package com.nexadev.studio.ai

import dev.easyide.sandbox.LinuxEnvironment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File

/** Fixed, project-aware test tasks. No model-provided command or shell text is ever executed. */
class AiCommandRunner(
    private val linux: LinuxEnvironment,
    private val environmentId: String,
    private val projectRoot: File,
) {
    enum class TestTask(val label: String, internal val command: String) {
        NPM("npm test", "npm test"),
        GRADLE("./gradlew test", "./gradlew test"),
        PYTEST("python -m pytest", "python -m pytest"),
        GO("go test ./...", "go test ./..."),
    }

    data class Result(val exitCode: Int, val output: String, val timedOut: Boolean = false)

    fun availableTasks(): List<TestTask> = buildList {
        if (File(projectRoot, "package.json").isFile) add(TestTask.NPM)
        if (File(projectRoot, "gradlew").isFile) add(TestTask.GRADLE)
        if (File(projectRoot, "pytest.ini").isFile || File(projectRoot, "pyproject.toml").isFile ||
            File(projectRoot, "setup.cfg").isFile || File(projectRoot, "tests").isDirectory) add(TestTask.PYTEST)
        if (File(projectRoot, "go.mod").isFile) add(TestTask.GO)
    }

    suspend fun run(task: TestTask): Result = withContext(Dispatchers.IO) {
        require(task in availableTasks()) { "This test task is not available for the active project" }
        require(linux.isReady(environmentId)) { "Linux runtime is not installed for this project" }
        val output = StringBuilder()
        var timedOut = false
        val process = linux.start(task.command, environmentId, projectRoot)
        val exit = try {
            withTimeout(TIMEOUT_MS) {
                process.stream { lines ->
                    lines.forEach { line ->
                        if (output.length < MAX_OUTPUT_CHARS) {
                            output.append(line.take(MAX_OUTPUT_CHARS - output.length)).append('\n')
                        }
                    }
                }
            }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            timedOut = true
            runCatching { process.kill() }
            124
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // Closing the chat or leaving the workspace must not orphan a long-running test.
            runCatching { process.kill() }
            throw cancelled
        } catch (failure: Throwable) {
            // A stream/runtime failure can otherwise leave the child process running.
            runCatching { process.kill() }
            throw failure
        }
        Result(exit, output.toString(), timedOut)
    }

    private companion object {
        const val TIMEOUT_MS = 120_000L
        const val MAX_OUTPUT_CHARS = 24_000
    }
}
