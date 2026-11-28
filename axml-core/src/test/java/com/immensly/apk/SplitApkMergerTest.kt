package com.immensly.apk

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals

class SplitApkMergerTest {

    private fun buildZip(dir: File, name: String, entries: Map<String, ByteArray>): File {
        val file = File(dir, name)
        ZipOutputStream(file.outputStream()).use { out ->
            for ((entryName, bytes) in entries) {
                out.putNextEntry(ZipEntry(entryName))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    @Test
    fun `merge with no splits returns the base file unchanged`() {
        val dir = createTempDir()
        val base = buildZip(dir, "base.apk", mapOf("AndroidManifest.xml" to byteArrayOf(1, 2, 3)))
        val result = SplitApkMerger.merge(base, emptyList())
        assertEquals(base, result)
    }

    @Test
    fun `merge keeps base manifest and arsc, adds split-only files, and renames split dex`() {
        val dir = createTempDir()
        val base = buildZip(
            dir, "base.apk",
            mapOf(
                "AndroidManifest.xml" to "base-manifest".toByteArray(),
                "resources.arsc" to "base-arsc".toByteArray(),
                "classes.dex" to "base-dex".toByteArray(),
                "res/drawable/icon.png" to "base-icon".toByteArray(),
            ),
        )
        val split = buildZip(
            dir, "split_config.xxhdpi.apk",
            mapOf(
                "AndroidManifest.xml" to "split-manifest".toByteArray(),
                "resources.arsc" to "split-arsc".toByteArray(),
                "classes.dex" to "split-dex".toByteArray(),
                "res/drawable-xxhdpi/icon.png" to "split-icon".toByteArray(),
                "lib/arm64-v8a/libnative.so" to "split-native".toByteArray(),
            ),
        )

        val merged = SplitApkMerger.merge(base, listOf(split))

        ZipFile(merged).use { zip ->
            fun bytesOf(name: String) = zip.getInputStream(zip.getEntry(name)!!).use { it.readBytes() }

            assertEquals("base-manifest", String(bytesOf("AndroidManifest.xml")))
            assertEquals("base-arsc", String(bytesOf("resources.arsc")))
            assertEquals("base-dex", String(bytesOf("classes.dex")))
            assertEquals("base-icon", String(bytesOf("res/drawable/icon.png")))
            // split's density-specific icon is a new path, so it's carried over as-is.
            assertEquals("split-icon", String(bytesOf("res/drawable-xxhdpi/icon.png")))
            assertEquals("split-native", String(bytesOf("lib/arm64-v8a/libnative.so")))
            // split's own classes.dex would collide with the base's, so it's renamed.
            assertEquals("split-dex", String(bytesOf("classes2.dex")))
        }
    }

    private fun createTempDir(): File = File.createTempFile("immensly-merge-test", "").apply {
        delete()
        mkdirs()
    }
}
