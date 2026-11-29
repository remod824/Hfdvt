package com.nexadev.studio.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreviewPanelTest {
    @Test fun buildsOnlyLocalhostPreviewUrlsForValidPorts() {
        assertEquals("http://localhost:5173", previewUrlForPort("5173"))
        assertEquals("http://localhost:65535", previewUrlForPort("65535"))
    }

    @Test fun desktopViewportUsesARealDesktopUserAgent() {
        val mobile = "Mozilla/5.0 (Linux; Android 16; Device) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"
        val desktop = desktopPreviewUserAgent(mobile)
        assertEquals(true, desktop.contains("(X11; Linux x86_64)"))
        assertEquals(true, desktop.contains("Chrome/131.0.0.0"))
        assertEquals(false, desktop.contains("Mobile"))
    }

    @Test fun preservesUnknownUserAgentWhenChromeVersionCannotBeRead() {
        assertEquals("Custom UA", desktopPreviewUserAgent("Custom UA"))
    }

    @Test fun rejectsInvalidOrPrivilegedPorts() {
        for (port in listOf("", "80", "443", "1023", "65536", "-1", "abc", "5 173")) {
            assertNull(previewUrlForPort(port))
        }
    }
}
