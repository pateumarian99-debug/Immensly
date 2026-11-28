package com.immensly.apk

import com.immensly.axml.ManifestPatcher
import java.io.File
import java.util.zip.ZipFile

/**
 * Reads an APK's declared permissions and runs [PermissionUsageAnalyzer] over its (and any
 * split's) dex files, so the UI can show which declared permissions look actually used
 * before the user decides which ones to strip from the clone.
 */
object ApkInspector {

    fun inspectPermissions(baseApk: File, splitApks: List<File> = emptyList()): List<PermissionUsageAnalyzer.PermissionUsage> {
        val permissions = ZipFile(baseApk).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml") ?: return emptyList()
            ManifestPatcher.readUsesPermissions(zip.getInputStream(entry).use { it.readBytes() })
        }
        if (permissions.isEmpty()) return emptyList()

        return PermissionUsageAnalyzer.analyze(permissions, extractDexFiles(baseApk, splitApks))
    }

    fun inspectHealth(baseApk: File, splitApks: List<File> = emptyList()): List<HealthCheckAnalyzer.Finding> =
        HealthCheckAnalyzer.analyze(extractDexFiles(baseApk, splitApks))

    private fun extractDexFiles(baseApk: File, splitApks: List<File>): List<ByteArray> =
        (listOf(baseApk) + splitApks).flatMap { apk ->
            ZipFile(apk).use { zip ->
                zip.entries().asSequence()
                    .filter { !it.isDirectory && it.name.matches(Regex("classes\\d*\\.dex")) }
                    .map { entry -> zip.getInputStream(entry).use { it.readBytes() } }
                    .toList()
            }
        }
}
