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
        /** `android:name` values (exactly as declared in the original manifest, relative or qualified) to drop entirely. */
        val componentsToRemove: Set<String> = emptySet(),
        /** Appended (dot-separated) to every provider authority to keep clones installable side by side. */
        val authoritySuffix: String? = null,
        /** Non-null to inject the prebuilt hook dex and wire it up; see [HookOptions]. */
        val hooks: HookOptions? = null,
    )

    /**
     * Options for the injected `com.immensly.hook` dex (see the `:hook` module). None of
     * these touch the original app's own classes - they add one new Application and, for
     * app lock, one new Activity, both running alongside the untouched original code.
     */
    data class HookOptions(
        val localeTag: String? = null,
        val timeZoneId: String? = null,
        val blockScreenshots: Boolean = false,
        val forceDarkMode: Boolean = false,
        val incognitoWipe: Boolean = false,
        val appLock: Boolean = false,
        /** Routes the clone's java.net traffic (HttpURLConnection/OkHttp-default) through a user-supplied proxy. */
        val proxyHost: String? = null,
        val proxyPort: Int? = null,
        val proxyType: ProxyKind = ProxyKind.HTTP,
        /** Redirects device-identifier getters (IMEI/Android ID/MAC/serial/etc.) in the
         *  app's own dex to per-clone fake values; see [com.immensly.dex.IdentitySpoofRedirector]. */
        val spoofIdentifiers: Boolean = false,
        /** Redirects LocationManager's acquisition calls to a fixed fake fix; see [com.immensly.dex.FakeLocationRedirector]. */
        val fakeLocation: Boolean = false,
        /** Explicit fake coordinates; null means "derive a stable one from the clone's package name". */
        val fakeLatitude: Double? = null,
        val fakeLongitude: Double? = null,
        /** Prefixes every notification channel this clone creates with its own app label,
         *  so system notification settings are easy to tell apart across clones; see
         *  [com.immensly.dex.NotificationChannelRedirector]. */
        val notifChannelIsolation: Boolean = false,
    )

    enum class ProxyKind { HTTP, SOCKS }

    private const val HOOK_APPLICATION_CLASS = "com.immensly.hook.HookApplication"
    private const val HOOK_LOCK_ACTIVITY_CLASS = "com.immensly.hook.LockActivity"
    private const val HOOK_WIPE_SERVICE_CLASS = "com.immensly.hook.IncognitoWipeService"
    private const val META_ORIGINAL_APPLICATION = "immensly.originalApplication"
    private const val META_ORIGINAL_LAUNCHER = "immensly.originalLauncherActivity"
    private const val META_LOCALE_TAG = "immensly.localeTag"
    private const val META_TIMEZONE_ID = "immensly.timeZoneId"
    private const val META_BLOCK_SCREENSHOTS = "immensly.blockScreenshots"
    private const val META_FORCE_DARK_MODE = "immensly.forceDarkMode"
    private const val META_INCOGNITO_WIPE = "immensly.incognitoWipe"
    private const val META_PROXY_HOST = "immensly.proxyHost"
    private const val META_PROXY_PORT = "immensly.proxyPort"
    private const val META_PROXY_TYPE = "immensly.proxyType"
    private const val META_SPOOF_IDENTIFIERS = "immensly.spoofIdentifiers"
    private const val META_FAKE_LOCATION = "immensly.fakeLocation"
    private const val META_FAKE_LATITUDE = "immensly.fakeLatitude"
    private const val META_FAKE_LONGITUDE = "immensly.fakeLongitude"
    private const val META_NOTIF_CHANNEL_ISOLATION = "immensly.notifChannelIsolation"

    fun patch(manifestBytes: ByteArray, options: Options): ByteArray {
        require(manifestBytes.size >= 8) { "manifest too small" }
        require(u16(manifestBytes, 0) == ResChunkTypes.RES_XML_TYPE) { "not a binary AndroidManifest.xml" }

        // Structurally drop any <uses-permission> whose name is being removed, rather than
        // just neutralizing its value - this physically deletes the element subtree.
        var pruned = if (options.permissionsToRemove.isEmpty()) {
            manifestBytes
        } else {
            ElementPruner.prune(manifestBytes) { tag, attrValues ->
                tag == "uses-permission" && attrValues["name"] in options.permissionsToRemove
            }
        }
        if (options.componentsToRemove.isNotEmpty()) {
            pruned = ElementPruner.prune(pruned) { tag, attrValues ->
                tag in COMPONENT_TAGS && attrValues["name"] in options.componentsToRemove
            }
        }

        val stringPoolInfo = findChunk(pruned, ResChunkTypes.RES_STRING_POOL_TYPE)
            ?: error("string pool chunk not found")
        val pool = StringPool.parse(pruned, stringPoolInfo.offset)

        val originalPackageName = readOriginalPackageName(pruned, pool)
            ?: error("manifest <manifest> element has no package attribute")

        var withHooks = pruned
        if (options.hooks != null) {
            withHooks = applyHooks(withHooks, pool, originalPackageName, options.hooks)
        }

        val patched = withHooks.copyOf()
        mutateNodes(patched, pool, originalPackageName, options)

        val newPoolBytes = pool.toChunkBytes()
        return spliceStringPool(patched, stringPoolInfo.offset, stringPoolInfo.size, newPoolBytes)
    }

    // ---- hook dex wiring (app lock, locale/timezone spoof, screenshot block, incognito wipe) ----

    private fun applyHooks(data: ByteArray, pool: StringPool, originalPackageName: String, hooks: HookOptions): ByteArray {
        var result = data

        // 1. Remember the app's own Application subclass (if any) so HookApplication can
        // delegate to it by reflection, then redirect <application android:name> to ours.
        val originalApplicationClass = readApplicationClassName(result, pool)?.let { qualify(it, originalPackageName) }

        // 2. App lock: demote the real launcher activity and install LockActivity as the
        // new one, remembering which activity to forward to once unlocked.
        var originalLauncherActivity: String? = null
        if (hooks.appLock) {
            val launcher = LauncherActivityLocator.find(result)
            if (launcher != null) {
                originalLauncherActivity = qualify(launcher.activityName, originalPackageName)
                result = ElementPruner.pruneAt(result, launcher.intentFilterStartOffset)

                val mainAction = AxmlElementBuilder.buildElement(
                    pool, "action", listOf(AxmlElementBuilder.StringAttr("name", "android.intent.action.MAIN")),
                )
                val launcherCategory = AxmlElementBuilder.buildElement(
                    pool, "category", listOf(AxmlElementBuilder.StringAttr("name", "android.intent.category.LAUNCHER")),
                )
                val intentFilter = AxmlElementBuilder.buildElement(pool, "intent-filter", children = listOf(mainAction, launcherCategory))
                val launcherMeta = AxmlElementBuilder.buildElement(
                    pool, "meta-data",
                    listOf(AxmlElementBuilder.StringAttr("name", META_ORIGINAL_LAUNCHER), AxmlElementBuilder.StringAttr("value", originalLauncherActivity)),
                )
                val lockActivity = AxmlElementBuilder.buildElement(
                    pool, "activity",
                    listOf(
                        AxmlElementBuilder.StringAttr("name", HOOK_LOCK_ACTIVITY_CLASS),
                        AxmlElementBuilder.StringAttr("exported", "true"),
                    ),
                    children = listOf(intentFilter, launcherMeta),
                )
                result = AxmlElementBuilder.insertFirstChild(result, pool, "application", lockActivity)
            }
            // if no launcher activity could be identified, app lock is silently skipped -
            // nothing to gate, and we never want a failed lookup to break the clone.
        }

        // 3. Incognito auto-wipe needs its own started Service to reliably observe task removal.
        if (hooks.incognitoWipe) {
            val wipeService = AxmlElementBuilder.buildElement(
                pool, "service", listOf(AxmlElementBuilder.StringAttr("name", HOOK_WIPE_SERVICE_CLASS), AxmlElementBuilder.StringAttr("exported", "false")),
            )
            result = AxmlElementBuilder.insertFirstChild(result, pool, "application", wipeService)
        }

        // 4. Config meta-data HookApplication reads at startup.
        val metaAttrs = buildList {
            if (originalApplicationClass != null) add(META_ORIGINAL_APPLICATION to originalApplicationClass)
            if (hooks.localeTag != null) add(META_LOCALE_TAG to hooks.localeTag)
            if (hooks.timeZoneId != null) add(META_TIMEZONE_ID to hooks.timeZoneId)
            if (hooks.blockScreenshots) add(META_BLOCK_SCREENSHOTS to "true")
            if (hooks.forceDarkMode) add(META_FORCE_DARK_MODE to "true")
            if (hooks.incognitoWipe) add(META_INCOGNITO_WIPE to "true")
            if (hooks.proxyHost != null && hooks.proxyPort != null) {
                add(META_PROXY_HOST to hooks.proxyHost)
                add(META_PROXY_PORT to hooks.proxyPort.toString())
                add(META_PROXY_TYPE to hooks.proxyType.name)
            }
            if (hooks.spoofIdentifiers) add(META_SPOOF_IDENTIFIERS to "true")
            if (hooks.fakeLocation) {
                add(META_FAKE_LOCATION to "true")
                if (hooks.fakeLatitude != null) add(META_FAKE_LATITUDE to hooks.fakeLatitude.toString())
                if (hooks.fakeLongitude != null) add(META_FAKE_LONGITUDE to hooks.fakeLongitude.toString())
            }
            if (hooks.notifChannelIsolation) add(META_NOTIF_CHANNEL_ISOLATION to "true")
        }
        for ((name, value) in metaAttrs) {
            val metaData = AxmlElementBuilder.buildElement(
                pool, "meta-data", listOf(AxmlElementBuilder.StringAttr("name", name), AxmlElementBuilder.StringAttr("value", value)),
            )
            result = AxmlElementBuilder.insertFirstChild(result, pool, "application", metaData)
        }

        // 5. Finally, point <application android:name> at our injected class.
        result = AxmlElementBuilder.ensureStringAttribute(result, pool, "application", "name", HOOK_APPLICATION_CLASS)
        return result
    }

    private fun qualify(name: String, originalPackageName: String): String =
        if (name.startsWith(".")) originalPackageName + name else name

    private fun readApplicationClassName(data: ByteArray, pool: StringPool): String? {
        var result: String? = null
        walkElements(data, pool) { tag, attrs ->
            if (tag == "application") {
                for (a in attrs) {
                    if (pool.get(a.nameIdx) == "name" && a.dataType == ResChunkTypes.TYPE_STRING) {
                        result = pool.get(a.stringIdx)
                        return@walkElements false
                    }
                }
            }
            true
        }
        return result
    }

    // ---- pass 1: read the original package name before any mutation ----

    /** Reads just the `<manifest package>` attribute from any (unpatched) binary manifest's bytes. */
    fun readPackageName(data: ByteArray): String? {
        val poolOffset = findChunk(data, ResChunkTypes.RES_STRING_POOL_TYPE)!!.offset
        return readOriginalPackageName(data, StringPool.parse(data, poolOffset))
    }

    /** Reads every `<uses-permission android:name="...">` value from a binary manifest. */
    fun readUsesPermissions(data: ByteArray): List<String> {
        val poolOffset = findChunk(data, ResChunkTypes.RES_STRING_POOL_TYPE)!!.offset
        val pool = StringPool.parse(data, poolOffset)
        val result = mutableListOf<String>()
        walkElements(data, pool) { tag, attrs ->
            if (tag == "uses-permission" || tag == "uses-permission-sdk-23") {
                for (a in attrs) {
                    if (pool.get(a.nameIdx) == "name") {
                        result.add(pool.get(a.stringIdx))
                    }
                }
            }
            true
        }
        return result
    }

    /** Test-only convenience: reads just the `<manifest package>` attribute from any manifest bytes. */
    internal fun readOriginalPackageNameForTest(data: ByteArray): String? = readPackageName(data)

    private fun readOriginalPackageName(data: ByteArray, pool: StringPool): String? {
        var result: String? = null
        walkElements(data, pool) { tag, attrs ->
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
        walkElements(manifestBytes, pool) { tag, attrs ->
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
        walkElements(data, pool) { tag, attrs ->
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
    private fun walkElements(data: ByteArray, pool: StringPool? = null, visit: (tag: String, attrs: List<Attr>) -> Boolean) {
        val resolvedPool = pool ?: run {
            val stringPoolInfo = findChunk(data, ResChunkTypes.RES_STRING_POOL_TYPE) ?: return
            StringPool.parse(data, stringPoolInfo.offset)
        }
        walkElementsInternal(data, resolvedPool, visit)
    }

    private fun walkElementsInternal(data: ByteArray, pool: StringPool, visit: (tag: String, attrs: List<Attr>) -> Boolean) {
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
