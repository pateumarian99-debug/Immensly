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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import android.provider.OpenableColumns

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
    val importedApp by viewModel.importedApp.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf<InstalledApp?>(null) }
    val context = LocalContext.current

    LaunchedEffect(importedApp) {
        importedApp?.let { selected = it }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val name = queryDisplayName(context, uri) ?: uri.lastPathSegment ?: "import.apk"
            viewModel.importApkFile(uri, name)
        }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Immensly") }) }) { padding ->
        Column(modifier = Modifier.padding(padding)) {
            val current = selected
            when {
                current == null -> AppListScreen(
                    apps = apps,
                    onSelect = { selected = it },
                    onImportFile = { importLauncher.launch(arrayOf("*/*")) },
                )
                else -> CloneOptionsScreen(
                    app = current,
                    uiState = uiState,
                    onBack = { selected = null; viewModel.resetState(); viewModel.clearImportedApp() },
                    onClone = { label, perms, icon, hooks -> viewModel.cloneApp(current, label, perms, icon, hooks = hooks) },
                )
            }
        }
    }
}

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()
}


@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Text(label)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun AppListScreen(apps: List<InstalledApp>, onSelect: (InstalledApp) -> Unit, onImportFile: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize()) {
        TextButton(onClick = onImportFile) { Text("Import .apk / .apks / .xapk file") }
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
}

@Composable
private fun CloneOptionsScreen(
    app: InstalledApp,
    uiState: CloneUiState,
    onBack: () -> Unit,
    onClone: (newLabel: String, permissionsToRemove: Set<String>, newIconBytes: ByteArray?, hooks: HookUiOptions) -> Unit,
) {
    var label by remember { mutableStateOf(app.label + " Clone") }
    var iconBytes by remember { mutableStateOf<ByteArray?>(null) }
    var appLock by remember { mutableStateOf(false) }
    var incognitoWipe by remember { mutableStateOf(false) }
    var blockScreenshots by remember { mutableStateOf(false) }
    var forceDarkMode by remember { mutableStateOf(false) }
    var localeTag by remember { mutableStateOf("") }
    var timeZoneId by remember { mutableStateOf("") }
    var proxyHost by remember { mutableStateOf("") }
    var proxyPort by remember { mutableStateOf("") }
    var proxyIsSocks by remember { mutableStateOf(false) }
    var spoofIdentifiers by remember { mutableStateOf(false) }
    var fakeLocation by remember { mutableStateOf(false) }
    var fakeLatitude by remember { mutableStateOf("") }
    var fakeLongitude by remember { mutableStateOf("") }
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

        Text("Privacy & identity", style = MaterialTheme.typography.titleSmall)
        ToggleRow(label = "App lock (PIN gate)", checked = appLock, onCheckedChange = { appLock = it })
        ToggleRow(label = "Incognito (wipe data on close)", checked = incognitoWipe, onCheckedChange = { incognitoWipe = it })
        ToggleRow(label = "Block screenshots / screen recording", checked = blockScreenshots, onCheckedChange = { blockScreenshots = it })
        ToggleRow(label = "Force dark mode", checked = forceDarkMode, onCheckedChange = { forceDarkMode = it })
        TextField(
            value = localeTag,
            onValueChange = { localeTag = it },
            label = { Text("Override locale (e.g. ja-JP, optional)") },
        )
        TextField(
            value = timeZoneId,
            onValueChange = { timeZoneId = it },
            label = { Text("Override timezone (e.g. Asia/Tokyo, optional)") },
        )
        TextField(
            value = proxyHost,
            onValueChange = { proxyHost = it },
            label = { Text("Proxy host (optional)") },
        )
        TextField(
            value = proxyPort,
            onValueChange = { proxyPort = it.filter { c -> c.isDigit() } },
            label = { Text("Proxy port (optional)") },
        )
        ToggleRow(label = "Proxy is SOCKS (unchecked = HTTP)", checked = proxyIsSocks, onCheckedChange = { proxyIsSocks = it })
        Text(
            "Proxy routes this clone's HttpURLConnection/OkHttp-default traffic only - not raw sockets or native networking.",
            style = MaterialTheme.typography.bodySmall,
        )
        ToggleRow(label = "Spoof device identifiers (IMEI/Android ID/MAC/serial)", checked = spoofIdentifiers, onCheckedChange = { spoofIdentifiers = it })
        Text(
            "Redirects this app's own IMEI/Android ID/MAC/serial lookups to a fake, per-clone value. " +
                "Doesn't cover Build.SERIAL field reads, reflection-based lookups, or Play Integrity/SafetyNet.",
            style = MaterialTheme.typography.bodySmall,
        )
        ToggleRow(label = "Fake GPS location", checked = fakeLocation, onCheckedChange = { fakeLocation = it })
        TextField(
            value = fakeLatitude,
            onValueChange = { fakeLatitude = it },
            label = { Text("Fake latitude (optional, blank = auto)") },
        )
        TextField(
            value = fakeLongitude,
            onValueChange = { fakeLongitude = it },
            label = { Text("Fake longitude (optional, blank = auto)") },
        )
        Text(
            "Covers android.location.LocationManager only - not Google Play services' FusedLocationProviderClient.",
            style = MaterialTheme.typography.bodySmall,
        )

        when (uiState) {
            is CloneUiState.Idle -> {
                Button(onClick = {
                    val hooks = HookUiOptions(
                        localeTag = localeTag.ifBlank { null },
                        timeZoneId = timeZoneId.ifBlank { null },
                        blockScreenshots = blockScreenshots,
                        forceDarkMode = forceDarkMode,
                        incognitoWipe = incognitoWipe,
                        appLock = appLock,
                        proxyHost = proxyHost.ifBlank { null },
                        proxyPort = proxyPort.toIntOrNull(),
                        proxyIsSocks = proxyIsSocks,
                        spoofIdentifiers = spoofIdentifiers,
                        fakeLocation = fakeLocation,
                        fakeLatitude = fakeLatitude.toDoubleOrNull(),
                        fakeLongitude = fakeLongitude.toDoubleOrNull(),
                    )
                    onClone(label, emptySet(), iconBytes, hooks)
                }) { Text("Create clone") }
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
