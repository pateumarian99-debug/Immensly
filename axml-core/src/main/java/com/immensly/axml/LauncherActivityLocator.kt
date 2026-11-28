package com.immensly.axml

/**
 * Finds the app's launcher `<activity>` - the one with an `<intent-filter>` containing
 * both `android.intent.action.MAIN` and `android.intent.category.LAUNCHER` - so app lock
 * can remove just that intent-filter (demoting the real activity from "launcher") and
 * install a new gate activity in its place.
 */
object LauncherActivityLocator {

    data class Result(val activityName: String, val intentFilterStartOffset: Int)

    private const val ACTION_MAIN = "android.intent.action.MAIN"
    private const val CATEGORY_LAUNCHER = "android.intent.category.LAUNCHER"

    private class Frame(val tag: String, val startOffset: Int, val attrs: Map<String, String>) {
        var hasMainAction = false
        var hasLauncherCategory = false
    }

    fun find(manifestBytes: ByteArray): Result? {
        val poolInfo = findChunk(manifestBytes, ResChunkTypes.RES_STRING_POOL_TYPE) ?: return null
        val pool = StringPool.parse(manifestBytes, poolInfo.offset)

        val stack = ArrayDeque<Frame>()
        var pos = 8
        while (pos + 8 <= manifestBytes.size) {
            val chunkType = u16(manifestBytes, pos)
            val size = u32(manifestBytes, pos + 4)
            if (size <= 0) break

            if (chunkType == ResChunkTypes.RES_XML_START_ELEMENT_TYPE) {
                val extOff = pos + 16
                val nameIdx = u32(manifestBytes, extOff + 4)
                val attributeStart = u16(manifestBytes, extOff + 8)
                val attributeSize = u16(manifestBytes, extOff + 10)
                val attributeCount = u16(manifestBytes, extOff + 12)
                val tag = pool.get(nameIdx)

                val attrs = HashMap<String, String>(attributeCount)
                var attrOff = extOff + attributeStart
                repeat(attributeCount) {
                    val attrNameIdx = u32(manifestBytes, attrOff + 4)
                    val dataType = manifestBytes[attrOff + 15].toInt() and 0xFF
                    if (dataType == ResChunkTypes.TYPE_STRING) {
                        attrs[pool.get(attrNameIdx)] = pool.get(u32(manifestBytes, attrOff + 16))
                    }
                    attrOff += attributeSize
                }

                val name = attrs["name"]
                if (tag == "action" && name == ACTION_MAIN) stack.lastOrNull { it.tag == "intent-filter" }?.hasMainAction = true
                if (tag == "category" && name == CATEGORY_LAUNCHER) stack.lastOrNull { it.tag == "intent-filter" }?.hasLauncherCategory = true

                stack.addLast(Frame(tag, pos, attrs))
            } else if (chunkType == ResChunkTypes.RES_XML_END_ELEMENT_TYPE) {
                val popped = stack.removeLastOrNull()
                if (popped != null && popped.tag == "intent-filter" && popped.hasMainAction && popped.hasLauncherCategory) {
                    val activityFrame = stack.lastOrNull { it.tag == "activity" }
                    val activityName = activityFrame?.attrs?.get("name")
                    if (activityName != null) {
                        return Result(activityName, popped.startOffset)
                    }
                }
            }
            pos += size
        }
        return null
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
}
