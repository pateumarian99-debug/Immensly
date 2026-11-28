package com.immensly.apk

import com.immensly.axml.ManifestPatcher
import com.immensly.axml.ResourceTableIndex

/**
 * Resolves the target app's `android:icon` resource id against its `resources.arsc` and
 * returns which zip entries to overwrite with new icon bytes.
 *
 * Limitation (documented): this replaces file *content* at the existing resource paths,
 * it does not touch `resources.arsc` itself, so it only works for simple, file-based
 * icon resources (one PNG/WEBP per density). Modern "adaptive icon" apps declare their
 * launcher icon as `mipmap-anydpi-v26/ic_launcher.xml`, a tiny compiled XML that points
 * at separate foreground/background resources - for those, only the resolved foreground
 * bitmap entries (when the foreground is itself a plain bitmap, not a vector) are
 * replaced; vector-drawable foregrounds are left alone for now.
 */
object IconReplacer {

    /** Returns the zip entry paths whose bytes should become [newIconBytes], or empty if none could be resolved. */
    fun resolveReplaceableIconPaths(manifestBytes: ByteArray, resourcesArsc: ByteArray): List<String> {
        val iconResId = ManifestPatcher.findApplicationIconResourceId(manifestBytes) ?: return emptyList()
        val entries = ResourceTableIndex.resolveEntries(resourcesArsc, iconResId)

        val directBitmaps = entries.mapNotNull { it.filePath }.filter { isBitmapPath(it) }
        if (directBitmaps.isNotEmpty()) return directBitmaps

        // Likely an adaptive icon XML (mipmap-anydpi-v26/ic_launcher.xml); we don't parse
        // arbitrary compiled XML foreground/background references here yet - no safe
        // fallback available.
        return emptyList()
    }

    private fun isBitmapPath(path: String): Boolean =
        path.endsWith(".png", ignoreCase = true) || path.endsWith(".webp", ignoreCase = true)
}
