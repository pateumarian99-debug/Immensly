package com.immensly.axml

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One resolved resource table entry: which type/name it is, and (if a file-based resource) its asset path. */
data class ResourceEntry(val typeName: String, val entryName: String, val filePath: String?)

/**
 * Read-only resolver for `resources.arsc` (RES_TABLE_TYPE). Only supports what's needed
 * to look up a resource id (as used by e.g. the `android:icon` manifest attribute) and
 * find every per-configuration file path it points to - enough to replace icon/asset
 * files without needing to rewrite the resource table itself.
 */
object ResourceTableIndex {
    private const val RES_TABLE_TYPE = 0x0002
    private const val RES_TABLE_PACKAGE_TYPE = 0x0200
    private const val RES_TABLE_TYPE_TYPE = 0x0201
    private const val RES_TABLE_TYPE_SPEC_TYPE = 0x0202
    private const val FLAG_COMPLEX = 0x0001

    /** Resolves every per-density/config variant of [resourceId] (e.g. from an `android:icon` reference). */
    fun resolveEntries(arsc: ByteArray, resourceId: Int): List<ResourceEntry> {
        require(u16(arsc, 0) == RES_TABLE_TYPE) { "not a resources.arsc" }
        val packageId = (resourceId ushr 24) and 0xFF
        val typeId = (resourceId ushr 16) and 0xFF
        val entryId = resourceId and 0xFFFF

        val globalPool = StringPool.parse(arsc, 12) // header(8) + packageCount(4), pool starts right after
        val results = mutableListOf<ResourceEntry>()

        var pos = 8 + 4 // skip top header + packageCount
        while (pos + 8 <= arsc.size) {
            val chunkType = u16(arsc, pos)
            val chunkSize = u32(arsc, pos + 4)
            if (chunkSize <= 0) break
            if (chunkType == RES_TABLE_PACKAGE_TYPE) {
                val pkgIdField = u32(arsc, pos + 8) and 0xFF
                if (pkgIdField == packageId) {
                    readPackage(arsc, pos, chunkSize, globalPool, typeId, entryId, results)
                }
            }
            pos += chunkSize
        }
        return results
    }

    private fun readPackage(
        data: ByteArray,
        pkgOffset: Int,
        pkgSize: Int,
        globalPool: StringPool,
        targetTypeId: Int,
        targetEntryId: Int,
        out: MutableList<ResourceEntry>,
    ) {
        val headerSize = u16(data, pkgOffset + 2)
        var pos = pkgOffset + headerSize
        val end = pkgOffset + pkgSize

        var typeStrings: StringPool? = null
        var keyStrings: StringPool? = null

        while (pos + 8 <= end) {
            val chunkType = u16(data, pos)
            val chunkSize = u32(data, pos + 4)
            if (chunkSize <= 0) break
            when (chunkType) {
                ResChunkTypes.RES_STRING_POOL_TYPE -> {
                    val pool = StringPool.parse(data, pos)
                    if (typeStrings == null) typeStrings = pool else if (keyStrings == null) keyStrings = pool
                }
                RES_TABLE_TYPE_TYPE -> {
                    val typeId = data[pos + 8].toInt() and 0xFF
                    if (typeId == targetTypeId && typeStrings != null && keyStrings != null) {
                        readType(data, pos, chunkSize, typeStrings, keyStrings, globalPool, targetEntryId, typeId, out)
                    }
                }
            }
            pos += chunkSize
        }
    }

    private fun readType(
        data: ByteArray,
        typeOffset: Int,
        typeSize: Int,
        typeStrings: StringPool,
        keyStrings: StringPool,
        globalPool: StringPool,
        targetEntryId: Int,
        typeId: Int,
        out: MutableList<ResourceEntry>,
    ) {
        val headerSize = u16(data, typeOffset + 2)
        val entryCount = u32(data, typeOffset + 12)
        val entriesStart = u32(data, typeOffset + 16)
        if (targetEntryId >= entryCount) return

        // ResTable_config struct starts right after the fixed fields above; its own
        // `size` field (first uint32) tells us where the offsets array begins: at
        // typeOffset + headerSize (headerSize already accounts for the config struct).
        val offsetsStart = typeOffset + headerSize
        val entryOffsetSlot = offsetsStart + targetEntryId * 4
        if (entryOffsetSlot + 4 > typeOffset + typeSize) return
        val entryRelOffset = u32(data, entryOffsetSlot)
        if (entryRelOffset == -1) return // NO_ENTRY for this config

        val entryOffset = typeOffset + entriesStart + entryRelOffset
        val entrySize = u16(data, entryOffset)
        val flags = u16(data, entryOffset + 2)
        val keyIdx = u32(data, entryOffset + 4)
        val entryName = keyStrings.get(keyIdx)
        val typeName = typeStrings.get(typeId - 1)

        if ((flags and FLAG_COMPLEX) != 0) {
            out.add(ResourceEntry(typeName, entryName, filePath = null)) // complex/bag entry, not file-based
            return
        }

        val valueOffset = entryOffset + entrySize
        val dataType = data[valueOffset + 3].toInt() and 0xFF
        val valueData = u32(data, valueOffset + 4)
        val filePath = if (dataType == ResChunkTypes.TYPE_STRING) globalPool.get(valueData) else null
        out.add(ResourceEntry(typeName, entryName, filePath))
    }

    private fun u16(data: ByteArray, off: Int): Int =
        (data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)

    private fun u32(data: ByteArray, off: Int): Int =
        (data[off].toInt() and 0xFF) or
            ((data[off + 1].toInt() and 0xFF) shl 8) or
            ((data[off + 2].toInt() and 0xFF) shl 16) or
            ((data[off + 3].toInt() and 0xFF) shl 24)
}
