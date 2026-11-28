package com.immensly.apk

import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Best-effort merge of installed split APKs (base + density/ABI/locale config splits, and
 * feature splits) into a single monolithic APK that [ApkCloner] can treat as an ordinary
 * single-APK source.
 *
 * This does NOT merge resources.arsc tables - that would require fully re-linking resource
 * IDs across split tables, which is what aapt2 does at build time from source, and is out
 * of scope for a repackaging tool. Instead it keeps the base APK's manifest/resources.arsc
 * untouched and copies over everything a split typically contributes that the base doesn't
 * already have a name collision on: native libraries, extra dex files, assets, and
 * split-only res/ entries. For density/ABI/locale config splits - by far the most common
 * split kind on a real device - this covers the vast majority of content, since those
 * splits mostly add qualifier-specific *files* (drawables, so libs) rather than new
 * resource table *entries*. Feature splits that add genuinely new resource IDs (rare
 * outside dynamic-feature-module apps) would need arsc merging to fully work and are a
 * known limitation.
 */
object SplitApkMerger {

    private val DEX_NAME = Regex("classes(\\d*)\\.dex")

    /** Returns [base] unchanged if [splits] is empty, otherwise a new merged temp APK file next to it. */
    fun merge(base: File, splits: List<File>): File {
        if (splits.isEmpty()) return base

        val merged = File.createTempFile("immensly-merged", ".apk", base.parentFile)
        val seenNames = mutableSetOf<String>()
        var nextDexIndex = 2

        ZipOutputStream(merged.outputStream().buffered()).use { out ->
            ZipFile(base).use { baseZip ->
                for (entry in baseZip.entries().toList().sortedBy { it.name }) {
                    if (entry.isDirectory) continue
                    seenNames += entry.name
                    DEX_NAME.matchEntire(entry.name)?.let { m ->
                        val n = m.groupValues[1].toIntOrNull() ?: 1
                        if (n >= nextDexIndex) nextDexIndex = n + 1
                    }
                    copyEntry(baseZip, entry, out)
                }
            }

            for (split in splits) {
                ZipFile(split).use { splitZip ->
                    for (entry in splitZip.entries().toList().sortedBy { it.name }) {
                        if (entry.isDirectory) continue
                        when {
                            entry.name == "AndroidManifest.xml" || entry.name == "resources.arsc" ||
                                entry.name.startsWith("META-INF/") -> {
                                // base's manifest/arsc stay authoritative; signing files are
                                // dropped anyway since ApkCloner re-signs the whole output.
                            }
                            DEX_NAME.matches(entry.name) -> {
                                copyEntry(splitZip, entry, out, renameTo = "classes$nextDexIndex.dex")
                                nextDexIndex++
                            }
                            entry.name in seenNames -> {
                                // Already present from the base or an earlier split - first one wins.
                            }
                            else -> {
                                copyEntry(splitZip, entry, out)
                                seenNames += entry.name
                            }
                        }
                    }
                }
            }
        }
        return merged
    }

    private fun copyEntry(zip: ZipFile, entry: ZipEntry, out: ZipOutputStream, renameTo: String? = null) {
        val bytes = zip.getInputStream(entry).use { it.readBytes() }
        val newEntry = ZipEntry(renameTo ?: entry.name)
        if (entry.method == ZipEntry.STORED) {
            newEntry.method = ZipEntry.STORED
            newEntry.size = bytes.size.toLong()
            newEntry.compressedSize = bytes.size.toLong()
            val crc = CRC32()
            crc.update(bytes)
            newEntry.crc = crc.value
        } else {
            newEntry.method = ZipEntry.DEFLATED
        }
        out.putNextEntry(newEntry)
        out.write(bytes)
        out.closeEntry()
    }
}
