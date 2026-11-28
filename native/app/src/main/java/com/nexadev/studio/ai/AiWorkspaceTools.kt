package com.nexadev.studio.ai

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/** Workspace-scoped file tools. Writes are staged and require an explicit approval call. */
class AiWorkspaceTools(workspace: File) {
    private val root = workspace.canonicalFile
    private val staged = linkedMapOf<String, Change>()
    private val undo = linkedMapOf<String, AppliedChange>()

    data class ProposedChange(
        val id: String,
        val path: String,
        val created: Boolean,
        val diff: String,
    )

    data class SearchMatch(val path: String, val line: Int, val text: String)

    private data class Change(
        val file: File,
        val before: ByteArray?,
        val after: ByteArray,
        val beforeHash: String?,
    )

    private data class AppliedChange(
        val file: File,
        val before: ByteArray?,
        val afterHash: String,
    )

    init {
        require(root.isDirectory) { "Workspace must be an existing directory" }
    }

    fun readFile(path: String): String {
        val file = resolve(path)
        require(!isSensitive(file.name)) { "Sensitive files are not available to the AI agent" }
        require(file.isFile) { "File does not exist" }
        require(file.length() <= MAX_FILE_BYTES) { "File is too large to read" }
        return file.readText(Charsets.UTF_8)
    }

    fun searchFiles(query: String, maxMatches: Int = 100): List<SearchMatch> {
        require(query.isNotBlank() && query.length <= 256 && query.none { it.isISOControl() })
        require(maxMatches in 1..500)
        val results = mutableListOf<SearchMatch>()
        var scannedFiles = 0
        root.walkTopDown().onEnter { directory ->
            directory == root || (!directory.isHidden && directory.name !in IGNORED_DIRS)
        }.filter { it.isFile && !it.isHidden && !Files.isSymbolicLink(it.toPath()) &&
                it.canonicalFile.path.startsWith(root.path + File.separator) &&
                !isSensitive(it.name) && it.length() <= MAX_FILE_BYTES }
            .forEach { file ->
                if (results.size >= maxMatches || scannedFiles >= MAX_SCANNED_FILES) return@forEach
                scannedFiles++
                val relative = file.relativeTo(root).invariantSeparatorsPath
                runCatching { file.readLines(Charsets.UTF_8) }.getOrNull()?.forEachIndexed { index, line ->
                    if (results.size < maxMatches && line.contains(query, ignoreCase = true)) {
                        results += SearchMatch(relative, index + 1, line.take(MAX_LINE_CHARS))
                    }
                }
            }
        return results
    }

    fun proposeWrite(path: String, content: String): ProposedChange {
        require(content.toByteArray(Charsets.UTF_8).size <= MAX_FILE_BYTES) { "Proposed file is too large" }
        val file = resolve(path)
        require(!isSensitive(file.name)) { "Sensitive files cannot be modified by the AI agent" }
        val before = if (file.exists()) {
            require(file.isFile && file.length() <= MAX_FILE_BYTES) { "Target is not a supported regular file" }
            file.readBytes()
        } else null
        val after = content.toByteArray(Charsets.UTF_8)
        val id = UUID.randomUUID().toString()
        staged[id] = Change(file, before, after, before?.let(::sha256))
        return ProposedChange(id, path, before == null, createDiff(before?.decodeToString().orEmpty(), content))
    }

    /** Applies only the exact staged bytes, and only if the source has not changed since review. */
    fun approve(changeId: String): String {
        val change = staged.remove(changeId) ?: error("Change is missing or already handled")
        val current = if (change.file.exists()) change.file.readBytes() else null
        require(current?.let(::sha256) == change.beforeHash) { "File changed after review; create a new proposal" }
        change.file.parentFile?.mkdirs()
        val parent = change.file.parentFile?.canonicalFile ?: error("Invalid target parent")
        require(isInside(parent)) { "Target parent escaped workspace" }
        atomicWrite(change.file, change.after)
        val appliedId = UUID.randomUUID().toString()
        undo[appliedId] = AppliedChange(change.file, change.before, sha256(change.after))
        return appliedId
    }

    /** Undo is allowed only while the file still contains the bytes this tool applied. */
    fun undo(appliedChangeId: String) {
        val change = undo[appliedChangeId] ?: error("Undo entry is missing or already used")
        require(change.file.isFile && sha256(change.file.readBytes()) == change.afterHash) {
            "File changed after apply; refusing to overwrite newer work"
        }
        if (change.before == null) {
            require(change.file.delete()) { "Could not remove created file" }
        } else {
            atomicWrite(change.file, change.before)
        }
        undo.remove(appliedChangeId)
    }

    fun discard(changeId: String) {
        require(staged.remove(changeId) != null) { "Change is missing or already handled" }
    }

    private fun resolve(path: String): File {
        require(path.isNotBlank() && path.length <= 1024 && path.none { it.isISOControl() })
        val normalized = path.replace('\\', '/')
        require(!normalized.startsWith('/') && !Regex("^[A-Za-z]:").containsMatchIn(normalized))
        require(normalized.split('/').none { it == ".." || it.isBlank() })
        val candidate = File(root, normalized)
        val canonical = candidate.canonicalFile
        require(canonical.path.startsWith(root.path + File.separator)) { "Path escaped workspace" }
        var cursor: File? = candidate.absoluteFile
        while (cursor != null && cursor != root) {
            require(!Files.isSymbolicLink(cursor.toPath())) { "Symbolic links are not writable through AI tools" }
            cursor = cursor.parentFile
        }
        require(candidate != root)
        return canonical
    }

    private fun isSensitive(name: String): Boolean {
        val lower = name.lowercase()
        return lower.startsWith(".env") || lower in SENSITIVE_NAMES ||
            lower.endsWith(".pem") || lower.endsWith(".p12") || lower.endsWith(".pfx") ||
            lower.endsWith(".jks") || lower.endsWith(".keystore") ||
            lower.endsWith(".key") || lower.endsWith(".secret")
    }

    private fun isInside(file: File): Boolean =
        file == root || file.path.startsWith(root.path + File.separator)

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: error("Invalid target")
        val temp = File(parent, ".nexadev-${UUID.randomUUID()}.tmp")
        try {
            temp.writeBytes(bytes)
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temp.delete()
        }
    }

    private fun createDiff(before: String, after: String): String {
        val oldLines = before.lines()
        val newLines = after.lines()
        val output = StringBuilder("--- before\n+++ proposed\n")
        oldLines.forEach { output.append("-").append(it).append('\n') }
        newLines.forEach { output.append("+").append(it).append('\n') }
        return output.toString().take(MAX_DIFF_CHARS)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_FILE_BYTES = 1024 * 1024
        const val MAX_SCANNED_FILES = 5000
        const val MAX_LINE_CHARS = 1000
        const val MAX_DIFF_CHARS = 64 * 1024
        val IGNORED_DIRS = setOf(".git", ".ssh", ".npm", ".gradle", "node_modules", "build", ".idea")
        val SENSITIVE_NAMES = setOf("id_rsa", "id_ed25519", "credentials", "credentials.json",
            "secrets.json", "local.properties", ".npmrc", ".pypirc", "gradle.properties")
    }
}
