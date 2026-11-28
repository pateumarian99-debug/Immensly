package com.immensly.apk

import com.immensly.axml.ManifestPatcher

/**
 * Builds a plain-text, human-readable record of every modification a [CloneRequest]
 * makes to a source APK: package rename, permissions/components dropped, icon swap,
 * and exactly which hooks were injected with what parameters.
 *
 * This exists so a clone's owner (or anyone they share it with) can see precisely what
 * was changed instead of having to trust or reverse-engineer the result - Immensly never
 * hides what it did to an app.
 */
object TransparencyReport {

    fun generate(
        sourcePackageName: String,
        sourceLabel: String,
        request: CloneRequest,
    ): String = buildString {
        appendLine("Immensly clone transparency report")
        appendLine("===================================")
        appendLine()
        appendLine("Source app:   $sourceLabel ($sourcePackageName)")
        appendLine("Clone app:    ${request.newAppLabel ?: sourceLabel} (${request.newPackageName})")
        appendLine("Clone id:     ${request.cloneId}")
        appendLine()

        appendLine("Icon")
        appendLine("----")
        appendLine(if (request.newIconBytes != null) "Launcher icon replaced with a custom image." else "Unchanged (original app icon kept).")
        appendLine()

        appendLine("Permissions removed (${request.permissionsToRemove.size})")
        appendLine("---------------------------------")
        if (request.permissionsToRemove.isEmpty()) {
            appendLine("None.")
        } else {
            for (permission in request.permissionsToRemove.sorted()) appendLine("- $permission")
        }
        appendLine()

        appendLine("Components removed (${request.componentsToRemove.size})")
        appendLine("---------------------------------")
        if (request.componentsToRemove.isEmpty()) {
            appendLine("None.")
        } else {
            for (component in request.componentsToRemove.sorted()) appendLine("- $component")
        }
        appendLine()

        appendLine("Behavior hooks")
        appendLine("--------------")
        val hooks = request.hooks
        if (hooks == null) {
            appendLine("None. The clone runs the original app's own code, unmodified, under a new package name.")
        } else {
            appendLine("Immensly injected its own hook code (one extra Application class, running alongside the")
            appendLine("original app's own unmodified code) to provide:")
            if (hooks.appLock) appendLine("- App lock: a PIN prompt gates launch of the clone.")
            if (hooks.incognitoWipe) appendLine("- Incognito mode: the clone's private data directory is wiped when it's closed.")
            if (hooks.blockScreenshots) appendLine("- Screenshot/screen-recording block (FLAG_SECURE) on every window.")
            if (hooks.forceDarkMode) appendLine("- Forced dark mode (uiMode override), regardless of system theme.")
            if (hooks.localeTag != null) appendLine("- Locale override: the app always sees locale \"${hooks.localeTag}\".")
            if (hooks.timeZoneId != null) appendLine("- Time zone override: the app always sees time zone \"${hooks.timeZoneId}\".")
            if (hooks.proxyHost != null && hooks.proxyPort != null) {
                val kind = if (hooks.proxyType == ManifestPatcher.ProxyKind.SOCKS) "SOCKS" else "HTTP"
                appendLine("- Network proxy: the app's own java.net traffic is routed through $kind ${hooks.proxyHost}:${hooks.proxyPort}.")
            }
            if (hooks.spoofIdentifiers) {
                appendLine(
                    "- Device-identifier spoofing: calls the app makes to read IMEI/Android ID/MAC address/serial " +
                        "number are redirected (inside the app's own dex) to fixed, fake values unique to this clone.",
                )
            }
            if (hooks.fakeLocation) {
                val coords = if (hooks.fakeLatitude != null && hooks.fakeLongitude != null) {
                    "fixed coordinates ${hooks.fakeLatitude}, ${hooks.fakeLongitude}"
                } else {
                    "a fixed coordinate derived from this clone's package name"
                }
                appendLine("- Fake GPS location: the app's location requests are redirected (inside the app's own dex) to $coords.")
            }
            if (hooks.notifChannelIsolation) {
                appendLine(
                    "- Notification channel isolation: notification channels/groups this app creates are redirected " +
                        "(inside the app's own dex) to prefix their display name with this clone's own app label.",
                )
            }
        }
        appendLine()
        appendLine("Everything else about the original app - its own code, assets, and remaining permissions - is unmodified.")
    }
}
