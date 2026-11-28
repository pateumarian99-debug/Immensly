package com.immensly.axml

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reads and rewrites a RES_STRING_POOL_TYPE chunk.
 *
 * Design: this pool is mutated in "append-only" mode. Existing string indices are
 * never reordered or removed, so every other chunk in the document that references a
 * string by index (element names, attribute names/values, the manifest `package`
 * attribute, etc.) keeps working without having to rewrite those references.
 * Only two operations are supported:
 *  - [replaceAt]: change the text of an existing index in place (index unchanged).
 *  - [append]: add a brand-new string, returning its new index, so a caller can point
 *    a specific attribute at it instead of mutating a value shared elsewhere.
 */
class StringPool private constructor(
    private val strings: MutableList<String>,
    private val styleSpanBytes: ByteArray,
    private val isUtf8: Boolean,
    private val sorted: Boolean,
) {
    val size: Int get() = strings.size

    fun get(index: Int): String = strings[index]

    fun indexOf(value: String): Int = strings.indexOf(value)

    fun replaceAt(index: Int, value: String) {
        strings[index] = value
    }

    /** Returns the index of [value], reusing an existing identical entry if present. */
    fun append(value: String): Int {
        val existing = strings.indexOf(value)
        if (existing >= 0) return existing
        strings.add(value)
        return strings.size - 1
    }

    /** Re-serializes this pool (header + offsets + string data + style data), 4-byte aligned. */
    fun toChunkBytes(): ByteArray {
        val stringCount = strings.size
        val styleCount = if (styleSpanBytes.isEmpty()) 0 else styleOffsetCountFromBytes()

        val encodedStrings = strings.map { encodeString(it) }
        val stringOffsets = IntArray(stringCount)
        var running = 0
        for (i in encodedStrings.indices) {
            stringOffsets[i] = running
            running += encodedStrings[i].size
        }
        val stringDataSize = running
        val stringDataPadding = (4 - (stringDataSize % 4)) % 4

        val headerSize = 28 // ResChunk_header(8) + 5 * uint32
        val stringsStart = headerSize + stringCount * 4 + styleCount * 4
        val stylesStart = if (styleSpanBytes.isEmpty()) 0 else stringsStart + stringDataSize + stringDataPadding

        val totalSize = stringsStart + stringDataSize + stringDataPadding + styleSpanBytes.size
        val out = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)

        out.putShort(ResChunkTypes.RES_STRING_POOL_TYPE.toShort())
        out.putShort(headerSize.toShort())
        out.putInt(totalSize)
        out.putInt(stringCount)
        out.putInt(styleCount)
        var flags = 0
        if (sorted) flags = flags or ResChunkTypes.SORTED_FLAG
        if (isUtf8) flags = flags or ResChunkTypes.UTF8_FLAG
        out.putInt(flags)
        out.putInt(stringsStart)
        out.putInt(stylesStart)

        for (offset in stringOffsets) out.putInt(offset)
        // No per-style offsets table recomputation: style span bytes (if any) are copied
        // through unmodified below; see class doc for why index stability makes this safe.
        repeat(styleCount) { out.putInt(0) }

        for (encoded in encodedStrings) out.put(encoded)
        repeat(stringDataPadding) { out.put(0) }
        out.put(styleSpanBytes)

        return out.array()
    }

    private fun styleOffsetCountFromBytes(): Int = 0 // styles unsupported for mutation; see companion.loadDiscardingStyles

    private fun encodeString(value: String): ByteArray {
        return if (isUtf8) {
            val utf8Bytes = value.toByteArray(Charsets.UTF_8)
            val buf = ByteArrayOutputStream()
            writeUtf8Len(buf, value.length) // UTF-16 char length, for legacy readers
            writeUtf8Len(buf, utf8Bytes.size)
            buf.write(utf8Bytes)
            buf.write(0)
            buf.toByteArray()
        } else {
            val buf = ByteArrayOutputStream()
            writeUtf16Len(buf, value.length)
            for (c in value) {
                buf.write(c.code and 0xFF)
                buf.write((c.code shr 8) and 0xFF)
            }
            buf.write(0)
            buf.write(0)
            buf.toByteArray()
        }
    }

    private fun writeUtf8Len(buf: ByteArrayOutputStream, len: Int) {
        if (len > 0x7F) {
            buf.write(((len shr 8) or 0x80) and 0xFF)
            buf.write(len and 0xFF)
        } else {
            buf.write(len and 0x7F)
        }
    }

    private fun writeUtf16Len(buf: ByteArrayOutputStream, len: Int) {
        if (len > 0x7FFF) {
            val hi = ((len shr 16) or 0x8000) and 0xFFFF
            buf.write(hi and 0xFF)
            buf.write((hi shr 8) and 0xFF)
            buf.write(len and 0xFF)
            buf.write((len shr 8) and 0xFF)
        } else {
            buf.write(len and 0xFF)
            buf.write((len shr 8) and 0xFF)
        }
    }

    companion object {
        /**
         * Parses a RES_STRING_POOL_TYPE chunk starting at [offset] in [data].
         * Any style span data is kept as an opaque, unmodified byte blob and written back
         * verbatim (see class doc: safe because indices never shift).
         */
        fun parse(data: ByteArray, offset: Int): StringPool {
            val buf = ByteBuffer.wrap(data, offset, data.size - offset).slice().order(ByteOrder.LITTLE_ENDIAN)
            buf.position(2) // skip type, we already know it
            val headerSize = buf.short.toInt() and 0xFFFF
            val chunkSize = buf.int
            val stringCount = buf.int
            val styleCount = buf.int
            val flags = buf.int
            val stringsStart = buf.int
            val stylesStart = buf.int

            val utf8 = (flags and ResChunkTypes.UTF8_FLAG) != 0
            val sorted = (flags and ResChunkTypes.SORTED_FLAG) != 0

            val stringOffsets = IntArray(stringCount)
            buf.position(headerSize)
            for (i in 0 until stringCount) stringOffsets[i] = buf.int

            val strings = ArrayList<String>(stringCount)
            for (i in 0 until stringCount) {
                val strOffset = stringsStart + stringOffsets[i]
                strings.add(if (utf8) readUtf8String(buf, strOffset) else readUtf16String(buf, strOffset))
            }

            val styleBytes = if (styleCount > 0 && stylesStart > 0) {
                val end = chunkSize
                data.copyOfRange(offset + stylesStart, offset + end)
            } else {
                ByteArray(0)
            }

            return StringPool(strings, styleBytes, utf8, sorted)
        }

        private fun readUtf8String(buf: ByteBuffer, start: Int): String {
            var pos = start
            // UTF-16 length (legacy field) - skip it, 1 or 2 bytes.
            val first = buf.get(pos).toInt() and 0xFF
            pos += if ((first and 0x80) != 0) 2 else 1
            // UTF-8 byte length.
            var byteLen: Int
            val b0 = buf.get(pos).toInt() and 0xFF
            if ((b0 and 0x80) != 0) {
                val b1 = buf.get(pos + 1).toInt() and 0xFF
                byteLen = ((b0 and 0x7F) shl 8) or b1
                pos += 2
            } else {
                byteLen = b0
                pos += 1
            }
            val bytes = ByteArray(byteLen)
            for (i in 0 until byteLen) bytes[i] = buf.get(pos + i)
            return String(bytes, Charsets.UTF_8)
        }

        private fun readUtf16String(buf: ByteBuffer, start: Int): String {
            var pos = start
            val u0 = buf.getShort(pos).toInt() and 0xFFFF
            var charLen: Int
            if ((u0 and 0x8000) != 0) {
                val u1 = buf.getShort(pos + 2).toInt() and 0xFFFF
                charLen = ((u0 and 0x7FFF) shl 16) or u1
                pos += 4
            } else {
                charLen = u0
                pos += 2
            }
            val chars = CharArray(charLen)
            for (i in 0 until charLen) chars[i] = buf.getChar(pos + i * 2)
            return String(chars)
        }

        /** Builds a fresh, empty-styles string pool, e.g. for synthetic test fixtures. */
        fun of(initial: List<String>, utf8: Boolean = true): StringPool =
            StringPool(initial.toMutableList(), ByteArray(0), utf8, sorted = false)
    }
}
