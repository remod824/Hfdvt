package com.nexadev.studio.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class AiProviderVaultTest {
    @Test fun acceptsHttpsProviderAndPreservesVersionPath() {
        assertEquals("https://api.example.com/v1",
            AiProviderVault.normalizeBaseUrl(" https://API.EXAMPLE.COM/v1/ "))
    }

    @Test fun permitsOnlyLoopbackPlainHttpForLocalGateway() {
        assertEquals("http://127.0.0.1:8787/v1",
            AiProviderVault.normalizeBaseUrl("http://127.0.0.1:8787/v1"))
        assertEquals("http://localhost:8787",
            AiProviderVault.normalizeBaseUrl("http://localhost:8787/"))
        assertNull(AiProviderVault.normalizeBaseUrl("http://api.example.com/v1"))
    }

    @Test fun rejectsCredentialsQueryFragmentAndTraversal() {
        assertNull(AiProviderVault.normalizeBaseUrl("https://user:pass@example.com/v1"))
        assertNull(AiProviderVault.normalizeBaseUrl("https://example.com/v1?token=secret"))
        assertNull(AiProviderVault.normalizeBaseUrl("https://example.com/v1#fragment"))
        assertNull(AiProviderVault.normalizeBaseUrl("https://example.com/v1/../admin"))
    }

    @Test fun refusesToReadOrOverwriteASymlinkedCredentialVault() {
        val context = RuntimeEnvironment.getApplication()
        val vaultFile = java.io.File(context.noBackupFilesDir, "nexadev-ai-providers.bin")
        val outside = java.io.File(context.cacheDir, "provider-vault-target").apply {
            writeText("do-not-touch")
        }
        try {
            Files.deleteIfExists(vaultFile.toPath())
            Files.createSymbolicLink(vaultFile.toPath(), outside.toPath())
            val vault = AiProviderVault(context)
            assertEquals(true, runCatching { vault.profiles() }.isFailure)
            assertEquals(true, runCatching {
                vault.save("test", "Test", "https://api.example.com/v1", "secret")
            }.isFailure)
            assertEquals("do-not-touch", outside.readText())
        } finally {
            Files.deleteIfExists(vaultFile.toPath())
            outside.delete()
        }
    }

    @Test fun rejectsMissingHostAndUnsupportedSchemes() {
        assertNull(AiProviderVault.normalizeBaseUrl("file:///tmp/provider"))
        assertNull(AiProviderVault.normalizeBaseUrl("https:///v1"))
        assertNull(AiProviderVault.normalizeBaseUrl("ftp://example.com"))
    }
}
