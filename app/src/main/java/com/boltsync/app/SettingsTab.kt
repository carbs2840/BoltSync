package com.boltsync.app
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.provider.OpenableColumns

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import com.boltsync.app.ble.WatchBleManager
import com.boltsync.app.notify.BoltNotificationListener
import com.boltsync.app.update.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private fun isRemoteNewer(tag: String): Boolean {
    val clean = tag.removePrefix("v").trim()
    val parts = clean.split("-")
    val verStr = parts.getOrNull(0) ?: return false
    val remoteRun = parts.getOrNull(1)?.toIntOrNull() ?: 0
    if (BuildConfig.BUILD_RUN > 0 && remoteRun > 0) return remoteRun > BuildConfig.BUILD_RUN
    return verStr != BuildConfig.VERSION_NAME
}

data class InstalledAppItem(val label: String, val pkg: String)

@Composable
fun SettingsTab(ble: WatchBleManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("boltsync_prefs", Context.MODE_PRIVATE) }

    val isConnected by ble.isConnected.collectAsState()
    val firmware by ble.firmware.collectAsState()
    val modelNumber by ble.modelNumber.collectAsState()
    val hardwareRev by ble.hardwareRev.collectAsState()
    val softwareRev by ble.softwareRev.collectAsState()
    val watchSpecs by ble.watchSpecs.collectAsState()
    val otaProgress by ble.pushProgress.collectAsState()
    val otaStatus by ble.pushStatus.collectAsState()

    var fwdNotifs by remember { mutableStateOf(prefs.getBoolean("fwd_notifs", true)) }
    var allowAllApps by remember { mutableStateOf(prefs.getBoolean("notif_allow_all", false)) }
    var allowedPkgs by remember {
        mutableStateOf((prefs.getStringSet("notif_allowed_pkgs", BoltNotificationListener.DEFAULT_ALLOWED) ?: BoltNotificationListener.DEFAULT_ALLOWED).toSet())
    }
    var showAppsDialog by remember { mutableStateOf(false) }

    val notifAccessGranted = remember(isConnected, showAppsDialog) {
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    }

    val fixedRepo = "carbs2840/BoltSync"
    var updateStatus by remember { mutableStateOf("Installed: v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.BUILD_RUN})") }
    var latestRelease by remember { mutableStateOf<UpdateChecker.ReleaseInfo?>(null) }
    var updateAvailable by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableStateOf<Float?>(null) }
    var isBusy by remember { mutableStateOf(false) }

    fun installApk(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            updateStatus = "Allow 'Install unknown apps' for BoltSync, then tap Download & Install again."
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Phone Notifications -> Watch", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (notifAccessGranted) "Notification Access: Granted" else "Notification Access: Not granted (App Info -> ⋮ -> Allow restricted settings)",
                        fontSize = 12.sp,
                        color = if (notifAccessGranted) Color(0xFF81C784) else Color(0xFFFFB74D)
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Forward Notifications")
                        Switch(checked = fwdNotifs, onCheckedChange = { fwdNotifs = it; prefs.edit().putBoolean("fwd_notifs", it).apply() })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text("Notification Access") }
                        OutlinedButton(onClick = { showAppsDialog = true }) { Text("Allowed Apps (${if (allowAllApps) "All" else allowedPkgs.size})") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = isConnected, onClick = { ble.pushNotification(1, "BoltSync: Test SMS Alert") }) { Text("Test Alert") }
                        OutlinedButton(enabled = isConnected, onClick = { ble.disableWatchDnd() }) { Text("Disable Watch DND") }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("BoltSync In-App Update", style = MaterialTheme.typography.titleMedium)
                    Text("Repository: $fixedRepo", fontSize = 12.sp, color = Color(0xFF81C784))
                    Text(updateStatus, fontSize = 13.sp, color = if (updateAvailable) Color(0xFF81C784) else Color(0xFF4FC3F7))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = !isBusy,
                            onClick = {
                                scope.launch {
                                    isBusy = true; updateAvailable = false; updateStatus = "Checking GitHub Releases..."
                                    try {
                                        val rel = UpdateChecker.fetchLatestRelease(fixedRepo, null)
                                        latestRelease = rel
                                        val newer = isRemoteNewer(rel.tagName)
                                        updateAvailable = newer
                                        updateStatus = if (newer) "Update available: ${rel.releaseName} (${rel.tagName})" else "You are on the latest version (${rel.tagName})"
                                    } catch (e: Exception) {
                                        updateStatus = "Check failed: ${e.message}"
                                    } finally { isBusy = false }
                                }
                            }
                        ) { Text("Check Update") }

                        if (updateAvailable && latestRelease != null) {
                            OutlinedButton(
                                enabled = !isBusy,
                                onClick = {
                                    val rel = latestRelease ?: return@OutlinedButton
                                    scope.launch {
                                        isBusy = true; downloadProgress = 0f; updateStatus = "Downloading ${rel.apkFileName}..."
                                        try {
                                            val dest = File(context.cacheDir, rel.apkFileName)
                                            UpdateChecker.downloadApk(rel, dest, null) { p -> downloadProgress = p }
                                            updateStatus = "Downloaded! Launching installer..."
                                            installApk(dest)
                                        } catch (e: Exception) {
                                            updateStatus = "Download failed: ${e.message}"
                                        } finally { isBusy = false; downloadProgress = null }
                                    }
                                }
                            ) { Text("Download & Install") }
                        }
                    }

                    downloadProgress?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) }
                }
            }
        }

        item {
            var otaMsg by remember { mutableStateOf("") }
            val binPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                if (uri == null) return@rememberLauncherForActivityResult
                scope.launch {
                    otaMsg = "Reading firmware file..."
                    val bytes = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    }
                    if (bytes == null || bytes.isEmpty()) {
                        otaMsg = "Failed to read file"
                        return@launch
                    }
                    val rawName = runCatching {
                        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (cursor.moveToFirst() && nameIdx != -1) cursor.getString(nameIdx) else null
                        }
                    }.getOrNull() ?: "TEMP.bin"
                    val fileName = if (rawName.contains("sdfs", ignoreCase = true)) "sdfs_k.bin" else "TEMP.bin"

                    if (bytes.size >= 4 && bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "AOTA") {
                        otaMsg = "Starting Actions OTA (${bytes.size / 1024} KB)..."
                        ble.startActionsOta(bytes)
                    } else {
                        otaMsg = "Not an AOTA firmware file! Select ota_patched_V1.03.11.bin"
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Watch Firmware Info & BLE Flasher", style = MaterialTheme.typography.titleMedium)
                    Text("Status: ${if (isConnected) "Connected" else "Not connected"}", fontSize = 13.sp)
                    if (modelNumber.isNotEmpty()) Text("Model: $modelNumber", fontSize = 13.sp)
                    if (firmware.isNotEmpty()) Text("Firmware: $firmware", fontSize = 13.sp, color = Color(0xFF81C784))
                    if (hardwareRev.isNotEmpty()) Text("Hardware: $hardwareRev", fontSize = 13.sp)
                    if (softwareRev.isNotEmpty()) Text("Software: $softwareRev", fontSize = 13.sp)
                    if (watchSpecs.isNotEmpty()) Text(watchSpecs, fontSize = 13.sp, color = Color(0xFF4FC3F7))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = isConnected, onClick = { ble.refreshWatchFirmwareInfo() }) { Text("Refresh Specs") }
                        OutlinedButton(enabled = isConnected, onClick = { binPicker.launch("*/*") }) { Text("⚡ Flash .bin Firmware") }
                    }
                    if (otaMsg.isNotEmpty()) Text(otaMsg, fontSize = 12.sp, color = Color(0xFF81C784))
                    if (otaStatus.isNotEmpty()) Text(otaStatus, fontSize = 12.sp, color = Color(0xFF4FC3F7))
                    otaProgress?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("About BoltSync", style = MaterialTheme.typography.titleMedium)
                    Text("Developed with ❤️ by Suhas Reddy", fontSize = 14.sp, color = Color(0xFF4FC3F7), fontWeight = FontWeight.Bold)
                    Text("Open Source Smartwatch Companion for Fire-Boltt Invincible Plus", fontSize = 11.sp, color = Color.Gray)
                    Text("github.com/$fixedRepo", fontSize = 12.sp, color = Color(0xFF81C784))
                }
            }
        }
    }

    if (showAppsDialog) {
        var appQuery by remember { mutableStateOf("") }
        val installedApps by produceState<List<InstalledAppItem>>(initialValue = emptyList()) {
            value = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                pm.getInstalledApplications(0)
                    .filter { it.packageName != context.packageName && pm.getLaunchIntentForPackage(it.packageName) != null }
                    .map { InstalledAppItem(pm.getApplicationLabel(it).toString(), it.packageName) }
                    .sortedWith(compareByDescending<InstalledAppItem> { allowedPkgs.contains(it.pkg) }.thenBy { it.label.lowercase() })
            }
        }
        val filtered = remember(installedApps, appQuery) {
            if (appQuery.isBlank()) installedApps
            else installedApps.filter { it.label.contains(appQuery, true) || it.pkg.contains(appQuery, true) }
        }

        AlertDialog(
            onDismissRequest = { showAppsDialog = false },
            title = { Text("Allowed Notification Apps") },
            text = {
                Column(modifier = Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Allow All Apps", fontWeight = FontWeight.Medium)
                        Switch(checked = allowAllApps, onCheckedChange = { allowAllApps = it; prefs.edit().putBoolean("notif_allow_all", it).apply() })
                    }
                    if (!allowAllApps) {
                        OutlinedTextField(value = appQuery, onValueChange = { appQuery = it }, label = { Text("Search apps") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(filtered, key = { it.pkg }) { app ->
                                val checked = allowedPkgs.contains(app.pkg)
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        val next = allowedPkgs.toMutableSet()
                                        if (checked) next.remove(app.pkg) else next.add(app.pkg)
                                        allowedPkgs = next
                                        prefs.edit().putStringSet("notif_allowed_pkgs", HashSet(next)).apply()
                                    }.padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(app.label, fontSize = 14.sp)
                                        Text(app.pkg, fontSize = 10.sp, color = Color.Gray)
                                    }
                                    Checkbox(checked = checked, onCheckedChange = { isOn ->
                                        val next = allowedPkgs.toMutableSet()
                                        if (isOn) next.add(app.pkg) else next.remove(app.pkg)
                                        allowedPkgs = next
                                        prefs.edit().putStringSet("notif_allowed_pkgs", HashSet(next)).apply()
                                    })
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showAppsDialog = false }) { Text("Done") } }
        )
    }
}
