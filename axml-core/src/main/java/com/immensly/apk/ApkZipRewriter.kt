package com.immensly.apk

import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Copies every entry of a source APK into a new zip, letting the caller replace specific
 * entries (e.g. AndroidManifest.xml) and dropping the original v1 signing files so the
 * APK can be re-signed cleanly afterwards.
 */
object ApkZipRewriter {

    private val SIGNING_FILE_PATTERNS = listOf(
        Regex("META-INF/.*\\.(RSA|DSA|EC)", RegexOption.IGNORE_CASE),
        Regex("META-INF/.*\\.SF", RegexOption.IGNORE_CASE),
        Regex("META-INF/MANIFEST\\.MF", RegexOption.IGNORE_CASE),
    )

    fun rewrite(
        sourceApk: File,
        outputApk: File,
        replacements: Map<String, ByteArray>,
    ) {
        ZipFile(sourceApk).use { zip ->
            ZipOutputStream(outputApk.outputStream().buffered()).use { out ->
                val entries = zip.entries().toList().sortedBy { it.name }
                for (entry in entries) {
                    if (SIGNING_FILE_PATTERNS.any { it.matches(entry.name) }) continue

                    val bytes = replacements[entry.name] ?: zip.getInputStream(entry).use { it.readBytes() }
                    writeStoredOrDeflated(out, entry.name, bytes, preferStored = entry.method == ZipEntry.STORED)
                }
                // Entries present only in [replacements] but absent from the source (e.g. a
                // brand-new asset) are appended last.
                for ((name, bytes) in replacements) {
                    if (entries.none { it.name == name }) {
                        writeStoredOrDeflated(out, name, bytes, preferStored = false)
                    }
                }
            }
        }
    }

    private fun writeStoredOrDeflated(out: ZipOutputStream, name: String, bytes: ByteArray, preferStored: Boolean) {
        val entry = ZipEntry(name)
        if (preferStored) {
            entry.method = ZipEntry.STORED
            entry.size = bytes.size.toLong()
            entry.compressedSize = bytes.size.toLong()
            val crc = CRC32()
            crc.update(bytes)
            entry.crc = crc.value
        } else {
            entry.method = ZipEntry.DEFLATED
        }
        out.putNextEntry(entry)
        out.write(bytes)
        out.closeEntry()
    }
}
