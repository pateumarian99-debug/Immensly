package com.immensly.axml

import kotlin.test.Test
import kotlin.test.assertEquals

class StringPoolTest {

    @Test
    fun `utf8 pool round trips through serialize and parse`() {
        val pool = StringPool.of(listOf("manifest", "package", "com.example.old", "application", "label", "Old Name"))
        val bytes = pool.toChunkBytes()

        // Wrap as a minimal container so StringPool.parse (which expects an absolute
        // offset into a larger buffer) can read it back directly from offset 0.
        val reparsed = StringPool.parse(bytes, 0)

        assertEquals(pool.size, reparsed.size)
        for (i in 0 until pool.size) {
            assertEquals(pool.get(i), reparsed.get(i))
        }
    }

    @Test
    fun `append reuses identical existing strings`() {
        val pool = StringPool.of(listOf("a", "b"))
        val idx = pool.append("a")
        assertEquals(0, idx)
        assertEquals(2, pool.size)
    }

    @Test
    fun `append adds new strings without disturbing existing indices`() {
        val pool = StringPool.of(listOf("a", "b", "c"))
        val newIdx = pool.append("new.value")
        assertEquals(3, newIdx)
        assertEquals("a", pool.get(0))
        assertEquals("b", pool.get(1))
        assertEquals("c", pool.get(2))
        assertEquals("new.value", pool.get(3))

        val reparsed = StringPool.parse(pool.toChunkBytes(), 0)
        assertEquals("new.value", reparsed.get(3))
    }

    @Test
    fun `replaceAt keeps the index stable`() {
        val pool = StringPool.of(listOf("old.package.name", "unrelated"))
        pool.replaceAt(0, "new.package.name")

        val reparsed = StringPool.parse(pool.toChunkBytes(), 0)
        assertEquals("new.package.name", reparsed.get(0))
        assertEquals("unrelated", reparsed.get(1))
    }

    @Test
    fun `long strings beyond single-byte length encoding round trip`() {
        val long = "x".repeat(200)
        val pool = StringPool.of(listOf(long))
        val reparsed = StringPool.parse(pool.toChunkBytes(), 0)
        assertEquals(long, reparsed.get(0))
    }
}
