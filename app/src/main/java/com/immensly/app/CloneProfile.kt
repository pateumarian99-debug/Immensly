package com.immensly.app

/**
 * A saved clone configuration for a given source app, keyed by [sourcePackageName].
 *
 * Lets a user re-apply the exact same set of clone options (permissions removed,
 * hooks enabled, custom icon, etc.) after the source app has been updated to a
 * newer APK, without re-entering every toggle from scratch.
 */
data class CloneProfile(
    val sourcePackageName: String,
    val label: String,
    val permissionsToRemove: Set<String> = emptySet(),
    val componentsToRemove: Set<String> = emptySet(),
    val hooks: HookUiOptions = HookUiOptions(),
    val hasIcon: Boolean = false,
    val savedAt: Long = System.currentTimeMillis(),
    /** Optional free-text label, e.g. "Work", "Gaming", "Burner" - shown as a colored badge and searchable. */
    val tag: String? = null,
    /** 0xAARRGGBB; null means "no color picked, use a neutral default". */
    val tagColor: Long? = null,
)
