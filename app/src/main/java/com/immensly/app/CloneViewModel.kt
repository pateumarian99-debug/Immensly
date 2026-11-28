package com.immensly.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.immensly.apk.ApkCloner
import com.immensly.apk.CloneRequest
import com.immensly.axml.ManifestPatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

sealed interface CloneUiState {
    data object Idle : CloneUiState
    data object Loading : CloneUiState
    data class Success(val outputApk: File) : CloneUiState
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
) {
    val isAnyEnabled: Boolean
        get() = localeTag != null || timeZoneId != null || blockScreenshots || forceDarkMode ||
            incognitoWipe || appLock || (proxyHost != null && proxyPort != null) || spoofIdentifiers
}

class CloneViewModel(app: Application) : AndroidViewModel(app) {

    private val _installedApps = MutableStateFlow<List<InstalledApp>>(emptyList())
    val installedApps: StateFlow<List<InstalledApp>> = _installedApps.asStateFlow()

    private val _uiState = MutableStateFlow<CloneUiState>(CloneUiState.Idle)
    val uiState: StateFlow<CloneUiState> = _uiState.asStateFlow()

    fun loadInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            _installedApps.value = InstalledAppsRepository.listLaunchableApps(getApplication<Application>().packageManager)
        }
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
                val outputApk = withContext(Dispatchers.IO) {
                    val cloneId = UUID.randomUUID().toString().take(8)
                    val newPackageName = "${target.packageName}.clone$cloneId"

                    val outputDir = File(getApplication<Application>().cacheDir, "clones").apply { mkdirs() }
                    val output = File(outputDir, "$newPackageName.apk")
                    val keystoreFile = File(getApplication<Application>().filesDir, "signing/clone.p12")

                    ApkCloner.clone(
                        request = CloneRequest(
                            sourceApk = File(target.sourceApkPath),
                            newPackageName = newPackageName,
                            newAppLabel = newLabel,
                            permissionsToRemove = permissionsToRemove,
                            componentsToRemove = componentsToRemove,
                            cloneId = cloneId,
                            newIconBytes = newIconBytes,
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
                                )
                            } else {
                                null
                            },
                        ),
                        outputApk = output,
                        keystoreFile = keystoreFile,
                    )
                    output
                }
                _uiState.value = CloneUiState.Success(outputApk)
            } catch (t: Throwable) {
                _uiState.value = CloneUiState.Error(t.message ?: t.toString())
            }
        }
    }

    fun resetState() {
        _uiState.value = CloneUiState.Idle
    }
}

