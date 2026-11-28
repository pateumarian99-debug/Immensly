package com.immensly.app

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.immensly.apk.ApkCloner
import com.immensly.apk.ApkInspector
import com.immensly.apk.CloneRequest
import com.immensly.apk.HealthCheckAnalyzer
import com.immensly.apk.PermissionUsageAnalyzer
import com.immensly.apk.SplitPackageImporter
import com.immensly.apk.TransparencyReport
import com.immensly.axml.ManifestPatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

sealed interface CloneUiState {
    data object Idle : CloneUiState
    data object Loading : CloneUiState
    data class Success(val outputApk: File, val transparencyReportFile: File) : CloneUiState
    data class Error(val message: String) : CloneUiState
}

/** Mirrors [ManifestPatcher.HookOptions] as UI state; converted to it only when any toggle is on. */
data class HookUiOptions(
    val localeTag: String? = null,
    val timeZoneId: String? = null,
    val blockScreenshots: Boolean = false,
    val forceDarkMode: Boolean = false,
    val incognitoWipe: Boolean = false,
    val appLock: Boolean = false,
    val proxyHost: String? = null,
    val proxyPort: Int? = null,
    val proxyIsSocks: Boolean = false,
    val spoofIdentifiers: Boolean = false,
    val fakeLocation: Boolean = false,
    val fakeLatitude: Double? = null,
    val fakeLongitude: Double? = null,
    val notifChannelIsolation: Boolean = false,
) {
    val isAnyEnabled: Boolean
        get() = localeTag != null || timeZoneId != null || blockScreenshots || forceDarkMode ||
            incognitoWipe || appLock || (proxyHost != null && proxyPort != null) || spoofIdentifiers || fakeLocation ||
            notifChannelIsolation
}

class CloneViewModel(app: Application) : AndroidViewModel(app) {

    private val _installedApps = MutableStateFlow<List<InstalledApp>>(emptyList())
    val installedApps: StateFlow<List<InstalledApp>> = _installedApps.asStateFlow()

    private val _uiState = MutableStateFlow<CloneUiState>(CloneUiState.Idle)
    val uiState: StateFlow<CloneUiState> = _uiState.asStateFlow()

    private val _importedApp = MutableStateFlow<InstalledApp?>(null)
    val importedApp: StateFlow<InstalledApp?> = _importedApp.asStateFlow()

    private val _profiles = MutableStateFlow<Map<String, CloneProfile>>(emptyMap())
    /** Saved clone profiles keyed by source package name, for apps that have one. */
    val profiles: StateFlow<Map<String, CloneProfile>> = _profiles.asStateFlow()

    private val _permissionReport = MutableStateFlow<List<PermissionUsageAnalyzer.PermissionUsage>>(emptyList())
    /** Static permission-usage analysis for whichever app's options screen is currently open. */
    val permissionReport: StateFlow<List<PermissionUsageAnalyzer.PermissionUsage>> = _permissionReport.asStateFlow()

    private val _healthReport = MutableStateFlow<List<HealthCheckAnalyzer.Finding>>(emptyList())
    /** Pre-clone compatibility findings for whichever app's options screen is currently open. */
    val healthReport: StateFlow<List<HealthCheckAnalyzer.Finding>> = _healthReport.asStateFlow()

    fun analyzePermissions(app: InstalledApp) {
        _permissionReport.value = emptyList()
        viewModelScope.launch(Dispatchers.IO) {
            val report = runCatching {
                ApkInspector.inspectPermissions(File(app.sourceApkPath), app.splitApkPaths.map { File(it) })
            }.getOrDefault(emptyList())
            _permissionReport.value = report
        }
    }

    fun runHealthCheck(app: InstalledApp) {
        _healthReport.value = emptyList()
        viewModelScope.launch(Dispatchers.IO) {
            val report = runCatching {
                ApkInspector.inspectHealth(File(app.sourceApkPath), app.splitApkPaths.map { File(it) })
            }.getOrDefault(emptyList())
            _healthReport.value = report
        }
    }

    fun loadInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            _installedApps.value = InstalledAppsRepository.listLaunchableApps(getApplication<Application>().packageManager)
        }
    }

    fun loadProfiles() {
        viewModelScope.launch(Dispatchers.IO) {
            _profiles.value = CloneProfileStore.loadAll(getApplication()).associateBy { it.sourcePackageName }
        }
    }

    /** Saves the given clone configuration so it can be re-applied later, e.g. after an app update. */
    fun saveProfile(
        sourcePackageName: String,
        label: String,
        permissionsToRemove: Set<String>,
        componentsToRemove: Set<String>,
        hooks: HookUiOptions,
        iconBytes: ByteArray?,
        tag: String? = null,
        tagColor: Long? = null,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val profile = CloneProfile(
                sourcePackageName = sourcePackageName,
                label = label,
                permissionsToRemove = permissionsToRemove,
                componentsToRemove = componentsToRemove,
                hooks = hooks,
                hasIcon = iconBytes != null,
                tag = tag,
                tagColor = tagColor,
            )
            CloneProfileStore.save(getApplication(), profile, iconBytes)
            _profiles.value = _profiles.value + (sourcePackageName to profile)
        }
    }

    fun deleteProfile(sourcePackageName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            CloneProfileStore.delete(getApplication(), sourcePackageName)
            _profiles.value = _profiles.value - sourcePackageName
        }
    }

    fun loadProfileIcon(sourcePackageName: String): ByteArray? =
        CloneProfileStore.loadIcon(getApplication(), sourcePackageName)

    /** Produces a single shareable file bundling a saved profile's settings + icon; null if none is saved. */
    fun exportProfile(sourcePackageName: String): File? =
        CloneProfileStore.exportProfile(getApplication(), sourcePackageName)

    /** Imports a `.immprofile` file previously produced by [exportProfile] (e.g. shared from another device). */
    fun importProfileFile(uri: Uri) {
        viewModelScope.launch {
            try {
                val profile = withContext(Dispatchers.IO) {
                    val bytes = getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("couldn't read the picked file")
                    CloneProfileStore.importProfileBundle(getApplication(), bytes)
                }
                _profiles.value = _profiles.value + (profile.sourcePackageName to profile)
            } catch (t: Throwable) {
                _uiState.value = CloneUiState.Error(t.message ?: t.toString())
            }
        }
    }

    /**
     * Imports a single `.apk`, or a split bundle (`.apks`/`.xapk`/any zip of `.apk`
     * entries) picked by the user, so it can be cloned the same way as an installed app.
     * On success, sets [importedApp]; on failure, surfaces the error via [uiState].
     */
    fun importApkFile(uri: Uri, displayName: String) {
        viewModelScope.launch {
            try {
                val app = withContext(Dispatchers.IO) {
                    val context = getApplication<Application>()
                    val importsDir = File(context.cacheDir, "imports").apply { mkdirs() }
                    val incoming = File(importsDir, "incoming-${System.currentTimeMillis()}-${displayName.substringAfterLast('/')}")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        incoming.outputStream().use { input.copyTo(it) }
                    } ?: error("couldn't read the picked file")

                    val isBundle = listOf(".apks", ".xapk", ".zip").any { displayName.endsWith(it, ignoreCase = true) }
                    if (isBundle) {
                        val extractDir = File(importsDir, "bundle-${System.currentTimeMillis()}")
                        val imported = SplitPackageImporter.importBundle(incoming, extractDir)
                        buildImportedApp(imported.base, imported.splits, displayName)
                    } else {
                        buildImportedApp(incoming, emptyList(), displayName)
                    }
                }
                _importedApp.value = app
            } catch (t: Throwable) {
                _uiState.value = CloneUiState.Error(t.message ?: t.toString())
            }
        }
    }

    private fun buildImportedApp(baseApk: File, splits: List<File>, displayName: String): InstalledApp {
        val packageName = ZipFile(baseApk).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml") ?: error("not a valid APK (no AndroidManifest.xml)")
            val bytes = zip.getInputStream(entry).use { it.readBytes() }
            ManifestPatcher.readPackageName(bytes) ?: error("couldn't read the package name from the manifest")
        }
        return InstalledApp(
            packageName = packageName,
            label = displayName.substringBeforeLast('.'),
            icon = null,
            sourceApkPath = baseApk.absolutePath,
            splitApkPaths = splits.map { it.absolutePath },
        )
    }

    fun clearImportedApp() {
        _importedApp.value = null
    }

    fun cloneApp(
        target: InstalledApp,
        newLabel: String,
        permissionsToRemove: Set<String>,
        newIconBytes: ByteArray? = null,
        componentsToRemove: Set<String> = emptySet(),
        hooks: HookUiOptions = HookUiOptions(),
    ) {
        viewModelScope.launch {
            _uiState.value = CloneUiState.Loading
            try {
                val (outputApk, reportFile) = withContext(Dispatchers.IO) {
                    val cloneId = UUID.randomUUID().toString().take(8)
                    val newPackageName = "${target.packageName}.clone$cloneId"

                    val outputDir = File(getApplication<Application>().cacheDir, "clones").apply { mkdirs() }
                    val output = File(outputDir, "$newPackageName.apk")
                    val keystoreFile = File(getApplication<Application>().filesDir, "signing/clone.p12")

                    val request = CloneRequest(
                        sourceApk = File(target.sourceApkPath),
                        newPackageName = newPackageName,
                        newAppLabel = newLabel,
                        permissionsToRemove = permissionsToRemove,
                        componentsToRemove = componentsToRemove,
                        cloneId = cloneId,
                        newIconBytes = newIconBytes,
                        additionalSplitApks = target.splitApkPaths.map { File(it) },
                        hooks = if (hooks.isAnyEnabled) {
                            ManifestPatcher.HookOptions(
                                localeTag = hooks.localeTag,
                                timeZoneId = hooks.timeZoneId,
                                blockScreenshots = hooks.blockScreenshots,
                                forceDarkMode = hooks.forceDarkMode,
                                incognitoWipe = hooks.incognitoWipe,
                                appLock = hooks.appLock,
                                proxyHost = hooks.proxyHost,
                                proxyPort = hooks.proxyPort,
                                proxyType = if (hooks.proxyIsSocks) ManifestPatcher.ProxyKind.SOCKS else ManifestPatcher.ProxyKind.HTTP,
                                spoofIdentifiers = hooks.spoofIdentifiers,
                                fakeLocation = hooks.fakeLocation,
                                fakeLatitude = hooks.fakeLatitude,
                                fakeLongitude = hooks.fakeLongitude,
                                notifChannelIsolation = hooks.notifChannelIsolation,
                            )
                        } else {
                            null
                        },
                    )

                    ApkCloner.clone(request = request, outputApk = output, keystoreFile = keystoreFile)

                    val report = TransparencyReport.generate(
                        sourcePackageName = target.packageName,
                        sourceLabel = target.label,
                        request = request,
                    )
                    val reportFile = File(outputDir, "$newPackageName.transparency.txt")
                    reportFile.writeText(report)

                    output to reportFile
                }
                _uiState.value = CloneUiState.Success(outputApk, reportFile)
            } catch (t: Throwable) {
                _uiState.value = CloneUiState.Error(t.message ?: t.toString())
            }
        }
    }

    fun resetState() {
        _uiState.value = CloneUiState.Idle
    }
}

