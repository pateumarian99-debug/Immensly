package com.immensly.axml

/**
 * Builds brand-new binary-XML node chunks (START_ELEMENT/END_ELEMENT pairs, optionally
 * nested) and splices them into an existing, otherwise-untouched node-chunk stream.
 *
 * This is the insertion counterpart to [ElementPruner] (which only deletes). Together
 * they let the patcher add things the original app never declared - a `<meta-data>`
 * carrying config for injected code, or a whole new `<activity>` with its own
 * `<intent-filter>` - without needing a general-purpose binary-XML tree rewriter.
 *
 * All new string values go through the same append-only [StringPool], so existing
 * string indices elsewhere in the manifest are never disturbed.
 */
object AxmlElementBuilder {

    private const val ANDROID_NS_URI = "http://schemas.android.com/apk/res/android"
    private const val NO_NAMESPACE = -1
    private const val NO_COMMENT = -1

    data class StringAttr(val name: String, val value: String)

    /** Resolves (reusing if already present) the index for the `android:` namespace URI string. */
    fun androidNamespaceIndex(pool: StringPool): Int = pool.append(ANDROID_NS_URI)

    /**
     * Builds one element's raw bytes: `<tag attr1="v1" ...>[children]</tag>`.
     * Every attribute is written as `TYPE_STRING` in the `android:` namespace, which is
     * sufficient for everything this engine injects (`meta-data`, `activity`, `intent-filter`,
     * `action`, `category`).
     */
    fun buildElement(
        pool: StringPool,
        tag: String,
        attrs: List<StringAttr> = emptyList(),
        children: List<ByteArray> = emptyList(),
        useAndroidNamespace: Boolean = true,
    ): ByteArray {
        val nsIdx = if (useAndroidNamespace) androidNamespaceIndex(pool) else NO_NAMESPACE
        val nameIdx = pool.append(tag)

        val attrBytes = ByteWriter()
        for (attr in attrs) {
            val attrNameIdx = pool.append(attr.name)
            val valueIdx = pool.append(attr.value)
            attrBytes.u32(nsIdx)       // attribute namespace (android:)
            attrBytes.u32(attrNameIdx) // attribute name
            attrBytes.u32(valueIdx)    // "raw value" string ref (mirrors Res_value for TYPE_STRING)
            attrBytes.u16(8)           // Res_value.size (always 8 for the typed-value struct)
            attrBytes.u8(0)            // Res_value.res0 (reserved)
            attrBytes.u8(ResChunkTypes.TYPE_STRING)
            attrBytes.u32(valueIdx)    // Res_value.data (string pool index for TYPE_STRING)
        }

        val start = ByteWriter()
        start.u16(ResChunkTypes.RES_XML_START_ELEMENT_TYPE)
        start.u16(16) // headerSize
        val startSize = 16 + 20 + attrs.size * 20
        start.u32(startSize)
        start.u32(0) // lineNumber
        start.u32(NO_COMMENT)
        start.u32(nsIdx)
        start.u32(nameIdx)
        start.u16(20) // attributeStart (offset from attrExt start to first attribute)
        start.u16(20) // attributeSize (bytes per attribute)
        start.u16(attrs.size) // attributeCount
        start.u16(0) // idIndex
        start.u16(0) // classIndex
        start.u16(0) // styleIndex
        start.bytes(attrBytes.toByteArray())

        val end = ByteWriter()
        end.u16(ResChunkTypes.RES_XML_END_ELEMENT_TYPE)
        end.u16(16)
        end.u32(24) // size: 16 (common+line+comment) + ns(4) + name(4)
        end.u32(0) // lineNumber
        end.u32(NO_COMMENT)
        end.u32(nsIdx)
        end.u32(nameIdx)

        val out = ByteWriter()
        out.bytes(start.toByteArray())
        for (child in children) out.bytes(child)
        out.bytes(end.toByteArray())
        return out.toByteArray()
    }

    /**
     * Ensures the first `<tag>` element has `attrName="attrValue"` (in the `android:`
     * namespace): overwrites it in place if already present, otherwise rebuilds that one
     * element's chunk with a new attribute appended - every other chunk is copied
     * through byte-for-byte. Used e.g. to set `<application android:name=...>` on apps
     * that never declared a custom Application class at all.
     */
    fun ensureStringAttribute(data: ByteArray, pool: StringPool, tag: String, attrName: String, attrValue: String): ByteArray {
        var pos = 8
        while (pos + 8 <= data.size) {
            val chunkType = u16(data, pos)
            val size = u32(data, pos + 4)
            if (size <= 0) break

            if (chunkType == ResChunkTypes.RES_XML_START_ELEMENT_TYPE) {
                val extOff = pos + 16
                val nameIdx = u32(data, extOff + 4)
                if (pool.get(nameIdx) == tag) {
                    val rebuilt = rebuildStartElementWithAttribute(data, pos, size, pool, attrName, attrValue)
                    val before = data.copyOfRange(0, pos)
                    val after = data.copyOfRange(pos + size, data.size)
                    val out = ByteWriter()
                    out.bytes(before)
                    out.bytes(rebuilt)
                    out.bytes(after)
                    val result = out.toByteArray()
                    writeU32(result, 4, result.size)
                    return result
                }
            }
            pos += size
        }
        return data
    }

    private fun rebuildStartElementWithAttribute(
        data: ByteArray,
        pos: Int,
        size: Int,
        pool: StringPool,
        attrName: String,
        attrValue: String,
    ): ByteArray {
        val extOff = pos + 16
        val nsIdx = u32(data, extOff)
        val nameIdx = u32(data, extOff + 4)
        val attributeStart = u16(data, extOff + 8)
        val attributeSize = u16(data, extOff + 10)
        val attributeCount = u16(data, extOff + 12)
        val idIndex = u16(data, extOff + 14)
        val classIndex = u16(data, extOff + 16)
        val styleIndex = u16(data, extOff + 18)

        val attrsStart = extOff + attributeStart
        var existingOff = -1
        var attrOff = attrsStart
        repeat(attributeCount) {
            val attrNameIdx = u32(data, attrOff + 4)
            if (pool.get(attrNameIdx) == attrName) existingOff = attrOff
            attrOff += attributeSize
        }

        val valueIdx = pool.append(attrValue)
        val out = ByteWriter()

        if (existingOff >= 0) {
            // overwrite in place: emit everything unchanged except that one attribute's value fields.
            out.bytes(data.copyOfRange(pos, existingOff))
            out.u32(u32(data, existingOff))      // namespace (unchanged)
            out.u32(u32(data, existingOff + 4))  // name (unchanged)
            out.u32(valueIdx)                    // raw value -> new string
            out.u16(8)
            out.u8(0)
            out.u8(ResChunkTypes.TYPE_STRING)
            out.u32(valueIdx)
            out.bytes(data.copyOfRange(existingOff + attributeSize, pos + size))
            return out.toByteArray()
        }

        // append a brand-new attribute: same header, attributeCount+1, one more 20-byte slot.
        val nsAttrIdx = androidNamespaceIndex(pool)
        val attrNameIdx = pool.append(attrName)
        val newSize = size + 20

        out.u16(ResChunkTypes.RES_XML_START_ELEMENT_TYPE)
        out.u16(16)
        out.u32(newSize)
        out.u32(u32(data, pos + 8))  // lineNumber (unchanged)
        out.u32(u32(data, pos + 12)) // comment (unchanged)
        out.u32(nsIdx)
        out.u32(nameIdx)
        out.u16(attributeStart)
        out.u16(attributeSize)
        out.u16(attributeCount + 1)
        out.u16(idIndex)
        out.u16(classIndex)
        out.u16(styleIndex)
        out.bytes(data.copyOfRange(attrsStart, pos + size)) // existing attributes, verbatim
        out.u32(nsAttrIdx)
        out.u32(attrNameIdx)
        out.u32(valueIdx)
        out.u16(8)
        out.u8(0)
        out.u8(ResChunkTypes.TYPE_STRING)
        out.u32(valueIdx)
        return out.toByteArray()
    }

    /**
     * Inserts [newChildBytes] as the first child right after the START_ELEMENT of the
     * first element matching ([parentTag], [parentMatch]), then fixes up the outer
     * RES_XML_TYPE chunk's total size. Does nothing (returns the input unchanged) if no
     * match is found. [pool] must be the same (already-parsed) pool instance the caller
     * will later re-serialize, so any strings appended while building [newChildBytes]
     * end up in the final string pool.
     */
    fun insertFirstChild(
        data: ByteArray,
        pool: StringPool,
        parentTag: String,
        newChildBytes: ByteArray,
        parentMatch: (attrs: Map<String, String>) -> Boolean = { true },
    ): ByteArray {
        var insertAt = -1
        var pos = 8
        while (pos + 8 <= data.size) {
            val chunkType = u16(data, pos)
            val size = u32(data, pos + 4)
            if (size <= 0) break

            if (chunkType == ResChunkTypes.RES_XML_START_ELEMENT_TYPE) {
                val extOff = pos + 16
                val nameIdx = u32(data, extOff + 4)
                val attributeStart = u16(data, extOff + 8)
                val attributeSize = u16(data, extOff + 10)
                val attributeCount = u16(data, extOff + 12)
                val tag = pool.get(nameIdx)

                if (tag == parentTag) {
                    val attrValues = HashMap<String, String>(attributeCount)
                    var attrOff = extOff + attributeStart
                    repeat(attributeCount) {
                        val attrNameIdx = u32(data, attrOff + 4)
                        val dataType = data[attrOff + 15].toInt() and 0xFF
                        if (dataType == ResChunkTypes.TYPE_STRING) {
                            attrValues[pool.get(attrNameIdx)] = pool.get(u32(data, attrOff + 16))
                        }
                        attrOff += attributeSize
                    }
                    if (parentMatch(attrValues)) {
                        insertAt = pos + size
                        break
                    }
                }
            }
            pos += size
        }

        if (insertAt < 0) return data

        val before = data.copyOfRange(0, insertAt)
        val after = data.copyOfRange(insertAt, data.size)
        val out = ByteWriter()
        out.bytes(before)
        out.bytes(newChildBytes)
        out.bytes(after)
        val result = out.toByteArray()
        writeU32(result, 4, result.size)
        return result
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

    /** Tiny little-endian growable-byte-array writer. */
    private class ByteWriter {
        private var buf = ByteArray(256)
        private var len = 0

        fun u8(v: Int) {
            ensure(len + 1)
            buf[len++] = (v and 0xFF).toByte()
        }

        fun u16(v: Int) {
            ensure(len + 2)
            buf[len++] = (v and 0xFF).toByte()
            buf[len++] = ((v shr 8) and 0xFF).toByte()
        }

        fun u32(v: Int) {
            ensure(len + 4)
            buf[len++] = (v and 0xFF).toByte()
            buf[len++] = ((v shr 8) and 0xFF).toByte()
            buf[len++] = ((v shr 16) and 0xFF).toByte()
            buf[len++] = ((v shr 24) and 0xFF).toByte()
        }

        fun bytes(src: ByteArray) {
            ensure(len + src.size)
            System.arraycopy(src, 0, buf, len, src.size)
            len += src.size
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
