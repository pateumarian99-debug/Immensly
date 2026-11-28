package com.immensly.apk

import com.immensly.axml.ManifestPatcher
import com.immensly.signing.ApkSigningHelper
import com.immensly.signing.KeystoreManager
import java.io.File
import java.util.zip.ZipFile

/** Everything needed to turn one source APK into one installable clone. */
data class CloneRequest(
    val sourceApk: File,
    val newPackageName: String,
    val newAppLabel: String? = null,
    val permissionsToRemove: Set<String> = emptySet(),
    /** Unique per clone, e.g. a short random/incrementing id, to avoid provider authority collisions. */
    val cloneId: String,
)

object ApkCloner {
    private const val MANIFEST_ENTRY = "AndroidManifest.xml"

    /**
     * Produces a signed, installable clone APK at [outputApk].
     * [keystoreFile] is the single signing identity reused for every clone this app builds.
     */
    fun clone(request: CloneRequest, outputApk: File, keystoreFile: File) {
        val originalManifestBytes = ZipFile(request.sourceApk).use { zip ->
            val entry = zip.getEntry(MANIFEST_ENTRY) ?: error("source APK has no AndroidManifest.xml")
            zip.getInputStream(entry).use { it.readBytes() }
        }

        val patchedManifest = ManifestPatcher.patch(
            originalManifestBytes,
            ManifestPatcher.Options(
                newPackageName = request.newPackageName,
                newAppLabel = request.newAppLabel,
                permissionsToRemove = request.permissionsToRemove,
                authoritySuffix = request.cloneId,
            ),
        )

        val unsignedApk = File.createTempFile("immensly-unsigned", ".apk", outputApk.parentFile)
        try {
            ApkZipRewriter.rewrite(
                sourceApk = request.sourceApk,
                outputApk = unsignedApk,
                replacements = mapOf(MANIFEST_ENTRY to patchedManifest),
            )

            val identity = KeystoreManager.loadOrCreate(keystoreFile)
            ApkSigningHelper.sign(unsignedApk, outputApk, identity)
        } finally {
            unsignedApk.delete()
        }
    }
}
