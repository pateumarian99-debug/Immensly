package com.immensly.axml

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Patches a compiled (binary) AndroidManifest.xml in place.
 *
 * Strategy: never restructures the XML node-chunk tree (no chunk is added, removed, or
 * resized), only the shared [StringPool] grows (append-only) and a handful of 4-byte
 * string-pool-index fields inside existing, untouched node chunks are overwritten to
 * point at new or edited pool entries. This keeps the whole transform to "rebuild the
 * string pool chunk + patch a few known offsets", which is correct and far simpler than
 * a full binary-XML writer.
 */
object ManifestPatcher {

    /** Element tags whose `android:name` attribute is a component class reference. */
    private val COMPONENT_TAGS = setOf(
        "activity", "activity-alias", "service", "receiver", "provider",
    )

    data class Options(
        val newPackageName: String,
        val newAppLabel: String? = null,
        val permissionsToRemove: Set<String> = emptySet(),
        /** Appended (dot-separated) to every provider authority to keep clones installable side by side. */
        val authoritySuffix: String? = null,
    )

    fun patch(manifestBytes: ByteArray, options: Options): ByteArray {
        require(manifestBytes.size >= 8) { "manifest too small" }
        require(u16(manifestBytes, 0) == ResChunkTypes.RES_XML_TYPE) { "not a binary AndroidManifest.xml" }

        // Structurally drop any <uses-permission> whose name is being removed, rather than
        // just neutralizing its value - this physically deletes the element subtree.
        val pruned = if (options.permissionsToRemove.isEmpty()) {
            manifestBytes
        } else {
            ElementPruner.prune(manifestBytes) { tag, attrValues ->
                tag == "uses-permission" && attrValues["name"] in options.permissionsToRemove
            }
        }

        val stringPoolInfo = findChunk(pruned, ResChunkTypes.RES_STRING_POOL_TYPE)
            ?: error("string pool chunk not found")
        val pool = StringPool.parse(pruned, stringPoolInfo.offset)

        val originalPackageName = readOriginalPackageName(pruned, pool)
            ?: error("manifest <manifest> element has no package attribute")

        val patched = pruned.copyOf()
        mutateNodes(patched, pool, originalPackageName, options)

        val newPoolBytes = pool.toChunkBytes()
        return spliceStringPool(patched, stringPoolInfo.offset, stringPoolInfo.size, newPoolBytes)
    }

    // ---- pass 1: read the original package name before any mutation ----

    /** Test-only convenience: reads just the `<manifest package>` attribute from any manifest bytes. */
    internal fun readOriginalPackageNameForTest(data: ByteArray): String? {
        val poolOffset = findChunk(data, ResChunkTypes.RES_STRING_POOL_TYPE)!!.offset
        return readOriginalPackageName(data, StringPool.parse(data, poolOffset))
    }

    private fun readOriginalPackageName(data: ByteArray, pool: StringPool): String? {
        var result: String? = null
        walkElements(data) { tag, attrs ->
            if (tag == "manifest") {
                for (a in attrs) {
                    if (pool.get(a.nameIdx) == "package") {
                        result = pool.get(a.stringIdx)
                        return@walkElements false // stop walking, we're done
                    }
                }
            }
            true
        }
        return result
    }

    /** Finds the `<application android:icon>` resource id (a TYPE_REFERENCE value), if any. */
    fun findApplicationIconResourceId(manifestBytes: ByteArray): Int? {
        var result: Int? = null
        val poolOffset = findChunk(manifestBytes, ResChunkTypes.RES_STRING_POOL_TYPE)!!.offset
        val pool = StringPool.parse(manifestBytes, poolOffset)
        walkElements(manifestBytes) { tag, attrs ->
            if (tag == "application") {
                for (a in attrs) {
                    if (pool.get(a.nameIdx) == "icon" && a.dataType == ResChunkTypes.TYPE_REFERENCE) {
                        result = a.data
                        return@walkElements false
                    }
                }
            }
            true
        }
        return result
    }

    // ---- pass 2: apply edits in place ----

    private fun mutateNodes(
        data: ByteArray,
        pool: StringPool,
        originalPackageName: String,
        options: Options,
    ) {
        walkElements(data) { tag, attrs ->
            for (a in attrs) {
                val attrName = pool.get(a.nameIdx)
                when {
                    tag == "manifest" && attrName == "package" -> {
                        writeStringAttr(data, a, pool.append(options.newPackageName))
                    }

                    tag == "application" && attrName == "label" && options.newAppLabel != null -> {
                        writeStringAttr(data, a, pool.append(options.newAppLabel), forceStringType = true)
                    }

                    tag in COMPONENT_TAGS && attrName == "name" -> {
                        val current = pool.get(a.stringIdx)
                        if (current.startsWith(".")) {
                            writeStringAttr(data, a, pool.append(originalPackageName + current))
                        }
                        // fully-qualified names already point at the real (untouched) dex
                        // class and must be left alone.
                    }

                    tag == "provider" && attrName == "authorities" && options.authoritySuffix != null -> {
                        val current = pool.get(a.stringIdx)
                        val suffixed = current.split(";", ",")
                            .joinToString(";") { "$it.${options.authoritySuffix}" }
                        writeStringAttr(data, a, pool.append(suffixed))
                    }
                }
            }
            true
        }
    }

    private fun writeStringAttr(data: ByteArray, attr: Attr, newIdx: Int, forceStringType: Boolean = false) {
        writeU32(data, attr.rawValueOffset, newIdx)
        if (forceStringType) data[attr.dataTypeOffset] = ResChunkTypes.TYPE_STRING.toByte()
        writeU32(data, attr.dataOffset, newIdx)
    }

    // ---- generic chunk/tree walking ----

    private class Attr(
        val nameIdx: Int,
        val stringIdx: Int,
        val rawValueOffset: Int,
        val dataTypeOffset: Int,
        val dataOffset: Int,
        val dataType: Int,
        val data: Int,
    )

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

    /**
     * Visits every START_ELEMENT node, calling [visit] with its tag name and attributes.
     * [visit] returns false to stop the walk early.
     */
    private fun walkElements(data: ByteArray, visit: (tag: String, attrs: List<Attr>) -> Boolean) {
        val stringPoolInfo = findChunk(data, ResChunkTypes.RES_STRING_POOL_TYPE) ?: return
        val pool = StringPool.parse(data, stringPoolInfo.offset)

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

                val attrs = ArrayList<Attr>(attributeCount)
                var attrOff = extOff + attributeStart
                repeat(attributeCount) {
                    val attrNameIdx = u32(data, attrOff + 4)
                    val rawValueOff = attrOff + 8
                    val rawValue = u32(data, rawValueOff)
                    val dataTypeOff = attrOff + 15
                    val dataOff = attrOff + 16
                    val dataType = data[dataTypeOff].toInt() and 0xFF
                    // Only TYPE_STRING attributes carry a pool index we can safely repoint.
                    val stringIdx = if (dataType == ResChunkTypes.TYPE_STRING) u32(data, dataOff) else rawValue
                    val dataValue = u32(data, dataOff)
                    attrs.add(Attr(attrNameIdx, stringIdx, rawValueOff, dataTypeOff, dataOff, dataType, dataValue))
                    attrOff += attributeSize
                }

                if (!visit(tag, attrs)) return
            }

            pos += size
        }
    }

    /** Replaces the string pool chunk's bytes (which may change length) and fixes up the outer XML chunk's total size. */
    private fun spliceStringPool(data: ByteArray, poolOffset: Int, oldPoolSize: Int, newPoolBytes: ByteArray): ByteArray {
        val before = data.copyOfRange(0, poolOffset)
        val after = data.copyOfRange(poolOffset + oldPoolSize, data.size)
        val out = ByteBuffer.allocate(before.size + newPoolBytes.size + after.size).order(ByteOrder.LITTLE_ENDIAN)
        out.put(before)
        out.put(newPoolBytes)
        out.put(after)
        val result = out.array()
        // Fix up the top-level RES_XML_TYPE chunk size (offset 4, uint32).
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
}
