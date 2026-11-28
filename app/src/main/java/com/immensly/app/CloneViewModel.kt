package com.immensly.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.immensly.apk.ApkCloner
import com.immensly.apk.CloneRequest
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
                            cloneId = cloneId,
                            newIconBytes = newIconBytes,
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
