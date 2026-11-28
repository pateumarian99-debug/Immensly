package com.immensly.axml

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Validates [AxmlElementBuilder] against a real aapt2-compiled manifest fixture. */
class AxmlElementBuilderTest {

    private fun loadSampleManifest(): ByteArray =
        javaClass.getResourceAsStream("/sample_manifest.xml")!!.use { it.readBytes() }

    @Test
    fun `inserted meta-data element is readable by the same element walker`() {
        val original = loadSampleManifest()
        val poolInfo = requireNotNull(findChunkForTest(original, ResChunkTypes.RES_STRING_POOL_TYPE))
        val pool = StringPool.parse(original, poolInfo.first)

        val metaData = AxmlElementBuilder.buildElement(
            pool,
            tag = "meta-data",
            attrs = listOf(
                AxmlElementBuilder.StringAttr("name", "immensly.originalApplication"),
                AxmlElementBuilder.StringAttr("value", "com.example.original.OriginalApp"),
            ),
        )
        val withInserted = AxmlElementBuilder.insertFirstChild(original, pool, "application", metaData)

        // outer chunk size must have grown by exactly the inserted bytes' length.
        assertEquals(original.size + metaData.size, withInserted.size)

        var found: Map<String, String>? = null
        walkForTest(withInserted, pool) { tag, attrs ->
            if (tag == "meta-data") found = attrs
            true
        }
        assertEquals("immensly.originalApplication", found?.get("name"))
        assertEquals("com.example.original.OriginalApp", found?.get("value"))

        // sibling/parent structure must still be intact and parseable end-to-end.
        val tags = mutableListOf<String>()
        walkForTest(withInserted, pool) { tag, _ -> tags.add(tag); true }
        assertTrue(tags.contains("application"))
        assertTrue(tags.contains("activity"))
        assertTrue(tags.contains("provider"))
    }

    @Test
    fun `inserted activity with nested intent-filter round trips`() {
        val original = loadSampleManifest()
        val poolInfo = requireNotNull(findChunkForTest(original, ResChunkTypes.RES_STRING_POOL_TYPE))
        val pool = StringPool.parse(original, poolInfo.first)

        val category = AxmlElementBuilder.buildElement(
            pool, "category", listOf(AxmlElementBuilder.StringAttr("name", "android.intent.category.LAUNCHER")),
        )
        val action = AxmlElementBuilder.buildElement(
            pool, "action", listOf(AxmlElementBuilder.StringAttr("name", "android.intent.action.MAIN")),
        )
        val intentFilter = AxmlElementBuilder.buildElement(pool, "intent-filter", children = listOf(action, category))
        val activity = AxmlElementBuilder.buildElement(
            pool,
            "activity",
            listOf(AxmlElementBuilder.StringAttr("name", "com.immensly.hook.LockActivity")),
            children = listOf(intentFilter),
        )

        val withInserted = AxmlElementBuilder.insertFirstChild(original, pool, "application", activity)
        assertEquals(original.size + activity.size, withInserted.size)

        val tags = mutableListOf<String>()
        walkForTest(withInserted, pool) { tag, _ -> tags.add(tag); true }
        assertEquals(listOf("activity", "intent-filter", "action", "category").all { tags.contains(it) }, true)

        // make sure it's still parseable by ManifestPatcher's own walker (shared chunk format assumptions).
        val patched = ManifestPatcher.patch(withInserted, ManifestPatcher.Options(newPackageName = "com.example.clone1"))
        assertEquals("com.example.clone1", ManifestPatcher.readOriginalPackageNameForTest(patched))
    }

    // --- tiny local helpers mirroring the private walkers elsewhere, read-only ---

    private fun findChunkForTest(data: ByteArray, type: Int): Pair<Int, Int>? {
        var pos = 8
        while (pos + 8 <= data.size) {
            val chunkType = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)
            val size = u32For(data, pos + 4)
            if (size <= 0) break
            if (chunkType == type) return pos to size
            pos += size
        }
        return null
    }

    private fun u32For(data: ByteArray, off: Int): Int =
        (data[off].toInt() and 0xFF) or
            ((data[off + 1].toInt() and 0xFF) shl 8) or
            ((data[off + 2].toInt() and 0xFF) shl 16) or
            ((data[off + 3].toInt() and 0xFF) shl 24)

    private fun walkForTest(data: ByteArray, pool: StringPool, visit: (tag: String, attrs: Map<String, String>) -> Boolean) {
        var pos = 8
        while (pos + 8 <= data.size) {
            val chunkType = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)
            val size = u32For(data, pos + 4)
            if (size <= 0) break
            if (chunkType == ResChunkTypes.RES_XML_START_ELEMENT_TYPE) {
                val extOff = pos + 16
                val nameIdx = u32For(data, extOff + 4)
                val attributeStart = (data[extOff + 8].toInt() and 0xFF) or ((data[extOff + 9].toInt() and 0xFF) shl 8)
                val attributeSize = (data[extOff + 10].toInt() and 0xFF) or ((data[extOff + 11].toInt() and 0xFF) shl 8)
                val attributeCount = (data[extOff + 12].toInt() and 0xFF) or ((data[extOff + 13].toInt() and 0xFF) shl 8)
                val tag = pool.get(nameIdx)
                val attrs = HashMap<String, String>(attributeCount)
                var attrOff = extOff + attributeStart
                repeat(attributeCount) {
                    val attrNameIdx = u32For(data, attrOff + 4)
                    val dataType = data[attrOff + 15].toInt() and 0xFF
                    if (dataType == ResChunkTypes.TYPE_STRING) {
                        attrs[pool.get(attrNameIdx)] = pool.get(u32For(data, attrOff + 16))
                    }
                    attrOff += attributeSize
                }
                if (!visit(tag, attrs)) return
            }
            pos += size
        }
    }
}
