package com.rushgames.barrier.filter

import java.net.URI

/**
 * Extracts a real browser address from accessibility-node candidates.
 * Address-bar candidates always outrank page text, preventing links/headings from
 * being mistaken for the current location.
 */
object BrowserUrlExtractor {

    fun normalizeCandidate(rawValue: String): String? {
        val value = rawValue.trim()
            .removePrefix("Search or type URL")
            .removePrefix("Search or enter address")
            .trim()
        if (value.isEmpty() || value.any { it.isWhitespace() }) return null
        if (value.startsWith("chrome://", ignoreCase = true) ||
            value.startsWith("edge://", ignoreCase = true) ||
            value.startsWith("about:", ignoreCase = true) ||
            value.startsWith("javascript:", ignoreCase = true)
        ) return null

        val candidate = if (value.contains("://")) value else "https://$value"
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        val normalizedHost = WebsiteDomainMatcher.normalizeDomain(host) ?: return null
        if (normalizedHost != "localhost" && !normalizedHost.contains('.')) return null
        if (normalizedHost.length > 253) return null

        val path = uri.rawPath.orEmpty().ifEmpty { "" }
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        return "https://$normalizedHost$path$query"
    }

    fun selectBestCandidate(addressBarCandidates: List<String>, fallbackCandidates: List<String>): String? {
        return addressBarCandidates.firstNotNullOfOrNull(::normalizeCandidate)
            ?: fallbackCandidates.firstNotNullOfOrNull(::normalizeCandidate)
    }

    fun isAddressBarViewId(viewId: String?): Boolean {
        val id = viewId?.lowercase().orEmpty()
        return id.contains("url") || id.contains("address") ||
            id.contains("location") || id.contains("omnibox")
    }
}
