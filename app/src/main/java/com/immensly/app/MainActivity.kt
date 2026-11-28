@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.immensly.app

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val viewModel: CloneViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.loadInstalledApps()
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ImmenslyApp(viewModel)
                }
            }
        }
    }
}

@Composable
fun ImmenslyApp(viewModel: CloneViewModel) {
    val apps by viewModel.installedApps.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf<InstalledApp?>(null) }

    Scaffold(topBar = { TopAppBar(title = { Text("Immensly") }) }) { padding ->
        Column(modifier = Modifier.padding(padding)) {
            val current = selected
            when {
                current == null -> AppListScreen(apps = apps, onSelect = { selected = it })
                else -> CloneOptionsScreen(
                    app = current,
                    uiState = uiState,
                    onBack = { selected = null; viewModel.resetState() },
                    onClone = { label, perms, icon -> viewModel.cloneApp(current, label, perms, icon) },
                )
            }
        }
    }
}

@Composable
private fun AppListScreen(apps: List<InstalledApp>, onSelect: (InstalledApp) -> Unit) {
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        items(apps) { app ->
            ListItem(
                headlineContent = { Text(app.label) },
                supportingContent = { Text(app.packageName) },
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(onClick = { onSelect(app) }) { Text("Clone") }
        }
    }
}

@Composable
private fun CloneOptionsScreen(
    app: InstalledApp,
    uiState: CloneUiState,
    onBack: () -> Unit,
    onClone: (newLabel: String, permissionsToRemove: Set<String>, newIconBytes: ByteArray?) -> Unit,
) {
    var label by remember { mutableStateOf(app.label + " Clone") }
    var iconBytes by remember { mutableStateOf<ByteArray?>(null) }
    val context = LocalContext.current

    val pickIconLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            iconBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }
    }

    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onBack) { Text("< Back") }
        Text("Cloning ${app.label} (${app.packageName})")
        TextField(value = label, onValueChange = { label = it }, label = { Text("New app name") })

        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            val bytes = iconBytes
            if (bytes != null) {
                val bitmap = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                if (bitmap != null) {
                    Image(bitmap = bitmap.asImageBitmap(), contentDescription = "New icon", modifier = Modifier.size(48.dp))
                }
            }
            TextButton(onClick = { pickIconLauncher.launch("image/*") }) {
                Text(if (iconBytes == null) "Pick custom icon (optional)" else "Change icon")
            }
        }

        when (uiState) {
            is CloneUiState.Idle -> {
                Button(onClick = { onClone(label, emptySet(), iconBytes) }) { Text("Create clone") }
            }
            is CloneUiState.Loading -> {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.padding(end = 8.dp))
                    Text("Building clone...")
                }
            }
            is CloneUiState.Success -> {
                Text("Clone ready: ${uiState.outputApk.name}")
                Button(onClick = {
                    val uri: Uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        uiState.outputApk,
                    )
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                }) { Text("Install clone") }
            }
            is CloneUiState.Error -> {
                Text("Failed: ${uiState.message}")
            }
        }
    }
}
