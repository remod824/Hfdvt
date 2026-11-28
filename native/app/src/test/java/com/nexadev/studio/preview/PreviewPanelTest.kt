package com.nexadev.studio.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreviewPanelTest {
    @Test fun buildsOnlyLocalhostPreviewUrlsForValidPorts() {
        assertEquals("http://localhost:5173", previewUrlForPort("5173"))
        assertEquals("http://localhost:65535", previewUrlForPort("65535"))
    }

    @Test fun rejectsInvalidOrPrivilegedPorts() {
        for (port in listOf("", "80", "443", "1023", "65536", "-1", "abc", "5 173")) {
            assertNull(previewUrlForPort(port))
        }
    }
}
