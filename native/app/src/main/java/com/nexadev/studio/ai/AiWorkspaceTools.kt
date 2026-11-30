package com.nexadev.studio.ai

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject

/** Workspace-scoped file tools. Writes are staged and require an explicit approval call. */
class AiWorkspaceTools(workspace: File, checkpointStorage: File? = null, indexStorage: File? = null) {
    private val root = workspace.canonicalFile
    private val projectKey = sha256(root.path.toByteArray(Charsets.UTF_8))
    private val checkpointDirectory = checkpointStorage?.let { File(it, projectKey) }
    private val indexFile = indexStorage?.let { File(it, "$projectKey.json") }
    private var projectIndex = emptyList<ProjectFile>()
    private val staged = linkedMapOf<String, Change>()
    private val undo = linkedMapOf<String, AppliedChange>()

    data class ProposedChange(
        val id: String,
        val path: String,
        val created: Boolean,
        val diff: String,
    )

    data class SearchMatch(val path: String, val line: Int, val text: String)

    data class ProjectFile(val path: String, val sizeBytes: Long, val extension: String, val lastModified: Long = 0L)
    data class ProjectSymbol(val name: String, val kind: String, val path: String, val line: Int)

    /** Persist and refresh a bounded full-project file index in app-private storage. */
    @Synchronized fun refreshProjectIndex(): Int {
        val results = mutableListOf<ProjectFile>()
        var indexedBytes = 0L
        root.walkTopDown().onEnter { directory ->
            directory == root || (!directory.isHidden && directory.name !in IGNORED_DIRS)
        }.take(MAX_SCANNED_FILES).forEach { file ->
            if (!file.isFile || file.isHidden || Files.isSymbolicLink(file.toPath()) ||
                !file.canonicalFile.path.startsWith(root.path + File.separator) ||
                isSensitivePath(file) || file.length() > MAX_FILE_BYTES ||
                indexedBytes + file.length() > MAX_TOTAL_INDEX_BYTES) return@forEach
            indexedBytes += file.length()
            results += ProjectFile(file.relativeTo(root).invariantSeparatorsPath, file.length(),
                file.extension.lowercase(), file.lastModified())
        }
        projectIndex = results.sortedBy { it.path.lowercase() }
        persistProjectIndex()
        return projectIndex.size
    }

    /** Bounded project inventory for agent orientation, served from the persistent index. */
    @Synchronized fun listProjectFiles(maxFiles: Int = 300): List<ProjectFile> {
        require(maxFiles in 1..MAX_SCANNED_FILES)
        runCatching { refreshProjectIndex() }
        return projectIndex.take(maxFiles)
    }

    private fun loadProjectIndex() {
        val file = indexFile ?: return
        if (Files.isSymbolicLink(file.toPath()) || !file.isFile || file.length() !in 1..MAX_INDEX_FILE_BYTES.toLong()) return
        projectIndex = runCatching {
            val rootJson = JSONObject(file.readText(Charsets.UTF_8))
            require(rootJson.optInt("version") == INDEX_VERSION && rootJson.optString("project") == root.path)
            val entries = rootJson.getJSONArray("files")
            require(entries.length() <= MAX_SCANNED_FILES)
            buildList {
                for (i in 0 until entries.length()) {
                    val item = entries.getJSONObject(i)
                    val path = item.getString("path")
                    val candidate = resolve(path)
                    val size = item.getLong("size")
                    val modified = item.getLong("modified")
                    if (candidate.isFile && candidate.length() == size && candidate.lastModified() == modified &&
                        !isSensitivePath(candidate)) {
                        add(ProjectFile(path, size, candidate.extension.lowercase(), modified))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persistProjectIndex() {
        val file = indexFile ?: return
        val directory = file.parentFile ?: return
        require(!Files.isSymbolicLink(directory.toPath()) && !Files.isSymbolicLink(file.toPath())) {
            "Project index storage cannot be a symbolic link"
        }
        directory.mkdirs()
        require(directory.isDirectory)
        val payload = JSONObject().put("version", INDEX_VERSION).put("project", root.path)
            .put("files", org.json.JSONArray().also { array ->
                projectIndex.forEach { entry ->
                    array.put(JSONObject().put("path", entry.path).put("size", entry.sizeBytes)
                        .put("modified", entry.lastModified))
                }
            }).toString()
        require(payload.toByteArray(Charsets.UTF_8).size <= MAX_INDEX_FILE_BYTES)
        atomicWrite(file, payload.toByteArray(Charsets.UTF_8))
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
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
        val moveSource: File? = null,
        val moveSourceBefore: ByteArray? = null,
        val moveSourceHash: String? = null,
    )

    private data class AppliedChange(
        val file: File,
        val relativePath: String,
        val before: ByteArray?,
        val afterHash: String,
        val createdAt: Long,
        val movedFrom: File? = null,
        val movedBefore: ByteArray? = null,
    )

    init {
        require(root.isDirectory) { "Workspace must be an existing directory" }
        checkpointDirectory?.let(::loadCheckpoints)
        loadProjectIndex()
        if (projectIndex.isEmpty()) refreshProjectIndex()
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
        var scannedBytes = 0L
        for (entry in listProjectFiles(MAX_SCANNED_FILES)) {
            if (results.size >= maxMatches || scannedBytes + entry.sizeBytes > MAX_TOTAL_SCAN_BYTES) break
            val file = runCatching { resolve(entry.path) }.getOrNull() ?: continue
            if (!file.isFile || file.length() != entry.sizeBytes || file.lastModified() != entry.lastModified ||
                isSensitivePath(file) || Files.isSymbolicLink(file.toPath())) continue
            scannedBytes += entry.sizeBytes
            runCatching { file.readLines(Charsets.UTF_8) }.getOrNull()?.forEachIndexed { index, line ->
                if (results.size < maxMatches && line.contains(query, ignoreCase = true)) {
                    results += SearchMatch(entry.path, index + 1, line.take(MAX_LINE_CHARS))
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
        require(updated != original) { "Patch does not change the file" }
        return proposeWrite(path, updated)
    }

    /** Stage a workspace-local text-file move. The source is deleted only after approval. */
    @Synchronized fun proposeMove(sourcePath: String, destinationPath: String): ProposedChange {
        require(staged.size < MAX_PENDING_CHANGES) { "Too many pending file changes; approve or discard one first" }
        val source = resolve(sourcePath)
        val destination = resolve(destinationPath)
        require(source != destination) { "Source and destination are identical" }
        require(source.isFile && !isSensitive(source.name) && source.length() <= MAX_FILE_BYTES) {
            "Move source is not an eligible regular file"
        }
        require(!destination.exists()) { "Move destination already exists" }
        val bytes = source.readBytes()
        val content = bytes.toString(Charsets.UTF_8)
        require(content.toByteArray(Charsets.UTF_8).contentEquals(bytes)) { "Only UTF-8 text files can be moved by the AI agent" }
        val id = UUID.randomUUID().toString()
        staged[id] = Change(destination, null, bytes, null, source, bytes, sha256(bytes))
        val preview = "--- $sourcePath\n+++ $destinationPath\n" +
            content.lines().take(80).joinToString("\n").take(MAX_DIFF_CHARS)
        return ProposedChange(id, "$sourcePath → $destinationPath", true, preview)
    }

    /** Applies only the exact staged bytes, and only if the source has not changed since review. */
    @Synchronized fun approve(changeId: String): String {
        val change = staged[changeId] ?: error("Change is missing or already handled")
        val current = if (change.file.exists()) {
            require(change.file.isFile && change.file.length() <= MAX_FILE_BYTES) { "Target changed into an unsupported file" }
            change.file.readBytes()
        } else null
        require(current?.let(::sha256) == change.beforeHash) { "File changed after review; create a new proposal" }
        change.moveSource?.let { source ->
            require(source.isFile && !Files.isSymbolicLink(source.toPath()) &&
                source.length() <= MAX_FILE_BYTES &&
                sha256(source.readBytes()) == change.moveSourceHash) {
                "Move source changed after review; create a new proposal"
            }
            requireNoSymlinkAncestors(source.parentFile ?: error("Invalid move source parent"))
        }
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
            change.moveSource, change.moveSourceBefore,
        )
        saveCheckpoint(appliedId, applied)
        try {
            atomicWrite(change.file, change.after)
            change.moveSource?.let { source ->
                require(source.delete()) { "Could not remove move source after writing destination" }
            }
            runCatching { refreshProjectIndex() }
        } catch (failure: Exception) {
            if (change.before == null) change.file.delete()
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
        if (change.movedFrom != null) {
            require(change.movedBefore != null && !change.movedFrom.exists()) {
                "Move source path is occupied; refusing to overwrite newer work"
            }
            val sourceParent = change.movedFrom.parentFile ?: error("Invalid move source parent")
            sourceParent.mkdirs()
            require(isInside(sourceParent.canonicalFile))
            requireNoSymlinkAncestors(sourceParent)
            atomicWrite(change.movedFrom, change.movedBefore)
            if (!change.file.delete()) {
                change.movedFrom.delete()
                error("Could not remove moved destination during undo")
            }
        } else if (change.before == null) {
            require(change.file.delete()) { "Could not remove created file" }
        } else {
            atomicWrite(change.file, change.before)
        }
        undo.remove(appliedChangeId)
        removeCheckpoint(appliedChangeId)
        runCatching { refreshProjectIndex() }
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
                .put("movedFrom", change.movedFrom?.relativeTo(root)?.invariantSeparatorsPath ?: JSONObject.NULL)
                .put("movedBeforeHash", change.movedBefore?.let(::sha256) ?: JSONObject.NULL)
            change.movedBefore?.let { atomicWrite(File(directory, "$id.source"), it) }
            atomicWrite(File(directory, "$id.json"), metadata.toString().toByteArray(Charsets.UTF_8))
        } catch (failure: Exception) {
            beforeFile.delete()
            File(directory, "$id.source").delete()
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
                val movedFromPath = metadata.optString("movedFrom").takeIf { it.isNotBlank() && it != "null" }
                val movedFrom = movedFromPath?.let(::resolve)
                val movedBefore = if (movedFrom != null) {
                    val saved = File(directory, "$id.source")
                    require(!Files.isSymbolicLink(saved.toPath()) && saved.isFile && saved.length() <= MAX_FILE_BYTES)
                    saved.readBytes().also { bytes ->
                        require(sha256(bytes) == metadata.getString("movedBeforeHash"))
                    }
                } else null
                undo[id] = AppliedChange(file, path, before, afterHash, metadata.optLong("createdAt"),
                    movedFrom, movedBefore)
            }
        }
        trimUndo()
    }

    private fun removeCheckpoint(id: String) {
        val directory = checkpointDirectory ?: return
        File(directory, "$id.json").delete()
        File(directory, "$id.before").delete()
        File(directory, "$id.source").delete()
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
        val context = 3
        // Bound quadratic LCS memory. Very large edits retain a compact one-hunk preview.
        if (oldLines.size + newLines.size > MAX_DIFF_LINES ||
            oldLines.size.toLong() * newLines.size.toLong() > MAX_DIFF_CELLS) {
            var prefix = 0
            while (prefix < oldLines.size && prefix < newLines.size && oldLines[prefix] == newLines[prefix]) prefix++
            var suffix = 0
            while (suffix < oldLines.size - prefix && suffix < newLines.size - prefix &&
                oldLines[oldLines.lastIndex - suffix] == newLines[newLines.lastIndex - suffix]) suffix++
            val oldStart = (prefix - context).coerceAtLeast(0)
            val newStart = oldStart
            val oldEnd = (oldLines.size - suffix + context).coerceAtMost(oldLines.size)
            val newEnd = (newLines.size - suffix + context).coerceAtMost(newLines.size)
            val output = StringBuilder("--- before\n+++ proposed\n")
            output.append("@@ -").append(oldStart + 1).append(",").append(oldEnd - oldStart)
                .append(" +").append(newStart + 1).append(",").append(newEnd - newStart).append(" @@\n")
            for (i in oldStart until prefix) output.append(" ").append(oldLines[i]).append('\n')
            for (i in prefix until oldLines.size - suffix) output.append("-").append(oldLines[i]).append('\n')
            for (i in prefix until newLines.size - suffix) output.append("+").append(newLines[i]).append('\n')
            for (i in newLines.size - suffix until newEnd) output.append(" ").append(newLines[i]).append('\n')
            return output.toString().take(MAX_DIFF_CHARS)
        }

        data class Line(val marker: Char, val text: String)
        val lcs = Array(oldLines.size + 1) { IntArray(newLines.size + 1) }
        for (i in oldLines.indices.reversed()) {
            for (j in newLines.indices.reversed()) {
                lcs[i][j] = if (oldLines[i] == newLines[j]) 1 + lcs[i + 1][j + 1]
                    else maxOf(lcs[i + 1][j], lcs[i][j + 1])
            }
        }
        val diff = ArrayList<Line>(oldLines.size + newLines.size)
        var i = 0
        var j = 0
        while (i < oldLines.size || j < newLines.size) {
            when {
                i < oldLines.size && j < newLines.size && oldLines[i] == newLines[j] -> {
                    diff += Line(' ', oldLines[i]); i++; j++
                }
                j < newLines.size && (i == oldLines.size || lcs[i][j + 1] >= lcs[i + 1][j]) -> {
                    diff += Line('+', newLines[j]); j++
                }
                else -> { diff += Line('-', oldLines[i]); i++ }
            }
        }
        val changed = diff.indices.filter { diff[it].marker != ' ' }
        if (changed.isEmpty()) return "--- before\n+++ proposed\n"
        val ranges = mutableListOf<IntRange>()
        var start = (changed.first() - context).coerceAtLeast(0)
        var end = (changed.first() + context + 1).coerceAtMost(diff.size)
        for (index in changed.drop(1)) {
            val nextStart = (index - context).coerceAtLeast(0)
            val nextEnd = (index + context + 1).coerceAtMost(diff.size)
            if (nextStart <= end) end = maxOf(end, nextEnd)
            else { ranges += start until end; start = nextStart; end = nextEnd }
        }
        ranges += start until end

        val output = StringBuilder("--- before\n+++ proposed\n")
        for (range in ranges) {
            val oldStart = 1 + diff.take(range.first).count { it.marker != '+' }
            val newStart = 1 + diff.take(range.first).count { it.marker != '-' }
            val hunk = diff.subList(range.first, range.last + 1)
            val oldCount = hunk.count { it.marker != '+' }
            val newCount = hunk.count { it.marker != '-' }
            output.append("@@ -").append(oldStart).append(",").append(oldCount)
                .append(" +").append(newStart).append(",").append(newCount).append(" @@\n")
            hunk.forEach { output.append(it.marker).append(it.text).append('\n') }
        }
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
        const val INDEX_VERSION = 1
        const val MAX_INDEX_FILE_BYTES = 2 * 1024 * 1024
        const val MAX_TOTAL_INDEX_BYTES = 32L * 1024 * 1024
        const val MAX_SCANNED_FILES = 5000
        const val MAX_TOTAL_SCAN_BYTES = 32L * 1024 * 1024
        const val MAX_PENDING_CHANGES = 10
        const val MAX_UNDO_ENTRIES = 20
        const val MAX_LINE_CHARS = 1000
        const val MAX_DIFF_CHARS = 64 * 1024
        const val MAX_DIFF_LINES = 10_000
        const val MAX_DIFF_CELLS = 250_000
        val HASH = Regex("[a-f0-9]{64}")
        val IGNORED_DIRS = setOf(".git", ".ssh", ".npm", ".gradle", "node_modules", "build", ".idea", ".aws", ".azure", ".config", ".docker", ".gnupg", "keys", "certs", "certificates", "private")
        val BLOCKED_DIRS = IGNORED_DIRS
        val SENSITIVE_NAMES = setOf("id_rsa", "id_ed25519", "credentials", "credentials.json",
            "secrets.json", "local.properties", ".npmrc", ".pypirc", "gradle.properties",
            ".netrc", ".git-credentials", "known_hosts")
    }
}
