package com.immensly.axml

/**
 * Deletes whole element subtrees (a START_ELEMENT through its matching END_ELEMENT,
 * plus everything nested inside) from a binary AndroidManifest.xml, rather than just
 * neutralizing an attribute value. Works purely on the node-chunk region; the string
 * pool and resource-map chunks are copied through unchanged (removing a node never
 * needs to remove a string - an unused string is harmless).
 */
object ElementPruner {

    fun interface ShouldRemove {
        /** Return true to drop this element (and everything nested inside it). */
        fun test(tag: String, attributeValues: Map<String, String>): Boolean
    }

    fun prune(manifestBytes: ByteArray, shouldRemove: ShouldRemove): ByteArray =
        pruneInternal(manifestBytes) { pos, tag, attrs -> shouldRemove.test(tag, attrs) }

    /** Removes exactly the element subtree whose START_ELEMENT chunk begins at [targetOffset]. */
    fun pruneAt(manifestBytes: ByteArray, targetOffset: Int): ByteArray =
        pruneInternal(manifestBytes) { pos, _, _ -> pos == targetOffset }

    private fun pruneInternal(
        manifestBytes: ByteArray,
        shouldRemove: (pos: Int, tag: String, attrs: Map<String, String>) -> Boolean,
    ): ByteArray {
        val poolInfo = findChunk(manifestBytes, ResChunkTypes.RES_STRING_POOL_TYPE) ?: return manifestBytes
        val pool = StringPool.parse(manifestBytes, poolInfo.offset)

        val out = ByteArrayOutputStream2()
        out.write(manifestBytes, 0, 8) // top-level RES_XML_TYPE header, size patched at the end

        var pos = 8
        var skipDepth = 0 // >0 while inside a subtree being dropped
        while (pos + 8 <= manifestBytes.size) {
            val chunkType = u16(manifestBytes, pos)
            val size = u32(manifestBytes, pos + 4)
            if (size <= 0) break

            val isStart = chunkType == ResChunkTypes.RES_XML_START_ELEMENT_TYPE
            val isEnd = chunkType == ResChunkTypes.RES_XML_END_ELEMENT_TYPE

            if (skipDepth > 0) {
                if (isStart) skipDepth++
                if (isEnd) skipDepth--
                pos += size
                continue
            }

            if (isStart) {
                val extOff = pos + 16
                val nameIdx = u32(manifestBytes, extOff + 4)
                val attributeStart = u16(manifestBytes, extOff + 8)
                val attributeSize = u16(manifestBytes, extOff + 10)
                val attributeCount = u16(manifestBytes, extOff + 12)
                val tag = pool.get(nameIdx)

                val attrValues = HashMap<String, String>(attributeCount)
                var attrOff = extOff + attributeStart
                repeat(attributeCount) {
                    val attrNameIdx = u32(manifestBytes, attrOff + 4)
                    val dataTypeOff = attrOff + 15
                    val dataOff = attrOff + 16
                    val dataType = manifestBytes[dataTypeOff].toInt() and 0xFF
                    if (dataType == ResChunkTypes.TYPE_STRING) {
                        attrValues[pool.get(attrNameIdx)] = pool.get(u32(manifestBytes, dataOff))
                    }
                    attrOff += attributeSize
                }

                if (shouldRemove(pos, tag, attrValues)) {
                    skipDepth = 1
                    pos += size
                    continue
                }
            }

            out.write(manifestBytes, pos, size)
            pos += size
        }

        val result = out.toByteArray()
        writeU32(result, 4, result.size)
        return result
    }

    private data class ChunkInfo(val offset: Int, val size: Int)

    private fun findChunk(data: ByteArray, type: Int): ChunkInfo? {
        var pos = 8
        while (pos + 8 <= data.size) {
            val chunkType = u16(data, pos)
            val size = u32(data, pos + 4)
            if (size <= 0) break
            if (chunkType == type) return ChunkInfo(pos, size)
            pos += size
        }
        return null
    }

    private fun u16(data: ByteArray, off: Int): Int =
        (data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)

    private fun u32(data: ByteArray, off: Int): Int =
        (data[off].toInt() and 0xFF) or
            ((data[off + 1].toInt() and 0xFF) shl 8) or
            ((data[off + 2].toInt() and 0xFF) shl 16) or
            ((data[off + 3].toInt() and 0xFF) shl 24)

    private fun writeU32(data: ByteArray, off: Int, value: Int) {
        data[off] = (value and 0xFF).toByte()
        data[off + 1] = ((value shr 8) and 0xFF).toByte()
        data[off + 2] = ((value shr 16) and 0xFF).toByte()
        data[off + 3] = ((value shr 24) and 0xFF).toByte()
    }

    /** Tiny growable-byte-array helper so we don't pull in java.io just for this. */
    private class ByteArrayOutputStream2 {
        private var buf = ByteArray(4096)
        private var len = 0

        fun write(src: ByteArray, offset: Int, count: Int) {
            ensure(len + count)
            System.arraycopy(src, offset, buf, len, count)
            len += count
        }

        private fun ensure(capacity: Int) {
            if (capacity <= buf.size) return
            var newSize = buf.size * 2
            while (newSize < capacity) newSize *= 2
            buf = buf.copyOf(newSize)
        }

        fun toByteArray(): ByteArray = buf.copyOf(len)
    }
}
