package com.immensly.axml

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Exercises [ManifestPatcher] and [ElementPruner] against a real compiled
 * AndroidManifest.xml (produced by `aapt2 link`, not hand-crafted), so the
 * tests catch anything the hand-rolled chunk walker gets wrong about the
 * actual on-device binary XML format.
 */
class ManifestPatcherTest {

    private fun loadSampleManifest(): ByteArray =
        javaClass.getResourceAsStream("/sample_manifest.xml")!!.use { it.readBytes() }

    @Test
    fun `patch renames package and fully-qualifies relative component names`() {
        val original = loadSampleManifest()
        val patched = ManifestPatcher.patch(
            original,
            ManifestPatcher.Options(newPackageName = "com.example.clone1"),
        )

        assertEquals("com.example.clone1", ManifestPatcher.readOriginalPackageNameForTest(patched))
        assertTrue(containsString(patched, "com.example.original.MainActivity"))
    }

    @Test
    fun `patch rewrites application label`() {
        val patched = ManifestPatcher.patch(
            loadSampleManifest(),
            ManifestPatcher.Options(newPackageName = "com.example.clone1", newAppLabel = "My Clone"),
        )
        assertTrue(containsString(patched, "My Clone"))
    }

    @Test
    fun `patch suffixes provider authorities to avoid collisions`() {
        val patched = ManifestPatcher.patch(
            loadSampleManifest(),
            ManifestPatcher.Options(newPackageName = "com.example.clone1", authoritySuffix = "abcd1234"),
        )
        assertTrue(containsString(patched, "com.example.original.provider.abcd1234"))
    }

    @Test
    fun `patch structurally removes requested permissions`() {
        val patched = ManifestPatcher.patch(
            loadSampleManifest(),
            ManifestPatcher.Options(
                newPackageName = "com.example.clone1",
                permissionsToRemove = setOf("android.permission.CAMERA"),
            ),
        )
        // the removed permission's name string may still exist in the (unused) string pool,
        // so assert structurally via ElementPruner's own walk instead of a raw byte scan.
        val remaining = mutableListOf<String>()
        ElementPruner.prune(patched) { tag, attrs ->
            if (tag == "uses-permission") remaining.add(attrs["name"] ?: "")
            false
        }
        assertFalse(remaining.contains("android.permission.CAMERA"))
        assertTrue(remaining.contains("android.permission.INTERNET"))
        assertTrue(remaining.contains("android.permission.READ_CONTACTS"))
    }

    @Test
    fun `prune drops the whole permission element and keeps siblings intact`() {
        val original = loadSampleManifest()
        val pruned = ElementPruner.prune(original) { tag, attrs ->
            tag == "uses-permission" && attrs["name"] == "android.permission.CAMERA"
        }

        val tags = mutableListOf<String>()
        ElementPruner.prune(pruned) { tag, _ -> tags.add(tag); false }
        assertEquals(2, tags.count { it == "uses-permission" })
        assertTrue(tags.contains("activity"))
        assertTrue(tags.contains("provider"))

        // the result must still be a well-formed manifest the patcher can read.
        val originalPackage = ManifestPatcher.readOriginalPackageNameForTest(pruned)
        assertEquals("com.example.original", originalPackage)
    }

    @Test
    fun `findApplicationIconResourceId returns null when no icon attribute is present`() {
        assertNull(ManifestPatcher.findApplicationIconResourceId(loadSampleManifest()))
    }

    private fun containsString(data: ByteArray, needle: String): Boolean {
        // binary AXML string pool entries are UTF-16LE; search for the raw UTF-16LE bytes.
        val pattern = needle.toByteArray(Charsets.UTF_16LE)
        outer@ for (i in 0..data.size - pattern.size) {
            for (j in pattern.indices) {
                if (data[i + j] != pattern[j]) continue@outer
            }
            return true
        }
        return false
    }
}
