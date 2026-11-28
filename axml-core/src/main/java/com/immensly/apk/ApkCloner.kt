package com.immensly.apk

import com.immensly.axml.ManifestPatcher
import com.immensly.dex.FakeLocationRedirector
import com.immensly.dex.IdentitySpoofRedirector
import com.immensly.dex.NotificationChannelRedirector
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
    val componentsToRemove: Set<String> = emptySet(),
    /** Unique per clone, e.g. a short random/incrementing id, to avoid provider authority collisions. */
    val cloneId: String,
    /** Raw bytes of a replacement launcher icon (PNG/WEBP). See [IconReplacer] for support limits. */
    val newIconBytes: ByteArray? = null,
    /** Non-null to inject the prebuilt `com.immensly.hook` dex (app lock, locale spoof, etc). */
    val hooks: ManifestPatcher.HookOptions? = null,
    /** Other split APKs (density/ABI/locale config splits, feature splits) belonging to
     *  [sourceApk]'s install, merged in via [SplitApkMerger] before cloning. See its docs
     *  for what merging a split does and does not cover. */
    val additionalSplitApks: List<File> = emptyList(),
)

object ApkCloner {
    private const val MANIFEST_ENTRY = "AndroidManifest.xml"
    private const val RESOURCES_ENTRY = "resources.arsc"
    private const val HOOK_DEX_RESOURCE = "/com/immensly/apk/immensly_hook.dex"

    /**
     * Produces a signed, installable clone APK at [outputApk].
     * [keystoreFile] is the single signing identity reused for every clone this app builds.
     */
    fun clone(request: CloneRequest, outputApk: File, keystoreFile: File) {
        val mergedSourceApk = SplitApkMerger.merge(request.sourceApk, request.additionalSplitApks)
        try {
            cloneFromSingleApk(request, mergedSourceApk, outputApk, keystoreFile)
        } finally {
            if (mergedSourceApk != request.sourceApk) mergedSourceApk.delete()
        }
    }

    private fun cloneFromSingleApk(request: CloneRequest, sourceApk: File, outputApk: File, keystoreFile: File) {
        val originalManifestBytes: ByteArray
        val resourcesArsc: ByteArray?
        val existingDexNames: MutableSet<String> = mutableSetOf()
        val existingDexBytes: MutableMap<String, ByteArray> = mutableMapOf()
        val requiresDexRewrite = request.hooks?.spoofIdentifiers == true || request.hooks?.fakeLocation == true ||
            request.hooks?.notifChannelIsolation == true
        ZipFile(sourceApk).use { zip ->
            val manifestEntry = zip.getEntry(MANIFEST_ENTRY) ?: error("source APK has no AndroidManifest.xml")
            originalManifestBytes = zip.getInputStream(manifestEntry).use { it.readBytes() }
            resourcesArsc = zip.getEntry(RESOURCES_ENTRY)?.let { zip.getInputStream(it).use { s -> s.readBytes() } }
            zip.entries().asSequence().forEach { entry ->
                if (entry.name.matches(Regex("classes\\d*\\.dex"))) {
                    existingDexNames += entry.name
                    if (requiresDexRewrite) {
                        existingDexBytes[entry.name] = zip.getInputStream(entry).use { it.readBytes() }
                    }
                }
            }
        }

        val patchedManifest = ManifestPatcher.patch(
            originalManifestBytes,
            ManifestPatcher.Options(
                newPackageName = request.newPackageName,
                newAppLabel = request.newAppLabel,
                permissionsToRemove = request.permissionsToRemove,
                componentsToRemove = request.componentsToRemove,
                authoritySuffix = request.cloneId,
                hooks = request.hooks,
            ),
        )

        val replacements = mutableMapOf(MANIFEST_ENTRY to patchedManifest)
        if (request.newIconBytes != null && resourcesArsc != null) {
            val iconPaths = IconReplacer.resolveReplaceableIconPaths(originalManifestBytes, resourcesArsc)
            for (path in iconPaths) replacements[path] = request.newIconBytes
        }
        if (request.hooks != null) {
            replacements[nextFreeDexName(existingDexNames)] = loadHookDex()
        }
        if (requiresDexRewrite) {
            for ((name, bytes) in existingDexBytes) {
                var patched = bytes
                if (request.hooks?.spoofIdentifiers == true) patched = IdentitySpoofRedirector.redirect(patched)
                if (request.hooks?.fakeLocation == true) patched = FakeLocationRedirector.redirect(patched)
                if (request.hooks?.notifChannelIsolation == true) patched = NotificationChannelRedirector.redirect(patched)
                replacements[name] = patched
            }
        }

        val unsignedApk = File.createTempFile("immensly-unsigned", ".apk", outputApk.parentFile)
        try {
            ApkZipRewriter.rewrite(
                sourceApk = sourceApk,
                outputApk = unsignedApk,
                replacements = replacements,
            )

            val identity = KeystoreManager.loadOrCreate(keystoreFile)
            ApkSigningHelper.sign(unsignedApk, outputApk, identity)
        } finally {
            unsignedApk.delete()
        }
    }

    /** Android (API 21+, ART) loads every `classesN.dex` present with no multidex support library needed. */
    private fun nextFreeDexName(existingDexNames: Set<String>): String {
        var n = 2
        while ("classes$n.dex" in existingDexNames) n++
        return if ("classes.dex" !in existingDexNames) "classes.dex" else "classes$n.dex"
    }

    private fun loadHookDex(): ByteArray =
        javaClass.getResourceAsStream(HOOK_DEX_RESOURCE)?.use { it.readBytes() }
            ?: error("immensly_hook.dex missing from axml-core resources - rebuild the :hook module and copy its dex output")
}


