package com.nexadev.studio.ai

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class AiWorkspaceToolsTest {
    @Test fun writeRequiresApprovalAndCanBeUndone() {
        val root = Files.createTempDirectory("nexadev-workspace").toFile()
        try {
            val file = root.resolve("src/main.kt").apply { parentFile.mkdirs(); writeText("old") }
            val tools = AiWorkspaceTools(root)
            val proposal = tools.proposeWrite("src/main.kt", "new")
            assertEquals("old", file.readText())
            assertTrue(proposal.diff.contains("-old"))
            val applied = tools.approve(proposal.id)
            assertEquals("new", file.readText())
            tools.undo(applied)
            assertEquals("old", file.readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun rejectsTraversalAndSymlinkEscape() {
        val root = Files.createTempDirectory("nexadev-workspace").toFile()
        val outside = Files.createTempDirectory("nexadev-outside").toFile()
        try {
            val tools = AiWorkspaceTools(root)
            assertThrows(IllegalArgumentException::class.java) { tools.readFile("../outside.txt") }
            val link = root.resolve("escape")
            Files.createSymbolicLink(link.toPath(), outside.toPath())
            assertThrows(IllegalArgumentException::class.java) { tools.proposeWrite("escape/pwn.txt", "x") }
            assertFalse(outside.resolve("pwn.txt").exists())
        } finally { root.deleteRecursively(); outside.deleteRecursively() }
    }

    @Test fun detectsConcurrentEditsBeforeApprovalAndUndo() {
        val root = Files.createTempDirectory("nexadev-workspace").toFile()
        try {
            val file = root.resolve("file.txt").apply { writeText("initial") }
            val tools = AiWorkspaceTools(root)
            val proposal = tools.proposeWrite("file.txt", "proposed")
            file.writeText("external")
            assertThrows(IllegalArgumentException::class.java) { tools.approve(proposal.id) }
            assertEquals("external", file.readText())
            val next = tools.proposeWrite("file.txt", "tool")
            val applied = tools.approve(next.id)
            file.writeText("newer")
            assertThrows(IllegalArgumentException::class.java) { tools.undo(applied) }
            assertEquals("newer", file.readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun refusesSensitiveFilesAndDoesNotIndexThem() {
        val root = Files.createTempDirectory("nexadev-workspace").toFile()
        try {
            root.resolve(".env").writeText("API_KEY=secret")
            root.resolve("config.json").writeText("visible marker")
            val tools = AiWorkspaceTools(root)
            assertThrows(IllegalArgumentException::class.java) { tools.readFile(".env") }
            assertThrows(IllegalArgumentException::class.java) {
                tools.proposeWrite(".env", "API_KEY=replaced")
            }
            assertTrue(tools.searchFiles("secret").isEmpty())
            assertEquals(1, tools.searchFiles("visible").size)
        } finally { root.deleteRecursively() }
    }

    @Test fun searchSkipsSymlinkedFiles() {
        val root = Files.createTempDirectory("nexadev-workspace").toFile()
        val outside = Files.createTempFile("nexadev-secret", ".txt").toFile()
        try {
            outside.writeText("external marker")
            Files.createSymbolicLink(root.resolve("external.txt").toPath(), outside.toPath())
            val tools = AiWorkspaceTools(root)
            assertTrue(tools.searchFiles("external marker").isEmpty())
        } finally { root.deleteRecursively(); outside.delete() }
    }

    @Test fun searchReturnsWorkspaceRelativeMatches() {
        val root = Files.createTempDirectory("nexadev-workspace").toFile()
        try {
            root.resolve("src").mkdirs()
            root.resolve("src/App.kt").writeText("fun main() = Unit\n// marker")
            val results = AiWorkspaceTools(root).searchFiles("marker")
            assertEquals(1, results.size)
            assertEquals("src/App.kt", results.single().path)
            assertEquals(2, results.single().line)
        } finally { root.deleteRecursively() }
    }

    @Test fun refusesPrivateDirectoriesAndSecretLikeNames() {
        val root = Files.createTempDirectory("nexadev-workspace").toFile()
        try {
            root.resolve(".ssh").mkdirs()
            root.resolve(".ssh/config").writeText("private")
            root.resolve(".aws").mkdirs()
            root.resolve(".aws/credentials").writeText("private")
            root.resolve("service-token.txt").writeText("private")
            root.resolve("oauth-credential.json").writeText("private")
            root.resolve("secrets").mkdirs()
            root.resolve("secrets/config.json").writeText("nested secret")
            root.resolve("config/credentials").mkdirs()
            root.resolve("config/credentials/provider.json").writeText("nested credential")
            root.resolve("keys").mkdirs()
            root.resolve("keys/config.txt").writeText("private key material")
            val tools = AiWorkspaceTools(root)
            for (path in listOf(".ssh/config", ".aws/credentials")) {
                assertThrows(IllegalArgumentException::class.java) { tools.readFile(path) }
                assertThrows(IllegalArgumentException::class.java) { tools.proposeWrite(path, "changed") }
            }
            for (path in listOf("service-token.txt", "oauth-credential.json", "secrets/config.json", "config/credentials/provider.json", "keys/config.txt")) {
                assertThrows(IllegalArgumentException::class.java) { tools.readFile(path) }
                assertThrows(IllegalArgumentException::class.java) { tools.proposeWrite(path, "changed") }
            }
            assertTrue(tools.searchFiles("private").isEmpty())
            assertTrue(tools.searchFiles("nested").isEmpty())
            assertTrue(tools.listProjectFiles(100).none { it.path.startsWith("secrets/") || it.path.contains("credentials/") || it.path.startsWith("keys/") })
            assertTrue(tools.searchSymbols("config").isEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun exactPatchIsStagedAndRejectsAmbiguousMatches() {
        val root = Files.createTempDirectory("nexadev-workspace-patch").toFile()
        try {
            val file = root.resolve("src/main.kt").apply { parentFile.mkdirs(); writeText("fun old() = 1\nfun keep() = 2\n") }
            val tools = AiWorkspaceTools(root)
            val proposal = tools.proposePatch("src/main.kt", "fun old() = 1", "fun fresh() = 3")
            assertEquals("fun old() = 1\nfun keep() = 2\n", file.readText())
            assertTrue(proposal.diff.contains("-fun old() = 1"))
            assertTrue(proposal.diff.contains("@@ -"))
            assertTrue(proposal.diff.contains("fun keep() = 2"))
            tools.approve(proposal.id)
            assertEquals("fun fresh() = 3\nfun keep() = 2\n", file.readText())
            assertThrows(IllegalArgumentException::class.java) {
                tools.proposePatch("src/main.kt", "fun", "changed")
            }
            assertEquals("fun fresh() = 3\nfun keep() = 2\n", file.readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun moveRequiresApprovalAndUndoRestoresSourceAfterRestart() {
        val root = Files.createTempDirectory("nexadev-workspace-move").toFile()
        val storage = Files.createTempDirectory("nexadev-move-checkpoints").toFile()
        try {
            val source = root.resolve("src/Old.kt").apply { parentFile.mkdirs(); writeText("class Old") }
            val destination = root.resolve("lib/New.kt")
            val first = AiWorkspaceTools(root, storage)
            val proposal = first.proposeMove("src/Old.kt", "lib/New.kt")
            assertTrue(source.exists())
            assertFalse(destination.exists())
            val id = first.approve(proposal.id)
            assertFalse(source.exists())
            assertEquals("class Old", destination.readText())
            val reopened = AiWorkspaceTools(root, storage)
            assertEquals(listOf(id), reopened.undoIds())
            reopened.undo(id)
            assertEquals("class Old", source.readText())
            assertFalse(destination.exists())
        } finally {
            root.deleteRecursively()
            storage.deleteRecursively()
        }
    }

    @Test fun failedApprovalKeepsProposalAvailableForSafeRetry() {
        val root = Files.createTempDirectory("nexadev-workspace").toFile()
        try {
            val file = root.resolve("app.txt").apply { writeText("before") }
            val tools = AiWorkspaceTools(root)
            val proposal = tools.proposeWrite("app.txt", "after")
            file.writeText("external")
            assertThrows(IllegalArgumentException::class.java) { tools.approve(proposal.id) }
            assertEquals("external", file.readText())
            file.writeText("before")
            val applied = tools.approve(proposal.id)
            assertEquals("after", file.readText())
            tools.undo(applied)
            assertEquals("before", file.readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun multipleFileChangesCanBeReviewedIndependently() {
        val root = Files.createTempDirectory("nexadev-workspace").toFile()
        try {
            val first = root.resolve("src/First.kt").apply { parentFile.mkdirs(); writeText("old first") }
            val second = root.resolve("src/Second.kt").apply { writeText("old second") }
            val tools = AiWorkspaceTools(root)
            val firstProposal = tools.proposeWrite("src/First.kt", "new first")
            val secondProposal = tools.proposeWrite("src/Second.kt", "new second")

            val applied = tools.approve(firstProposal.id)
            tools.discard(secondProposal.id)

            assertEquals("new first", first.readText())
            assertEquals("old second", second.readText())
            tools.undo(applied)
            assertEquals("old first", first.readText())
            assertEquals("old second", second.readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun projectInventoryIsBoundedAndExcludesSecretsAndGeneratedDirectories() {
        val root = Files.createTempDirectory("nexadev-workspace").toFile()
        try {
            root.resolve("src").mkdirs()
            root.resolve("src/Main.kt").writeText("fun main() = Unit")
            root.resolve(".env").writeText("TOKEN=do-not-list")
            root.resolve("src/service-token.txt").writeText("do-not-list")
            root.resolve("build").mkdirs()
            root.resolve("build/generated.kt").writeText("generated")
            val tools = AiWorkspaceTools(root)
            val files = tools.listProjectFiles(1)
            assertEquals(1, files.size)
            assertEquals("src/Main.kt", files.single().path)
            assertTrue(tools.listProjectFiles(100).none { it.path.contains("token", ignoreCase = true) || it.path.startsWith("build/") })
            assertThrows(IllegalArgumentException::class.java) { tools.listProjectFiles(0) }
        } finally { root.deleteRecursively() }
    }
    @Test fun approvedChangesSurviveWorkspaceRecreationAndCanBeUndone() {
        val root = Files.createTempDirectory("nexadev-workspace-checkpoints").toFile()
        val privateStore = Files.createTempDirectory("nexadev-checkpoints").toFile()
        try {
            val file = root.resolve("src/main.kt").apply { parentFile.mkdirs(); writeText("before") }
            val first = AiWorkspaceTools(root, privateStore)
            val proposal = first.proposeWrite("src/main.kt", "after")
            val id = first.approve(proposal.id)
            assertEquals("after", file.readText())

            val reopened = AiWorkspaceTools(root, privateStore)
            assertEquals(listOf(id), reopened.undoIds())
            reopened.undo(id)
            assertEquals("before", file.readText())
            assertTrue(reopened.undoIds().isEmpty())
        } finally {
            root.deleteRecursively()
            privateStore.deleteRecursively()
        }
    }

    @Test fun createdFileCheckpointSurvivesRestartAndUndoRemovesIt() {
        val root = Files.createTempDirectory("nexadev-workspace-created").toFile()
        val privateStore = Files.createTempDirectory("nexadev-checkpoints").toFile()
        try {
            val first = AiWorkspaceTools(root, privateStore)
            val proposal = first.proposeWrite("new.txt", "created")
            val id = first.approve(proposal.id)
            assertTrue(root.resolve("new.txt").exists())
            AiWorkspaceTools(root, privateStore).undo(id)
            assertFalse(root.resolve("new.txt").exists())
        } finally {
            root.deleteRecursively()
            privateStore.deleteRecursively()
        }
    }

    @Test fun projectIndexPersistsAndDropsChangedOrSensitiveFiles() {
        val root = Files.createTempDirectory("nexadev-workspace-index").toFile()
        val storage = Files.createTempDirectory("nexadev-index-storage").toFile()
        try {
            root.resolve("src").mkdirs()
            root.resolve("src/Main.kt").writeText("class Main")
            root.resolve("service-token.txt").writeText("must not index")
            val first = AiWorkspaceTools(root, indexStorage = storage)
            assertEquals(1, first.listProjectFiles(100).size)
            assertEquals(1, first.refreshProjectIndex())
            val indexFile = storage.listFiles()!!.single()
            assertTrue(indexFile.isFile)
            val reopened = AiWorkspaceTools(root, indexStorage = storage)
            assertEquals(listOf("src/Main.kt"), reopened.listProjectFiles(100).map { it.path })
            root.resolve("src/Main.kt").writeText("class Changed")
            reopened.refreshProjectIndex()
            assertEquals(1, reopened.searchFiles("Changed").size)
        } finally {
            root.deleteRecursively()
            storage.deleteRecursively()
        }
    }

    @Test fun boundedSymbolSearchFindsDeclarationsWithoutReadingSecrets() {
        val root = Files.createTempDirectory("nexadev-symbols").toFile()
        try {
            root.resolve("src").mkdirs()
            root.resolve("src/Users.kt").writeText("data class UserRepository\nfun loadUser() = Unit\n")
            root.resolve("src/client.ts").writeText("export function createClient() {}\nconst useUser = () => Unit\n")
            root.resolve("src/readme.txt").writeText("class UserInDocumentation")
            root.resolve(".env").writeText("class UserSecret\n")
            val tools = AiWorkspaceTools(root)
            val symbols = tools.searchSymbols("user")
            assertEquals(3, symbols.size)
            assertTrue(symbols.any { it.name == "UserRepository" && it.path == "src/Users.kt" && it.line == 1 })
            assertTrue(symbols.any { it.name == "loadUser" && it.kind == "function" })
            assertTrue(symbols.any { it.name == "useUser" && it.path == "src/client.ts" })
            assertTrue(tools.searchSymbols("client", 1).size <= 1)
            assertThrows(IllegalArgumentException::class.java) { tools.searchSymbols("") }
            assertThrows(IllegalArgumentException::class.java) { tools.searchSymbols("x", 201) }
        } finally { root.deleteRecursively() }
    }



    @Test fun diffPreviewCreatesSeparateHunksForFarApartEdits() {
        val root = Files.createTempDirectory("nexadev-multihunk-diff").toFile()
        try {
            val original = (1..30).map { "line $it" }.joinToString("\\n")
            root.resolve("file.txt").writeText(original)
            val replacement = (1..30).map {
                when (it) {
                    2 -> "changed two"
                    29 -> "changed twenty nine"
                    else -> "line $it"
                }
            }.joinToString("\\n")
            val proposal = AiWorkspaceTools(root).proposeWrite("file.txt", replacement)
            assertEquals(2, Regex("@@ -").findAll(proposal.diff).count())
            assertTrue(proposal.diff.contains("-line 2"))
            assertTrue(proposal.diff.contains("+changed two"))
            assertTrue(proposal.diff.contains("-line 29"))
            assertTrue(proposal.diff.contains("+changed twenty nine"))
        } finally { root.deleteRecursively() }
    }


}
