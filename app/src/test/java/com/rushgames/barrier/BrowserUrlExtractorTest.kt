package com.rushgames.barrier

import com.rushgames.barrier.filter.BrowserUrlExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserUrlExtractorTest {

    @Test
    fun normalizesBareHostsAndFullUrls() {
        assertEquals("https://example.com", BrowserUrlExtractor.normalizeCandidate("example.com"))
        assertEquals("https://example.com/path?q=1", BrowserUrlExtractor.normalizeCandidate("https://Example.com/path?q=1"))
    }

    @Test
    fun rejectsBrowserInternalPagesAndNonUrlText() {
        assertEquals(null, BrowserUrlExtractor.normalizeCandidate("chrome://settings"))
        assertEquals(null, BrowserUrlExtractor.normalizeCandidate("Search the web"))
        assertEquals(null, BrowserUrlExtractor.normalizeCandidate("Welcome to example.com"))
    }

    @Test
    fun prefersAddressBarOverPageLinks() {
        assertEquals(
            "https://current.example",
            BrowserUrlExtractor.selectBestCandidate(
                addressBarCandidates = listOf("current.example"),
                fallbackCandidates = listOf("https://page-link.example")
            )
        )
    }

    @Test
    fun recognizesCommonAddressBarResourceIds() {
        assertTrue(BrowserUrlExtractor.isAddressBarViewId("com.android.chrome:id/url_bar"))
        assertTrue(BrowserUrlExtractor.isAddressBarViewId("com.microsoft.emmx:id/location_bar"))
        assertFalse(BrowserUrlExtractor.isAddressBarViewId("com.example:id/page_title"))
    }
}
