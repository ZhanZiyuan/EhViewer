package com.hippo.ehviewer.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LicenseLinksTest {
    @Test
    fun keepsWebLinksIncludingFragmentsAndQueries() {
        for (url in listOf("https://example.org/project#source", "http://example.org:8080/?v=2", "https://example.org/LICENSE")) {
            assertEquals(url, libraryUrl(" $url "))
        }
    }

    @Test
    fun hidesMissingMalformedAndNonWebLinks() {
        for (url in listOf(null, " ", "LICENSE", "//example.org", "https:///path", "https://bad host", "http://example.org:70000", "https://user@example.org", "file:///tmp", "javascript:void(0)", "git://example.org/repo")) {
            assertNull(url, libraryUrl(url))
        }
    }
}
