package com.nexadev.studio.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Provider credentials are encrypted at rest; plaintext keys never enter the Linux workspace. */
data class AiProviderProfile(
    val id: String,
    val name: String,
    val baseUrl: String,
)

class AiProviderVault(context: Context) {
    private val file = File(context.noBackupFilesDir, "nexadev-ai-providers.bin")
    private val lock = Any()

    fun profiles(): List<AiProviderProfile> = synchronized(lock) {
        readAll().map { AiProviderProfile(it.id, it.name, it.baseUrl) }.sortedBy { it.name.lowercase() }
    }

    fun save(id: String, name: String, baseUrl: String, apiKey: String): Boolean = synchronized(lock) {
        val normalizedId = id.trim().lowercase()
        val normalizedName = name.trim()
        val normalizedUrl = normalizeBaseUrl(baseUrl) ?: return false
        if (!ID.matches(normalizedId) || normalizedName.isBlank() || normalizedName.length > 64 ||
            normalizedName.any { it.isISOControl() } || apiKey.isBlank() || apiKey.length > 8192 ||
            apiKey.any { it.isISOControl() }) return false
        val current = readAll().filterNot { it.id == normalizedId }.toMutableList()
        current += Entry(normalizedId, normalizedName, normalizedUrl, apiKey)
        writeAll(current)
        true
    }

    fun apiKeyFor(id: String): String? = synchronized(lock) {
        readAll().firstOrNull { it.id == id.trim().lowercase() }?.apiKey
    }

    fun delete(id: String) = synchronized(lock) {
        writeAll(readAll().filterNot { it.id == id.trim().lowercase() })
    }

    private data class Entry(val id: String, val name: String, val baseUrl: String, val apiKey: String)

    private fun readAll(): List<Entry> {
        require(!Files.isSymbolicLink(file.toPath())) {
            "Saved AI provider vault must not be a symbolic link"
        }
        if (!file.exists()) return emptyList()
        require(file.isFile && file.length() in (IV_BYTES + 1).toLong()..MAX_VAULT_BYTES.toLong()) {
            "Saved AI provider vault has an invalid size; refusing to overwrite it"
        }
        try {
            val raw = file.readBytes()
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, raw, 0, IV_BYTES))
            }
            val json = JSONArray(cipher.doFinal(raw, IV_BYTES, raw.size - IV_BYTES).decodeToString())
            require(json.length() <= MAX_PROVIDERS) { "Too many saved AI providers" }
            val entries = buildList {
                for (i in 0 until json.length()) {
                    val item = json.getJSONObject(i)
                    val id = item.getString("id")
                    val name = item.getString("name")
                    val baseUrl = normalizeBaseUrl(item.getString("baseUrl"))
                    val apiKey = item.getString("apiKey")
                    require(ID.matches(id) && name.isNotBlank() && name.length <= 64 &&
                        name.none { it.isISOControl() } && baseUrl != null &&
                        apiKey.isNotBlank() && apiKey.length <= 8192 && apiKey.none { it.isISOControl() }) {
                        "Saved AI provider entry is invalid"
                    }
                    add(Entry(id, name, baseUrl!!, apiKey))
                }
            }
            require(entries.map { it.id }.distinct().size == entries.size) { "Duplicate AI provider entries" }
            return entries
        } catch (failure: Exception) {
            throw IllegalStateException(
                "Saved AI provider credentials could not be read; refusing to overwrite the vault",
                failure,
            )
        }
    }

    private fun writeAll(entries: List<Entry>) {
        require(entries.size <= MAX_PROVIDERS) { "Too many AI provider profiles" }
        val json = JSONArray()
        entries.forEach { entry ->
            json.put(JSONObject().put("id", entry.id).put("name", entry.name)
                .put("baseUrl", entry.baseUrl).put("apiKey", entry.apiKey))
        }
        val payload = json.toString().encodeToByteArray()
        require(payload.size <= MAX_VAULT_BYTES - IV_BYTES) { "AI provider vault is too large" }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.iv + cipher.doFinal(payload)
        require(!Files.isSymbolicLink(file.toPath())) {
            "Saved AI provider vault must not be a symbolic link"
        }
        val parent = requireNotNull(file.parentFile)
        val temp = Files.createTempFile(parent.toPath(), "${file.name}.", ".tmp").toFile()
        try {
            temp.writeBytes(encrypted)
            temp.setReadable(false, false)
            temp.setWritable(false, false)
            temp.setReadable(true, true)
            temp.setWritable(true, true)
            try {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temp.delete()
        }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
    }

    companion object {
        private val ID = Regex("[a-z0-9][a-z0-9._-]{0,47}")
        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "com.nexadev.studio.ai.providers"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val MAX_PROVIDERS = 50
        private const val MAX_VAULT_BYTES = 1024 * 1024

        /** Only HTTPS endpoints are accepted, except loopback for an on-device gateway. */
        fun normalizeBaseUrl(value: String): String? = runCatching {
            val uri = URI(value.trim())
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase() ?: return null
            val loopback = host == "localhost" || host == "127.0.0.1" || host == "::1"
            if ((scheme != "https" && !(scheme == "http" && loopback)) ||
                uri.userInfo != null || uri.query != null || uri.fragment != null ||
                uri.rawPath?.contains("..") == true || uri.port !in -1..65535) return null
            val path = (uri.rawPath ?: "").trimEnd('/')
            URI(scheme, null, host, uri.port, path, null, null).toASCIIString().trimEnd('/')
        }.getOrNull()
    }
}
