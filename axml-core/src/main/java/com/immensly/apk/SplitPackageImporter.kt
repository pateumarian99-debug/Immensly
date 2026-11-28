package com.immensly.apk

import com.immensly.axml.LauncherActivityLocator
import java.io.File
import java.util.zip.ZipFile

/**
 * Imports a split-APK bundle file (`.apks`/`.xapk`, or any zip container of `.apk` entries -
 * the format APKPure/Play Store "bundle export" tools commonly produce) by extracting its
 * `.apk` members and identifying which one is the base APK.
 */
object SplitPackageImporter {

    data class Imported(val base: File, val splits: List<File>)

    /** Extracts every `.apk` entry from [packageFile] into [workDir] and classifies them. */
    fun importBundle(packageFile: File, workDir: File): Imported {
        workDir.mkdirs()
        ZipFile(packageFile).use { zip ->
            val apkEntries = zip.entries().asSequence().filter { it.name.endsWith(".apk") }.toList()
            require(apkEntries.isNotEmpty()) { "no .apk entries found inside ${packageFile.name}" }

            val extracted = apkEntries.map { entry ->
                val out = File(workDir, entry.name.substringAfterLast('/'))
                zip.getInputStream(entry).use { input -> out.outputStream().use { input.copyTo(it) } }
                out
            }

            val base = extracted.firstOrNull { it.name == "base.apk" }
                ?: extracted.firstOrNull { hasLauncherActivity(it) }
                ?: extracted.first()
            val splits = extracted.filter { it !== base }
            return Imported(base, splits)
        }
    }

    private fun hasLauncherActivity(apk: File): Boolean = runCatching {
        ZipFile(apk).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml") ?: return false
            val bytes = zip.getInputStream(entry).use { it.readBytes() }
            LauncherActivityLocator.find(bytes) != null
        }
    }.getOrDefault(false)
}
