package com.nexadev.studio.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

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

    @Test fun rejectsMissingHostAndUnsupportedSchemes() {
        assertNull(AiProviderVault.normalizeBaseUrl("file:///tmp/provider"))
        assertNull(AiProviderVault.normalizeBaseUrl("https:///v1"))
        assertNull(AiProviderVault.normalizeBaseUrl("ftp://example.com"))
    }
}
