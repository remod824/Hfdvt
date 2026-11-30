package com.nexadev.studio.ai

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AiConversationStoreTest {
    private fun messages(text: String) = JSONArray().put(
        JSONObject().put("role", "user").put("content", text)
    )

    @Test fun savesAndLoadsHistoryPerProject() {
        val root = Files.createTempDirectory("nexadev-history-projects")
        val storage = root.resolve("history").toFile()
        val projectA = root.resolve("project-a").toFile().apply { mkdirs() }
        val projectB = root.resolve("project-b").toFile().apply { mkdirs() }
        try {
            val a = AiConversationStore(storage, projectA)
            val b = AiConversationStore(storage, projectB)
            a.save("openai", "model-a", messages("private A"))
            b.save("openai", "model-a", messages("private B"))
            assertEquals("private A", a.load("openai", "model-a")!!.getJSONObject(0).getString("content"))
            assertEquals("private B", b.load("openai", "model-a")!!.getJSONObject(0).getString("content"))
            assertNull(a.load("other-provider", "model-a"))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun uniqueAtomicTempFileDoesNotFollowPredictableTempSymlink() {
        val root = Files.createTempDirectory("nexadev-history-temp")
        val storage = root.resolve("history").toFile()
        val project = root.resolve("project").toFile().apply { mkdirs() }
        val outside = root.resolve("outside").toFile().apply { writeText("unchanged") }
        try {
            val store = AiConversationStore(storage, project)
            store.save("openai", "model-a", messages("first"))
            val dataFile = storage.listFiles()!!.single { it.extension == "json" }
            val planted = java.io.File(storage, dataFile.name + ".tmp")
            Files.createSymbolicLink(planted.toPath(), outside.toPath())
            store.save("openai", "model-a", messages("second"))
            assertEquals("unchanged", outside.readText())
            assertTrue(planted.isSymbolicLink())
            assertEquals("second", store.load("openai", "model-a")!!.getJSONObject(0).getString("content"))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun refusesSymlinkedHistoryFileAndStorageDirectory() {
        val root = Files.createTempDirectory("nexadev-history-links")
        val storage = root.resolve("history").toFile()
        val project = root.resolve("project").toFile().apply { mkdirs() }
        val outside = root.resolve("outside").toFile().apply { writeText("untouched") }
        try {
            val store = AiConversationStore(storage, project)
            store.save("openai", "model-a", messages("first"))
            val dataFile = storage.listFiles()!!.single { it.extension == "json" }
            Files.delete(dataFile.toPath())
            Files.createSymbolicLink(dataFile.toPath(), outside.toPath())
            assertNull(store.load("openai", "model-a"))
            assertTrue(runCatching { store.save("openai", "model-a", messages("overwrite")) }.isFailure)
            assertEquals("untouched", outside.readText())
            Files.delete(dataFile.toPath())
            storage.deleteRecursively()
            Files.createSymbolicLink(storage.toPath(), root.toFile().toPath())
            assertTrue(runCatching { store.save("openai", "model-a", messages("escape")) }.isFailure)
            assertEquals("untouched", outside.readText())
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun malformedOrOversizedHistoryIsIgnored() {
        val root = Files.createTempDirectory("nexadev-history-invalid")
        val storage = root.resolve("history").toFile()
        val project = root.resolve("project").toFile().apply { mkdirs() }
        try {
            val store = AiConversationStore(storage, project)
            store.save("openai", "model-a", messages("valid"))
            val dataFile = storage.listFiles()!!.single { it.extension == "json" }
            dataFile.writeText("{broken")
            assertNull(store.load("openai", "model-a"))
        } finally { root.toFile().deleteRecursively() }
    }

    private fun java.io.File.isSymbolicLink() = Files.isSymbolicLink(toPath())
}
