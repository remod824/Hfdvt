package com.nexadev.studio.ai

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject

/** Workspace-scoped file tools. Writes are staged and require an explicit approval call. */
class AiWorkspaceTools(workspace: File, checkpointStorage: File? = null) {
    private val root = workspace.canonicalFile
    private val checkpointDirectory = checkpointStorage?.let { File(it, sha256(root.path.toByteArray(Charsets.UTF_8))) }
    private val staged = linkedMapOf<String, Change>()
    private val undo = linkedMapOf<String, AppliedChange>()

    data class ProposedChange(
        val id: String,
        val path: String,
        val created: Boolean,
        val diff: String,
    )

    data class SearchMatch(val path: String, val line: Int, val text: String)

    data class ProjectFile(val path: String, val sizeBytes: Long, val extension: String)
    data class ProjectSymbol(val name: String, val kind: String, val path: String, val line: Int)

    /** Bounded project inventory for agent orientation; never includes secrets or generated trees. */
    @Synchronized fun listProjectFiles(maxFiles: Int = 300): List<ProjectFile> {
        require(maxFiles in 1..1000)
        val results = mutableListOf<ProjectFile>()
        root.walkTopDown().onEnter { directory ->
            directory == root || (!directory.isHidden && directory.name !in IGNORED_DIRS)
        }.take(MAX_SCANNED_FILES).filter { it.isFile && !it.isHidden && !Files.isSymbolicLink(it.toPath()) &&
                it.canonicalFile.path.startsWith(root.path + File.separator) &&
                !isSensitivePath(it) && it.length() <= MAX_FILE_BYTES }
            .sortedBy { it.relativeTo(root).invariantSeparatorsPath.lowercase() }
            .take(maxFiles)
            .forEach { file ->
                val relative = file.relativeTo(root).invariantSeparatorsPath
                results += ProjectFile(relative, file.length(), file.extension.lowercase())
            }
        return results
    }

    /** Bounded on-demand source symbol index for common project languages. */
    @Synchronized fun searchSymbols(query: String, maxResults: Int = 50): List<ProjectSymbol> {
        require(query.isNotBlank() && query.length <= 128 && query.none { it.isISOControl() })
        require(maxResults in 1..MAX_SYMBOL_RESULTS)
        val results = mutableListOf<ProjectSymbol>()
        var scannedBytes = 0L
        for (projectFile in listProjectFiles(300)) {
            if (results.size >= maxResults || projectFile.extension !in SOURCE_EXTENSIONS ||
                projectFile.sizeBytes > MAX_SYMBOL_FILE_BYTES ||
                scannedBytes + projectFile.sizeBytes > MAX_SYMBOL_SCAN_BYTES) continue
            val file = resolve(projectFile.path)
            if (!file.isFile || isSensitivePath(file) || file.length() != projectFile.sizeBytes) continue
            scannedBytes += projectFile.sizeBytes
            val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: continue
            lines.forEachIndexed { index, raw ->
                if (results.size < maxResults && raw.length <= MAX_SYMBOL_LINE_CHARS) {
                    val line = raw.trim()
                    val match = CLASS_SYMBOL.find(line)?.let { "type" to it.groupValues[1] }
                        ?: FUNCTION_SYMBOL.find(line)?.let { "function" to it.groupValues[1] }
                        ?: ARROW_FUNCTION_SYMBOL.find(line)?.let { "function" to it.groupValues[1] }
                        ?: if (projectFile.extension == "go") GO_FUNCTION_SYMBOL.find(line)?.let { "function" to it.groupValues[1] } else null
                    if (match != null && match.second.contains(query, ignoreCase = true)) {
                        results += ProjectSymbol(match.second, match.first, projectFile.path, index + 1)
                    }
                }
            }
        }
        return results
    }

    private data class Change(
        val file: File,
        val before: ByteArray?,
        val after: ByteArray,
        val beforeHash: String?,
    )

    private data class AppliedChange(
        val file: File,
        val relativePath: String,
        val before: ByteArray?,
        val afterHash: String,
        val createdAt: Long,
    )

    init {
        require(root.isDirectory) { "Workspace must be an existing directory" }
        checkpointDirectory?.let(::loadCheckpoints)
    }

    @Synchronized fun readFile(path: String): String {
        val file = resolve(path)
        require(!isSensitive(file.name)) { "Sensitive files are not available to the AI agent" }
        require(file.isFile) { "File does not exist" }
        require(file.length() <= MAX_FILE_BYTES) { "File is too large to read" }
        return file.readText(Charsets.UTF_8)
    }

    @Synchronized fun searchFiles(query: String, maxMatches: Int = 100): List<SearchMatch> {
        require(query.isNotBlank() && query.length <= 256 && query.none { it.isISOControl() })
        require(maxMatches in 1..500)
        val results = mutableListOf<SearchMatch>()
        var scannedFiles = 0
        var scannedBytes = 0L
        root.walkTopDown().onEnter { directory ->
            directory == root || (!directory.isHidden && directory.name !in IGNORED_DIRS)
        }.take(MAX_SCANNED_FILES).filter { it.isFile && !it.isHidden && !Files.isSymbolicLink(it.toPath()) &&
                it.canonicalFile.path.startsWith(root.path + File.separator) &&
                !isSensitivePath(it) && it.length() <= MAX_FILE_BYTES }
            .forEach { file ->
                if (results.size >= maxMatches || scannedFiles >= MAX_SCANNED_FILES ||
                    scannedBytes + file.length() > MAX_TOTAL_SCAN_BYTES) return@forEach
                scannedFiles++
                scannedBytes += file.length()
                val relative = file.relativeTo(root).invariantSeparatorsPath
                runCatching { file.readLines(Charsets.UTF_8) }.getOrNull()?.forEachIndexed { index, line ->
                    if (results.size < maxMatches && line.contains(query, ignoreCase = true)) {
                        results += SearchMatch(relative, index + 1, line.take(MAX_LINE_CHARS))
                    }
                }
            }
        return results
    }

    @Synchronized fun proposeWrite(path: String, content: String): ProposedChange {
        require(staged.size < MAX_PENDING_CHANGES) { "Too many pending file changes; approve or discard one first" }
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

    /** Prepare a unique exact-text patch; it remains staged until explicit approval. */
    @Synchronized fun proposePatch(path: String, find: String, replacement: String): ProposedChange {
        require(find.isNotEmpty() && find.length <= MAX_PATCH_CHARS) { "Patch search text is empty or too large" }
        require(replacement.length <= MAX_PATCH_CHARS) { "Patch replacement is too large" }
        val original = readFile(path)
        val start = original.indexOf(find)
        require(start >= 0) { "Patch target text was not found" }
        require(original.indexOf(find, start + find.length) < 0) {
            "Patch target text is ambiguous; include more surrounding context"
        }
        val updated = original.replaceRange(start, start + find.length, replacement)
        return proposeWrite(path, updated)
    }

    /** Applies only the exact staged bytes, and only if the source has not changed since review. */
    @Synchronized fun approve(changeId: String): String {
        val change = staged[changeId] ?: error("Change is missing or already handled")
        val current = if (change.file.exists()) {
            require(change.file.isFile && change.file.length() <= MAX_FILE_BYTES) { "Target changed into an unsupported file" }
            change.file.readBytes()
        } else null
        require(current?.let(::sha256) == change.beforeHash) { "File changed after review; create a new proposal" }
        val parent = change.file.parentFile ?: error("Invalid target parent")
        parent.mkdirs()
        val canonicalParent = parent.canonicalFile
        require(isInside(canonicalParent)) { "Target parent escaped workspace" }
        requireNoSymlinkAncestors(parent)
        require(!Files.isSymbolicLink(change.file.toPath())) {
            "Symbolic links are not writable through AI tools"
        }
        val appliedId = UUID.randomUUID().toString()
        val applied = AppliedChange(
            change.file, change.file.relativeTo(root).invariantSeparatorsPath,
            change.before, sha256(change.after), System.currentTimeMillis(),
        )
        saveCheckpoint(appliedId, applied)
        try {
            atomicWrite(change.file, change.after)
        } catch (failure: Exception) {
            removeCheckpoint(appliedId)
            throw failure
        }
        staged.remove(changeId)
        undo[appliedId] = applied
        trimUndo()
        return appliedId
    }

    /** Undo is allowed only while the file still contains the bytes this tool applied. */
    @Synchronized fun undo(appliedChangeId: String) {
        val change = undo[appliedChangeId] ?: error("Undo entry is missing or already used")
        requireNoSymlinkAncestors(change.file.parentFile ?: error("Invalid target parent"))
        require(!Files.isSymbolicLink(change.file.toPath()))
        require(change.file.isFile && change.file.length() <= MAX_FILE_BYTES &&
            sha256(change.file.readBytes()) == change.afterHash) {
            "File changed after apply; refusing to overwrite newer work"
        }
        if (change.before == null) {
            require(change.file.delete()) { "Could not remove created file" }
        } else {
            atomicWrite(change.file, change.before)
        }
        undo.remove(appliedChangeId)
        removeCheckpoint(appliedChangeId)
    }

    @Synchronized fun undoIds(): List<String> = undo.keys.toList()

    @Synchronized fun discard(changeId: String) {
        require(staged.remove(changeId) != null) { "Change is missing or already handled" }
    }

    private fun saveCheckpoint(id: String, change: AppliedChange) {
        val directory = checkpointDirectory ?: return
        val parent = directory.parentFile ?: error("Invalid checkpoint directory")
        require(!Files.isSymbolicLink(parent.toPath()) && !Files.isSymbolicLink(directory.toPath())) {
            "Checkpoint storage cannot be a symbolic link"
        }
        parent.mkdirs()
        directory.mkdirs()
        require(directory.isDirectory && !Files.isSymbolicLink(directory.toPath())) {
            "Cannot create private AI checkpoint storage"
        }
        val beforeFile = File(directory, "$id.before")
        try {
            if (change.before != null) atomicWrite(beforeFile, change.before)
            val metadata = JSONObject()
                .put("version", 1)
                .put("path", change.relativePath)
                .put("beforeExists", change.before != null)
                .put("beforeHash", change.before?.let(::sha256) ?: JSONObject.NULL)
                .put("afterHash", change.afterHash)
                .put("createdAt", change.createdAt)
            atomicWrite(File(directory, "$id.json"), metadata.toString().toByteArray(Charsets.UTF_8))
        } catch (failure: Exception) {
            beforeFile.delete()
            throw failure
        }
    }

    private fun loadCheckpoints(directory: File) {
        val parent = directory.parentFile ?: return
        if (Files.isSymbolicLink(parent.toPath()) || Files.isSymbolicLink(directory.toPath()) || !directory.isDirectory) return
        val records = directory.listFiles { file -> file.name.endsWith(".json") && !Files.isSymbolicLink(file.toPath()) }
            ?: return
        records.sortedBy { it.lastModified() }.forEach { record ->
            runCatching {
                require(record.length() in 1..32_768)
                val id = record.name.removeSuffix(".json")
                require(UUID.fromString(id).toString() == id)
                val metadata = JSONObject(record.readText(Charsets.UTF_8))
                require(metadata.optInt("version") == 1)
                val path = metadata.getString("path")
                val file = resolve(path)
                require(!isSensitive(file.name))
                val before = if (metadata.getBoolean("beforeExists")) {
                    val saved = File(directory, "$id.before")
                    require(!Files.isSymbolicLink(saved.toPath()) && saved.isFile && saved.length() <= MAX_FILE_BYTES)
                    saved.readBytes().also { bytes ->
                        require(sha256(bytes) == metadata.getString("beforeHash"))
                    }
                } else null
                val afterHash = metadata.getString("afterHash")
                require(HASH.matches(afterHash))
                undo[id] = AppliedChange(file, path, before, afterHash, metadata.optLong("createdAt"))
            }
        }
        trimUndo()
    }

    private fun removeCheckpoint(id: String) {
        val directory = checkpointDirectory ?: return
        File(directory, "$id.json").delete()
        File(directory, "$id.before").delete()
    }

    private fun trimUndo() {
        while (undo.size > MAX_UNDO_ENTRIES) {
            val oldest = undo.keys.first()
            undo.remove(oldest)
            removeCheckpoint(oldest)
        }
    }

    private fun resolve(path: String): File {
        require(path.isNotBlank() && path.length <= 1024 && path.none { it.isISOControl() })
        val normalized = path.replace('\\', '/')
        require(!normalized.startsWith('/') && !Regex("^[A-Za-z]:").containsMatchIn(normalized))
        val segments = normalized.split('/')
        require(segments.none { it == ".." || it.isBlank() })
        require(segments.none { it.lowercase() in BLOCKED_DIRS || it.lowercase() in SENSITIVE_DIRS || isSensitive(it) }) {
            "Private or generated directories are not available to AI tools"
        }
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

    private fun isSensitivePath(file: File): Boolean =
        file.relativeTo(root).invariantSeparatorsPath.split('/').any { isSensitive(it) }

    private fun isSensitive(name: String): Boolean {
        val lower = name.lowercase()
        return lower.startsWith(".env") || lower in SENSITIVE_NAMES ||
            lower.contains("secret") || lower.contains("credential") || lower.contains("token") ||
            lower.endsWith(".pem") || lower.endsWith(".p12") || lower.endsWith(".pfx") ||
            lower.endsWith(".jks") || lower.endsWith(".keystore") || lower.endsWith(".key")
    }

    private fun isInside(file: File): Boolean =
        file == root || file.path.startsWith(root.path + File.separator)

    private fun requireNoSymlinkAncestors(directory: File) {
        var cursor: File? = directory.absoluteFile
        while (cursor != null && cursor != root) {
            require(!Files.isSymbolicLink(cursor.toPath())) {
                "Symbolic links are not writable through AI tools"
            }
            cursor = cursor.parentFile
        }
        require(cursor == root) { "Target parent escaped workspace" }
    }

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
        val SENSITIVE_DIRS = setOf("keys", "certs", "certificates", "private")
        const val MAX_PATCH_CHARS = 32 * 1024
        const val MAX_FILE_BYTES = 1024 * 1024
        const val MAX_SYMBOL_FILE_BYTES = 256 * 1024
        const val MAX_SYMBOL_SCAN_BYTES = 8L * 1024 * 1024
        const val MAX_SYMBOL_LINE_CHARS = 2048
        const val MAX_SYMBOL_RESULTS = 200
        val SOURCE_EXTENSIONS = setOf("kt", "java", "js", "jsx", "ts", "tsx", "py", "go", "rs", "swift", "cs", "c", "h", "cpp", "hpp")
        val CLASS_SYMBOL = Regex("^(?:(?:public|private|internal|protected|abstract|sealed|data|open|final|export|default|static)\\s+)*(?:class|interface|object|struct|enum(?:\\s+class)?|type)\\s+([A-Za-z_$][A-Za-z0-9_$]*)")
        val FUNCTION_SYMBOL = Regex("^(?:(?:public|private|internal|protected|override|open|inline|suspend|async|export|static|final)\\s+)*(?:fun|function|def|fn)\\s+([A-Za-z_$][A-Za-z0-9_$]*)")
        val ARROW_FUNCTION_SYMBOL = Regex("^(?:export\\s+)?(?:const|let|var)\\s+([A-Za-z_$][A-Za-z0-9_$]*)\\s*=\\s*(?:async\\s*)?(?:function\\b|\\([^)]*\\)\\s*=>)")
        val GO_FUNCTION_SYMBOL = Regex("^func\\s+(?:\\([^)]*\\)\\s*)?([A-Za-z_][A-Za-z0-9_]*)")
        const val MAX_SCANNED_FILES = 5000
        const val MAX_TOTAL_SCAN_BYTES = 32L * 1024 * 1024
        const val MAX_PENDING_CHANGES = 10
        const val MAX_UNDO_ENTRIES = 20
        const val MAX_LINE_CHARS = 1000
        const val MAX_DIFF_CHARS = 64 * 1024
        val HASH = Regex("[a-f0-9]{64}")
        val IGNORED_DIRS = setOf(".git", ".ssh", ".npm", ".gradle", "node_modules", "build", ".idea", ".aws", ".azure", ".config", ".docker", ".gnupg", "keys", "certs", "certificates", "private")
        val BLOCKED_DIRS = IGNORED_DIRS
        val SENSITIVE_NAMES = setOf("id_rsa", "id_ed25519", "credentials", "credentials.json",
            "secrets.json", "local.properties", ".npmrc", ".pypirc", "gradle.properties",
            ".netrc", ".git-credentials", "known_hosts")
    }
}
