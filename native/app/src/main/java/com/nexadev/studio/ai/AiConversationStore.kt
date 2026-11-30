package com.nexadev.studio.ai

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.AtomicMoveNotSupportedException
import java.security.MessageDigest

/** Private, bounded per-project AI history. Provider credentials are deliberately never persisted. */
class AiConversationStore(private val directory: File, projectRoot: File) {
    private val lock = Any()
    private val file: File

    init {
        val identity = runCatching { projectRoot.canonicalPath }.getOrElse { projectRoot.absolutePath }
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        file = File(directory, "$digest.json")
    }

    fun load(providerId: String, model: String): JSONArray? = synchronized(lock) {
        if (directory.isSymbolicLink() || file.isSymbolicLink()) return null
        if (!file.exists()) return null
        runCatching {
            require(file.isFile && file.length() in 1..MAX_FILE_BYTES.toLong())
            val root = JSONObject(file.readText(Charsets.UTF_8))
            require(root.optInt("version") == VERSION)
            require(root.optString("providerId") == providerId && root.optString("model") == model)
            val messages = root.getJSONArray("messages")
            validate(messages)
            JSONArray(messages.toString())
        }.getOrNull()
    }

    fun save(providerId: String, model: String, messages: JSONArray) = synchronized(lock) {
        require(PROFILE_ID.matches(providerId))
        require(model.isNotBlank() && model.length <= 256 && model.none { it.isISOControl() })
        validate(messages)
        val payload = JSONObject().put("version", VERSION).put("providerId", providerId)
            .put("model", model).put("messages", JSONArray(messages.toString())).toString()
        require(payload.toByteArray(Charsets.UTF_8).size <= MAX_FILE_BYTES)
        require(!directory.isSymbolicLink() && !file.isSymbolicLink()) {
            "Saved conversation storage must not contain symbolic links"
        }
        directory.mkdirs()
        require(directory.isDirectory && !directory.isSymbolicLink())
        val tempPath = Files.createTempFile(directory.toPath(), "${file.name}.", ".tmp")
        val temp = tempPath.toFile()
        try {
            temp.setReadable(false, false)
            temp.setWritable(false, false)
            temp.setReadable(true, true)
            temp.setWritable(true, true)
            FileOutputStream(temp, false).use { stream ->
                stream.write(payload.toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            try {
                Files.move(tempPath, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tempPath, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(tempPath)
        }
    }

    fun clear() = synchronized(lock) {
        require(!directory.isSymbolicLink() && !file.isSymbolicLink()) {
            "Saved conversation storage must not contain symbolic links"
        }
        if (file.exists()) require(file.delete()) { "Cannot delete saved conversation" }
    }

    private fun File.isSymbolicLink(): Boolean = Files.isSymbolicLink(toPath())

    private fun validate(messages: JSONArray) {
        require(messages.length() in 1..MAX_MESSAGES)
        var total = 0
        for (index in 0 until messages.length()) {
            val item = messages.getJSONObject(index)
            require(item.optString("role") in ALLOWED_ROLES)
            val content = if (item.isNull("content")) "" else item.optString("content")
            total += content.length + item.toString().length
            require(total <= MAX_CONTENT_CHARS)
        }
    }

    companion object {
        private const val VERSION = 1
        private const val MAX_MESSAGES = 80
        private const val MAX_CONTENT_CHARS = 512 * 1024
        private const val MAX_FILE_BYTES = 600 * 1024
        private val PROFILE_ID = Regex("[a-z0-9][a-z0-9._-]{0,47}")
        private val ALLOWED_ROLES = setOf("system", "user", "assistant", "tool")
    }
}
