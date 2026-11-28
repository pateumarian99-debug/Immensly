package com.immensly.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable

/** A single installed, launchable app the user can pick as a clone source. */
data class InstalledApp(
    val packageName: String,
    val label: String,
    val icon: Drawable?,
    val sourceApkPath: String,
    /** Other split APK paths belonging to this install (density/ABI/locale config splits, feature splits). */
    val splitApkPaths: List<String> = emptyList(),
)

object InstalledAppsRepository {
    fun listLaunchableApps(pm: PackageManager): List<InstalledApp> {
        val launchIntent = android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
            addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        }
        val resolved = pm.queryIntentActivities(launchIntent, 0)

        return resolved
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 || (it.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0 }
            .map { app ->
                InstalledApp(
                    packageName = app.packageName,
                    label = pm.getApplicationLabel(app).toString(),
                    icon = runCatching { pm.getApplicationIcon(app) }.getOrNull(),
                    sourceApkPath = app.sourceDir,
                    splitApkPaths = app.splitSourceDirs?.toList() ?: emptyList(),
                )
            }
            .sortedBy { it.label.lowercase() }
    }
}
