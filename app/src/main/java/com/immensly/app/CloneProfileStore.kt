package com.immensly.app

import android.content.Context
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

    fun save(context: Context, profile: CloneProfile, iconBytes: ByteArray?) {
        val hooks = profile.hooks
        val json = JSONObject().apply {
            put("sourcePackageName", profile.sourcePackageName)
            put("label", profile.label)
            put("permissionsToRemove", JSONArray(profile.permissionsToRemove.toList()))
            put("componentsToRemove", JSONArray(profile.componentsToRemove.toList()))
            put("savedAt", profile.savedAt)
            put("hasIcon", iconBytes != null || profile.hasIcon)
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
                },
            )
        }
        jsonFile(context, profile.sourcePackageName).writeText(json.toString())

        if (iconBytes != null) {
            iconFile(context, profile.sourcePackageName).writeBytes(iconBytes)
        }
    }

    fun loadAll(context: Context): List<CloneProfile> {
        val dir = profilesDir(context)
        return dir.listFiles { f -> f.extension == "json" }
            ?.mapNotNull { runCatching { parse(it) }.getOrNull() }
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

    private fun parse(file: File): CloneProfile {
        val json = JSONObject(file.readText())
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
        )
        return CloneProfile(
            sourcePackageName = json.getString("sourcePackageName"),
            label = json.getString("label"),
            permissionsToRemove = json.getJSONArray("permissionsToRemove").toStringSet(),
            componentsToRemove = json.getJSONArray("componentsToRemove").toStringSet(),
            hooks = hooks,
            hasIcon = json.optBoolean("hasIcon", false),
            savedAt = json.getLong("savedAt"),
        )
    }
}
