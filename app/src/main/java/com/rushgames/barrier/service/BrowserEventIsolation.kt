package com.rushgames.barrier.service

/**
 * Ensures an Accessibility event is inspected only when its active root still
 * belongs to the exact supported package that emitted the event.
 */
object BrowserEventIsolation {
    fun shouldInspectRoot(
        eventPackage: String?,
        rootPackage: String?,
        supportedPackages: Set<String>
    ): Boolean =
        !eventPackage.isNullOrBlank() &&
            eventPackage == rootPackage &&
            eventPackage in supportedPackages
}
