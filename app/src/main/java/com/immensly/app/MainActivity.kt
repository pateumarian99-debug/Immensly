@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.immensly.app

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.DisposableEffect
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
import com.immensly.apk.PermissionUsageAnalyzer
import com.immensly.apk.HealthCheckAnalyzer

class MainActivity : ComponentActivity() {
    private val viewModel: CloneViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.loadInstalledApps()
        viewModel.loadProfiles()
        setContent {
            ImmenslyTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ImmenslyApp(viewModel)
                }
            }
        }
    }
}

@Composable
private fun QuickSwitchBarToggle() {
    val context = LocalContext.current
    var running by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(ctx: android.content.Context?, intent: Intent?) {
                running = false
            }
        }
        val filter = android.content.IntentFilter(QuickSwitchService.ACTION_STOPPED_BROADCAST)
        androidx.core.content.ContextCompat.registerReceiver(
            context, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { context.unregisterReceiver(receiver) }
    }

    val overlayPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Settings.canDrawOverlays(context)) {
            context.startForegroundService(Intent(context, QuickSwitchService::class.java))
            running = true
        }
    }

    TextButton(onClick = {
        if (running) {
            context.stopService(Intent(context, QuickSwitchService::class.java))
            running = false
        } else if (Settings.canDrawOverlays(context)) {
            context.startForegroundService(Intent(context, QuickSwitchService::class.java))
            running = true
        } else {
            overlayPermissionLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
        }
    }) {
        Text(if (running) "Stop quick switch" else "Quick switch bar")
    }
}

@Composable
fun ImmenslyApp(viewModel: CloneViewModel) {
    val apps by viewModel.installedApps.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val importedApp by viewModel.importedApp.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val permissionReport by viewModel.permissionReport.collectAsStateWithLifecycle()
    val healthReport by viewModel.healthReport.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf<InstalledApp?>(null) }
    var profileToApply by remember { mutableStateOf<CloneProfile?>(null) }
    val context = LocalContext.current

    LaunchedEffect(importedApp) {
        importedApp?.let { selected = it }
    }

    LaunchedEffect(selected) {
        selected?.let { viewModel.analyzePermissions(it); viewModel.runHealthCheck(it) }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val name = queryDisplayName(context, uri) ?: uri.lastPathSegment ?: "import.apk"
            viewModel.importApkFile(uri, name)
        }
    }

    val importProfileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) viewModel.importProfileFile(uri)
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Immensly") }, actions = { QuickSwitchBarToggle() }) }) { padding ->
        Column(modifier = Modifier.padding(padding)) {
            val current = selected
            when {
                current == null -> AppListScreen(
                    apps = apps,
                    profiles = profiles,
                    onSelect = { selected = it; profileToApply = null },
                    onReapply = { selected = it; profileToApply = profiles[it.packageName] },
                    onImportFile = { importLauncher.launch(arrayOf("*/*")) },
                    onImportProfile = { importProfileLauncher.launch(arrayOf("*/*")) },
                    onExportProfile = { app ->
                        val file = viewModel.exportProfile(app.packageName)
                        if (file != null) {
                            val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                putExtra(Intent.EXTRA_SUBJECT, "Immensly profile: ${app.label}")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(intent, "Share clone profile"))
                        }
                    },
                )
                else -> CloneOptionsScreen(
                    app = current,
                    uiState = uiState,
                    initialProfile = profileToApply,
                    initialIconBytes = profileToApply?.let { viewModel.loadProfileIcon(current.packageName) },
                    permissionReport = permissionReport,
                    healthReport = healthReport,
                    onBack = { selected = null; profileToApply = null; viewModel.resetState(); viewModel.clearImportedApp() },
                    onClone = { label, perms, icon, hooks -> viewModel.cloneApp(current, label, perms, icon, hooks = hooks) },
                    onSaveProfile = { label, perms, icon, hooks, tag, tagColor ->
                        viewModel.saveProfile(current.packageName, label, perms, emptySet(), hooks, icon, tag, tagColor)
                    },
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
private fun AppListScreen(
    apps: List<InstalledApp>,
    profiles: Map<String, CloneProfile>,
    onSelect: (InstalledApp) -> Unit,
    onReapply: (InstalledApp) -> Unit,
    onImportFile: () -> Unit,
    onImportProfile: () -> Unit,
    onExportProfile: (InstalledApp) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filteredApps = remember(apps, profiles, query) {
        if (query.isBlank()) {
            apps
        } else {
            val needle = query.trim()
            apps.filter { app ->
                app.label.contains(needle, ignoreCase = true) ||
                    app.packageName.contains(needle, ignoreCase = true) ||
                    profiles[app.packageName]?.tag?.contains(needle, ignoreCase = true) == true
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TextButton(onClick = onImportFile) { Text("Import .apk / .apks / .xapk file") }
        TextButton(onClick = onImportProfile) { Text("Import clone profile (.immprofile)") }
        TextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Search apps / tags") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(filteredApps) { app ->
                val tag = profiles[app.packageName]?.tag
                val tagColor = profiles[app.packageName]?.tagColor
                ListItem(
                    headlineContent = { Text(app.label) },
                    supportingContent = {
                        Text(app.packageName + (tag?.let { "  \u2022  $it" } ?: ""))
                    },
                    leadingContent = if (tagColor != null) {
                        {
                            androidx.compose.foundation.layout.Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .background(
                                        androidx.compose.ui.graphics.Color(tagColor.toInt()),
                                        androidx.compose.foundation.shape.CircleShape,
                                    ),
                            )
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row {
                    TextButton(onClick = { onSelect(app) }) { Text("Clone") }
                    if (profiles.containsKey(app.packageName)) {
                        TextButton(onClick = { onReapply(app) }) { Text("Reapply saved profile") }
                        TextButton(onClick = { onExportProfile(app) }) { Text("Export profile") }
                    }
                }
            }
        }
    }
}

@Composable
private fun CloneOptionsScreen(
    app: InstalledApp,
    uiState: CloneUiState,
    initialProfile: CloneProfile?,
    initialIconBytes: ByteArray?,
    permissionReport: List<PermissionUsageAnalyzer.PermissionUsage>,
    healthReport: List<HealthCheckAnalyzer.Finding>,
    onBack: () -> Unit,
    onClone: (newLabel: String, permissionsToRemove: Set<String>, newIconBytes: ByteArray?, hooks: HookUiOptions) -> Unit,
    onSaveProfile: (
        newLabel: String,
        permissionsToRemove: Set<String>,
        newIconBytes: ByteArray?,
        hooks: HookUiOptions,
        tag: String?,
        tagColor: Long?,
    ) -> Unit,
) {
    val savedHooks = initialProfile?.hooks
    var label by remember { mutableStateOf(initialProfile?.label ?: (app.label + " Clone")) }
    var iconBytes by remember { mutableStateOf(initialIconBytes) }
    var permissionsToRemove by remember(app.packageName) { mutableStateOf(initialProfile?.permissionsToRemove ?: emptySet()) }
    var tag by remember { mutableStateOf(initialProfile?.tag ?: "") }
    var tagColor by remember { mutableStateOf(initialProfile?.tagColor) }
    var appLock by remember { mutableStateOf(savedHooks?.appLock ?: false) }
    var incognitoWipe by remember { mutableStateOf(savedHooks?.incognitoWipe ?: false) }
    var blockScreenshots by remember { mutableStateOf(savedHooks?.blockScreenshots ?: false) }
    var forceDarkMode by remember { mutableStateOf(savedHooks?.forceDarkMode ?: false) }
    var localeTag by remember { mutableStateOf(savedHooks?.localeTag ?: "") }
    var timeZoneId by remember { mutableStateOf(savedHooks?.timeZoneId ?: "") }
    var proxyHost by remember { mutableStateOf(savedHooks?.proxyHost ?: "") }
    var proxyPort by remember { mutableStateOf(savedHooks?.proxyPort?.toString() ?: "") }
    var proxyIsSocks by remember { mutableStateOf(savedHooks?.proxyIsSocks ?: false) }
    var spoofIdentifiers by remember { mutableStateOf(savedHooks?.spoofIdentifiers ?: false) }
    var fakeLocation by remember { mutableStateOf(savedHooks?.fakeLocation ?: false) }
    var fakeLatitude by remember { mutableStateOf(savedHooks?.fakeLatitude?.toString() ?: "") }
    var fakeLongitude by remember { mutableStateOf(savedHooks?.fakeLongitude?.toString() ?: "") }
    var notifChannelIsolation by remember { mutableStateOf(savedHooks?.notifChannelIsolation ?: false) }
    val context = LocalContext.current

    val pickIconLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            iconBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }
    }

    Column(
        modifier = Modifier
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = onBack) { Text("< Back") }
        Text("Cloning ${app.label} (${app.packageName})")

        if (healthReport.isNotEmpty()) {
            Text("Compatibility check", style = MaterialTheme.typography.titleSmall)
            for (finding in healthReport) {
                val prefix = if (finding.severity == HealthCheckAnalyzer.Severity.WARNING) "\u26A0" else "\u2139"
                Text("$prefix ${finding.title}", style = MaterialTheme.typography.bodyMedium)
                Text(finding.detail, style = MaterialTheme.typography.bodySmall)
            }
        }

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

        if (permissionReport.isNotEmpty()) {
            Text("Permissions", style = MaterialTheme.typography.titleSmall)
            Text(
                "Static analysis of the app's own bytecode - \"Likely unused\" means no matching API call " +
                    "was found, but reflection/native code can't be seen. Review before removing.",
                style = MaterialTheme.typography.bodySmall,
            )
            for (usage in permissionReport) {
                val statusLabel = when (usage.status) {
                    PermissionUsageAnalyzer.UsageStatus.USED -> "used"
                    PermissionUsageAnalyzer.UsageStatus.LIKELY_UNUSED -> "likely unused"
                    PermissionUsageAnalyzer.UsageStatus.NOT_ANALYZED -> "not analyzed"
                }
                ToggleRow(
                    label = "Remove ${usage.permission.substringAfterLast('.')} ($statusLabel)",
                    checked = usage.permission in permissionsToRemove,
                    onCheckedChange = { checked ->
                        permissionsToRemove = if (checked) {
                            permissionsToRemove + usage.permission
                        } else {
                            permissionsToRemove - usage.permission
                        }
                    },
                )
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
        ToggleRow(label = "Isolate notification channels", checked = notifChannelIsolation, onCheckedChange = { notifChannelIsolation = it })
        Text(
            "Prefixes notification channels/groups this app creates with its own clone label, so they're easy " +
                "to tell apart in system notification settings when you have several clones installed.",
            style = MaterialTheme.typography.bodySmall,
        )

        fun buildHooks() = HookUiOptions(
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
            notifChannelIsolation = notifChannelIsolation,
        )

        TextField(
            value = tag,
            onValueChange = { tag = it },
            label = { Text("Tag (optional, e.g. Work, Gaming, Burner)") },
        )
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val palette = listOf(0xFFE53935L, 0xFFFB8C00L, 0xFFFDD835L, 0xFF43A047L, 0xFF1E88E5L, 0xFF8E24AAL, 0xFF6D4C41L)
            for (color in palette) {
                val isSelected = tagColor == color
                androidx.compose.foundation.layout.Box(
                    modifier = Modifier
                        .size(28.dp)
                        .background(androidx.compose.ui.graphics.Color(color.toInt()), androidx.compose.foundation.shape.CircleShape)
                        .then(
                            if (isSelected) {
                                Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, androidx.compose.foundation.shape.CircleShape)
                            } else {
                                Modifier
                            },
                        )
                        .clickable { tagColor = if (isSelected) null else color },
                )
            }
        }

        TextButton(onClick = { onSaveProfile(label, permissionsToRemove, iconBytes, buildHooks(), tag.ifBlank { null }, tagColor) }) {
            Text("Save these settings as a profile for ${app.label}")
        }
        Text(
            "A saved profile lets you reapply the same settings later, e.g. after ${app.label} updates to a newer version.",
            style = MaterialTheme.typography.bodySmall,
        )

        when (uiState) {
            is CloneUiState.Idle -> {
                Button(onClick = { onClone(label, permissionsToRemove, iconBytes, buildHooks()) }) { Text("Create clone") }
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
                TextButton(onClick = {
                    val reportUri: Uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        uiState.transparencyReportFile,
                    )
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, reportUri)
                        putExtra(Intent.EXTRA_SUBJECT, "Immensly transparency report")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, "Share transparency report"))
                }) { Text("View / share transparency report") }
            }
            is CloneUiState.Error -> {
                Text("Failed: ${uiState.message}")
            }
        }
    }
}
