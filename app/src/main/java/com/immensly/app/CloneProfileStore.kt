package com.immensly.app

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Persists [CloneProfile]s as one JSON file per source package under
 * `filesDir/profiles/`, plus an optional sibling `.png` for the custom icon.
 * Deliberately avoids a JSON library dependency by using the platform's
 * built-in `org.json`.
 */
object CloneProfileStore {

    private fun profilesDir(context: Context): File =
        File(context.filesDir, "profiles").apply { mkdirs() }

    private fun sanitize(packageName: String): String = packageName.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun jsonFile(context: Context, packageName: String): File =
        File(profilesDir(context), "${sanitize(packageName)}.json")

    private fun iconFile(context: Context, packageName: String): File =
        File(profilesDir(context), "${sanitize(packageName)}.png")

    /** Builds the on-disk/export JSON for a profile. [iconBytes] is embedded inline (base64) only when exporting. */
    private fun toJson(profile: CloneProfile, hasIcon: Boolean, embeddedIconBytes: ByteArray?): JSONObject {
        val hooks = profile.hooks
        return JSONObject().apply {
            put("sourcePackageName", profile.sourcePackageName)
            put("label", profile.label)
            put("permissionsToRemove", JSONArray(profile.permissionsToRemove.toList()))
            put("componentsToRemove", JSONArray(profile.componentsToRemove.toList()))
            put("savedAt", profile.savedAt)
            put("hasIcon", hasIcon)
            put("tag", profile.tag)
            put("tagColor", profile.tagColor ?: JSONObject.NULL)
            if (embeddedIconBytes != null) {
                put("iconBase64", Base64.encodeToString(embeddedIconBytes, Base64.NO_WRAP))
            }
            put(
                "hooks",
                JSONObject().apply {
                    put("localeTag", hooks.localeTag)
                    put("timeZoneId", hooks.timeZoneId)
                    put("blockScreenshots", hooks.blockScreenshots)
                    put("forceDarkMode", hooks.forceDarkMode)
                    put("incognitoWipe", hooks.incognitoWipe)
                    put("appLock", hooks.appLock)
                    put("proxyHost", hooks.proxyHost)
                    put("proxyPort", hooks.proxyPort ?: JSONObject.NULL)
                    put("proxyIsSocks", hooks.proxyIsSocks)
                    put("spoofIdentifiers", hooks.spoofIdentifiers)
                    put("fakeLocation", hooks.fakeLocation)
                    put("fakeLatitude", hooks.fakeLatitude ?: JSONObject.NULL)
                    put("fakeLongitude", hooks.fakeLongitude ?: JSONObject.NULL)
                    put("notifChannelIsolation", hooks.notifChannelIsolation)
                },
            )
        }
    }

    fun save(context: Context, profile: CloneProfile, iconBytes: ByteArray?) {
        val json = toJson(profile, hasIcon = iconBytes != null || profile.hasIcon, embeddedIconBytes = null)
        jsonFile(context, profile.sourcePackageName).writeText(json.toString())

        if (iconBytes != null) {
            iconFile(context, profile.sourcePackageName).writeBytes(iconBytes)
        }
    }

    fun loadAll(context: Context): List<CloneProfile> {
        val dir = profilesDir(context)
        return dir.listFiles { f -> f.extension == "json" }
            ?.mapNotNull { runCatching { parse(it.readText()) }.getOrNull()?.first }
            ?.sortedByDescending { it.savedAt }
            ?: emptyList()
    }

    fun loadIcon(context: Context, packageName: String): ByteArray? {
        val file = iconFile(context, packageName)
        return if (file.exists()) file.readBytes() else null
    }

    fun delete(context: Context, packageName: String) {
        jsonFile(context, packageName).delete()
        iconFile(context, packageName).delete()
    }

    /**
     * Writes a single self-contained `.immprofile` (JSON, icon embedded as base64) file
     * for the given profile under `cacheDir/exports/`, ready to be shared via an Intent.
     * Returns null if no profile is saved for [packageName].
     */
    fun exportProfile(context: Context, packageName: String): File? {
        val profileFile = jsonFile(context, packageName)
        if (!profileFile.exists()) return null
        val (profile, _) = runCatching { parse(profileFile.readText()) }.getOrNull() ?: return null
        val iconBytes = loadIcon(context, packageName)

        val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val exportFile = File(exportsDir, "${sanitize(packageName)}.immprofile")
        val json = toJson(profile, hasIcon = iconBytes != null, embeddedIconBytes = iconBytes)
        exportFile.writeText(json.toString())
        return exportFile
    }

    /** Parses and saves a `.immprofile` bundle previously produced by [exportProfile]. Returns the imported profile. */
    fun importProfileBundle(context: Context, bundleBytes: ByteArray): CloneProfile {
        val (profile, iconBytes) = parse(bundleBytes.toString(Charsets.UTF_8))
        save(context, profile, iconBytes)
        return profile
    }

    /** Returns the profile and any embedded/sibling icon bytes described by [json]. */
    private fun parse(jsonText: String): Pair<CloneProfile, ByteArray?> {
        val json = JSONObject(jsonText)
        val hooksJson = json.getJSONObject("hooks")
        fun JSONObject.stringOrNull(key: String): String? = if (isNull(key)) null else getString(key)
        fun JSONObject.intOrNull(key: String): Int? = if (isNull(key)) null else getInt(key)
        fun JSONObject.doubleOrNull(key: String): Double? = if (isNull(key)) null else getDouble(key)
        fun JSONArray.toStringSet(): Set<String> = (0 until length()).map { getString(it) }.toSet()

        val hooks = HookUiOptions(
            localeTag = hooksJson.stringOrNull("localeTag"),
            timeZoneId = hooksJson.stringOrNull("timeZoneId"),
            blockScreenshots = hooksJson.getBoolean("blockScreenshots"),
            forceDarkMode = hooksJson.getBoolean("forceDarkMode"),
            incognitoWipe = hooksJson.getBoolean("incognitoWipe"),
            appLock = hooksJson.getBoolean("appLock"),
            proxyHost = hooksJson.stringOrNull("proxyHost"),
            proxyPort = hooksJson.intOrNull("proxyPort"),
            proxyIsSocks = hooksJson.getBoolean("proxyIsSocks"),
            spoofIdentifiers = hooksJson.getBoolean("spoofIdentifiers"),
            fakeLocation = hooksJson.getBoolean("fakeLocation"),
            fakeLatitude = hooksJson.doubleOrNull("fakeLatitude"),
            fakeLongitude = hooksJson.doubleOrNull("fakeLongitude"),
            notifChannelIsolation = hooksJson.has("notifChannelIsolation") && hooksJson.getBoolean("notifChannelIsolation"),
        )
        val profile = CloneProfile(
            sourcePackageName = json.getString("sourcePackageName"),
            label = json.getString("label"),
            permissionsToRemove = json.getJSONArray("permissionsToRemove").toStringSet(),
            componentsToRemove = json.getJSONArray("componentsToRemove").toStringSet(),
            hooks = hooks,
            hasIcon = json.optBoolean("hasIcon", false),
            savedAt = json.getLong("savedAt"),
            tag = if (json.has("tag") && !json.isNull("tag")) json.getString("tag") else null,
            tagColor = if (json.has("tagColor") && !json.isNull("tagColor")) json.getLong("tagColor") else null,
        )
        val iconBytes = if (json.has("iconBase64")) Base64.decode(json.getString("iconBase64"), Base64.NO_WRAP) else null
        return profile to iconBytes
    }
}
