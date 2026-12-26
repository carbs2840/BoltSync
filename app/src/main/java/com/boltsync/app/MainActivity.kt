package com.boltsync.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Paint
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.health.connect.client.PermissionController
import com.boltsync.app.ble.CyProtocol
import com.boltsync.app.ble.WatchBleManager
import com.boltsync.app.health.HealthConnectManager
import com.boltsync.app.health.HealthDb
import com.boltsync.app.notify.BoltNotificationListener
import com.boltsync.app.update.UpdateChecker
import com.boltsync.app.weather.WeatherService
import com.boltsync.app.weather.WeatherSyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ble = WatchBleManager.getInstance(this)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF4FC3F7),
                    secondary = Color(0xFF81C784),
                    background = Color(0xFF0E1116),
                    surface = Color(0xFF171C24)
                )
            ) {
                BoltSyncApp(ble)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BoltSyncApp(ble: WatchBleManager) {
    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var overlayScreen by remember { mutableStateOf<String?>(null) }

    val requiredPermissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.BLUETOOTH)
                add(Manifest.permission.BLUETOOTH_ADMIN)
            }
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    LaunchedEffect(Unit) {
        val missing = requiredPermissions.any {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing) permLauncher.launch(requiredPermissions)
    }

    BackHandler(enabled = overlayScreen != null) { overlayScreen = null }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val sub = when (overlayScreen) {
                        "settings" -> "Settings & Updates"
                        "logs" -> "Live BLE Console"
                        else -> "BoltSync v${BuildConfig.VERSION_NAME}"
                    }
                    Text(sub, fontWeight = FontWeight.SemiBold)
                },
                navigationIcon = {
                    if (overlayScreen != null) {
                        IconButton(onClick = { overlayScreen = null }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { overlayScreen = if (overlayScreen == "logs") null else "logs" }) {
                        Icon(Icons.Filled.Terminal, contentDescription = "Logs", tint = if (overlayScreen == "logs") Color(0xFF4FC3F7) else LocalContentColor.current)
                    }
                    IconButton(onClick = { overlayScreen = if (overlayScreen == "settings") null else "settings" }) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = if (overlayScreen == "settings") Color(0xFF4FC3F7) else LocalContentColor.current)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        },
        bottomBar = {
            if (overlayScreen == null) {
                NavigationBar {
                    NavigationBarItem(selected = selectedTab == 0, onClick = { selectedTab = 0 }, icon = { Icon(Icons.Filled.Bluetooth, null) }, label = { Text("Watch", fontSize = 11.sp, maxLines = 1) })
                    NavigationBarItem(selected = selectedTab == 1, onClick = { selectedTab = 1 }, icon = { Icon(Icons.Filled.WbSunny, null) }, label = { Text("Weather", fontSize = 11.sp, maxLines = 1) })
                    NavigationBarItem(selected = selectedTab == 2, onClick = { selectedTab = 2 }, icon = { Icon(Icons.Filled.Favorite, null) }, label = { Text("Health", fontSize = 11.sp, maxLines = 1) })
                    NavigationBarItem(selected = selectedTab == 3, onClick = { selectedTab = 3 }, icon = { Icon(Icons.Filled.Wallpaper, null) }, label = { Text("Dials", fontSize = 11.sp, maxLines = 1) })
                }
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            when (overlayScreen) {
                "settings" -> SettingsTab(ble)
                "logs" -> LogsTab(ble)
                else -> when (selectedTab) {
                    0 -> WatchTab(ble) { permLauncher.launch(requiredPermissions) }
                    1 -> WeatherTab(ble)
                    2 -> HealthTab(ble)
                    3 -> DialsTab(ble)
                }
            }
        }
    }
}

@Composable
fun WatchTab(ble: WatchBleManager, onRequestPerms: () -> Unit) {
    val connState by ble.connState.collectAsState()
    val isConnected by ble.isConnected.collectAsState()
    val isScanning by ble.isScanning.collectAsState()
    val devices by ble.scannedDevices.collectAsState()
    val knownDevices by ble.knownDevices.collectAsState()
    val battery by ble.battery.collectAsState()
    val firmware by ble.firmware.collectAsState()
    val watchSpecs by ble.watchSpecs.collectAsState()
    val currentDial by ble.currentDial.collectAsState()
    val raiseToWake by ble.raiseToWake.collectAsState()
    val alarms by ble.alarms.collectAsState()
    val savedMac = remember { ble.savedMac() }

    var editingAlarm by remember { mutableStateOf<CyProtocol.AlarmItem?>(null) }

    LaunchedEffect(Unit) { ble.refreshKnownDevices() }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Status: $connState", style = MaterialTheme.typography.titleMedium)
                    if (firmware.isNotEmpty()) Text("Firmware: $firmware", fontSize = 13.sp)
                    if (battery != null) Text("Battery: $battery%", fontSize = 13.sp)
                    if (watchSpecs.isNotEmpty()) Text(watchSpecs, fontSize = 13.sp, color = Color(0xFF4FC3F7))
                    if (currentDial.isNotEmpty()) Text("Active Dial: $currentDial", fontSize = 13.sp, color = Color(0xFF81C784))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!isConnected) {
                            Button(onClick = { if (isScanning) ble.stopScan() else ble.startScan() }) {
                                Text(if (isScanning) "Stop Scan" else "Scan BLE")
                            }
                            if (savedMac != null) {
                                OutlinedButton(onClick = { ble.connect(savedMac, ble.savedName()) }) { Text("Reconnect") }
                            }
                        } else {
                            OutlinedButton(onClick = { ble.disconnect() }) { Text("Disconnect") }
                            Button(onClick = { ble.sendHandshakeAndSync() }) { Text("Sync All") }
                        }
                    }
                    if (!isConnected) TextButton(onClick = onRequestPerms) { Text("Grant Bluetooth & Location Permissions") }
                }
            }
        }

        if (isConnected) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Quick Controls", style = MaterialTheme.typography.titleMedium)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(modifier = Modifier.weight(1f), onClick = { ble.sendNormal(CyProtocol.packFindDevice()) }) { Text("Find Watch") }
                            OutlinedButton(modifier = Modifier.weight(1f), onClick = { ble.sendNormal(CyProtocol.packGetAllDials()) }) { Text("List Dials") }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Raise Wrist to Wake")
                            Switch(checked = raiseToWake ?: false, onCheckedChange = { ble.setRaiseToWake(it) })
                        }
                    }
                }
            }

            item {
                var alertMsg by remember { mutableStateOf("") }
                var alertType by remember { mutableIntStateOf(6) }
                val alertTypes = listOf(1 to "SMS", 6 to "WhatsApp", 0 to "Call", 11 to "Instagram", 16 to "Telegram", 17 to "Discord", 14 to "Other")
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Send Custom Watch Alert", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(
                            value = alertMsg,
                            onValueChange = { alertMsg = it },
                            label = { Text("Type message to display on watch") },
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 2
                        )
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            alertTypes.forEach { (code, label) ->
                                FilterChip(selected = alertType == code, onClick = { alertType = code }, label = { Text(label) })
                            }
                        }
                        Button(
                            enabled = alertMsg.isNotBlank(),
                            onClick = {
                                ble.pushNotification(alertType, alertMsg.trim())
                                alertMsg = ""
                            }
                        ) { Text("Send Notification to Watch") }
                    }
                }
            }

            item { Text("Watch Alarms (Slots 1–5)", style = MaterialTheme.typography.titleSmall) }
            items(alarms) { alarm ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.clickable { editingAlarm = alarm }) {
                            Text("Alarm ${alarm.slot + 1}: %02d:%02d".format(alarm.hour, alarm.minute), fontWeight = FontWeight.Medium)
                            Text("Tap time to edit", fontSize = 11.sp, color = Color.Gray)
                        }
                        Switch(checked = alarm.enabled, onCheckedChange = { ble.saveAlarm(alarm.copy(enabled = it)) })
                    }
                }
            }
        } else {
            item { Text("Paired / Nearby BLE Devices", style = MaterialTheme.typography.titleSmall) }
            items(knownDevices) { dev ->
                Card(modifier = Modifier.fillMaxWidth().clickable { ble.connect(dev.address, dev.name) }) {
                    Row(modifier = Modifier.padding(14.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column { Text(dev.name, fontWeight = FontWeight.Medium); Text(dev.address, fontSize = 12.sp, color = Color.Gray) }
                        Text("Paired", fontSize = 12.sp, color = Color(0xFF81C784))
                    }
                }
            }
            items(devices) { dev ->
                Card(modifier = Modifier.fillMaxWidth().clickable { ble.connect(dev.address, dev.name) }) {
                    Row(modifier = Modifier.padding(14.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column { Text(dev.name, fontWeight = FontWeight.Medium); Text(dev.address, fontSize = 12.sp, color = Color.Gray) }
                        Text("${dev.rssi} dBm", fontSize = 12.sp)
                    }
                }
            }
        }
    }

    editingAlarm?.let { al ->
        var h by remember(al) { mutableIntStateOf(al.hour) }
        var m by remember(al) { mutableIntStateOf(al.minute) }
        var days by remember(al) { mutableStateOf(al.days.copyOf()) }
        val dayNames = listOf("S", "M", "T", "W", "T", "F", "S")
        AlertDialog(
            onDismissRequest = { editingAlarm = null },
            title = { Text("Edit Alarm ${al.slot + 1}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("%02d:%02d".format(h, m), fontSize = 32.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { h = (h + 23) % 24 }) { Text("-1h") }
                        OutlinedButton(onClick = { h = (h + 1) % 24 }) { Text("+1h") }
                        OutlinedButton(onClick = { m = (m + 55) % 60 }) { Text("-5m") }
                        OutlinedButton(onClick = { m = (m + 5) % 60 }) { Text("+5m") }
                    }
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        dayNames.forEachIndexed { idx, label ->
                            FilterChip(
                                selected = days[idx],
                                onClick = { val next = days.copyOf(); next[idx] = !next[idx]; days = next },
                                label = { Text(label) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val safeDays = if (days.any { it }) days else BooleanArray(7) { true }
                    ble.saveAlarm(al.copy(hour = h, minute = m, days = safeDays, enabled = true))
                    editingAlarm = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editingAlarm = null }) { Text("Cancel") } }
        )
    }
}

@Composable
fun WeatherTab(ble: WatchBleManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("boltsync_prefs", Context.MODE_PRIVATE) }

    var cityQuery by remember { mutableStateOf("") }
    var cityMatches by remember { mutableStateOf<List<WeatherService.CityMatch>>(emptyList()) }
    var savedLocationLabel by remember { mutableStateOf(prefs.getString("city_label", "Not set") ?: "Not set") }
    var statusText by remember { mutableStateOf("Choose GPS or search your city, then sync.") }
    var forecastDays by remember { mutableStateOf<List<CyProtocol.WeatherDay>>(emptyList()) }
    var isBusy by remember { mutableStateOf(false) }

    fun syncCoords(lat: Double, lon: Double, label: String) {
        prefs.edit().putFloat("lat", lat.toFloat()).putFloat("lon", lon.toFloat()).putString("city_label", label).apply()
        savedLocationLabel = label
        WeatherSyncWorker.scheduleHourly(context)

        scope.launch {
            isBusy = true
            statusText = "Fetching Open-Meteo forecast..."
            try {
                val res = WeatherService.fetchForecast(lat, lon)
                val cond = res.summary.substringAfter("(").substringBefore(")")
                prefs.edit().putString("last_weather_badge", "${res.currentTempC}°C • $cond").apply()
                forecastDays = res.days
                ble.syncWeatherDays(res.days)
                statusText = "Pushed to watch: ${res.summary}"
            } catch (e: Exception) {
                statusText = "Weather error: ${e.message}"
            } finally {
                isBusy = false
            }
        }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Open-Meteo Weather Sync", style = MaterialTheme.typography.titleMedium)
                    Text("Location: $savedLocationLabel", fontSize = 13.sp, color = Color(0xFF4FC3F7))
                    Text(statusText, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = !isBusy,
                            onClick = {
                                val hasLoc = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                                if (!hasLoc) { statusText = "Grant Location permission on the Watch tab first."; return@Button }
                                val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                                @Suppress("MissingPermission")
                                val loc = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) ?: lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                                if (loc != null) syncCoords(loc.latitude, loc.longitude, "GPS (${"%.2f".format(loc.latitude)}, ${"%.2f".format(loc.longitude)})")
                                else statusText = "No cached GPS fix found—search your city below!"
                            }
                        ) { Text("Use GPS") }

                        OutlinedButton(
                            enabled = !isBusy && !prefs.getFloat("lat", Float.NaN).isNaN(),
                            onClick = {
                                val lat = prefs.getFloat("lat", Float.NaN).toDouble()
                                val lon = prefs.getFloat("lon", Float.NaN).toDouble()
                                syncCoords(lat, lon, savedLocationLabel)
                            }
                        ) { Text("Sync Now") }
                    }
                    Text("Hourly background sync is enabled automatically once location is set.", fontSize = 11.sp, color = Color.Gray)
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = cityQuery, onValueChange = { cityQuery = it }, label = { Text("Search City") }, modifier = Modifier.weight(1f), singleLine = true)
                Button(modifier = Modifier.align(Alignment.CenterVertically), onClick = {
                    if (cityQuery.isBlank()) return@Button
                    scope.launch {
                        try { cityMatches = WeatherService.searchCity(cityQuery) }
                        catch (e: Exception) { statusText = "Search error: ${e.message}" }
                    }
                }) { Text("Find") }
            }
        }

        items(cityMatches) { match ->
            Card(modifier = Modifier.fillMaxWidth().clickable {
                val label = "${match.name}, ${match.country}"
                cityMatches = emptyList()
                syncCoords(match.lat, match.lon, label)
            }) {
                Text("${match.name}, ${match.country} (${"%.2f".format(match.lat)}, ${"%.2f".format(match.lon)})", modifier = Modifier.padding(14.dp))
            }
        }

        if (forecastDays.isNotEmpty()) {
            item { Text("Last Pushed 5-Day Forecast", style = MaterialTheme.typography.titleSmall) }
            items(forecastDays) { d ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.padding(12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Day +${d.dayIndex}")
                        Text("Type ${d.weatherType} | ${d.minTempC}°C – ${d.maxTempC}°C")
                    }
                }
            }
        }
    }
}

@Composable
fun HealthTab(ble: WatchBleManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { HealthDb.getInstance(context) }

    val isConnected by ble.isConnected.collectAsState()
    val health by ble.healthStats.collectAsState()
    val sleep by ble.sleepStats.collectAsState()
    val timingHrEnabled by ble.timingHrEnabled.collectAsState()
    val syncStatus by ble.healthSyncStatus.collectAsState()
    val history by ble.history30Days.collectAsState()
    val selectedDate by ble.selectedDate.collectAsState()
    val hrPoints by ble.selectedHr.collectAsState()
    val spo2Points by ble.selectedSpo2.collectAsState()
    val bpPoints by ble.selectedBp.collectAsState()

    var rangeDays by remember { mutableIntStateOf(7) }
    var hcStatus by remember { mutableStateOf("Checking Health Connect...") }
    var hcPermGranted by remember { mutableStateOf(false) }

    val hcAvailable = remember { HealthConnectManager.isAvailable(context) }

    fun refreshHcState() {
        scope.launch {
            if (!hcAvailable) {
                hcStatus = "Install Health Connect (from Play Store) to sync with Google Fit."
                hcPermGranted = false
            } else {
                hcPermGranted = HealthConnectManager.hasAllPermissions(context)
                hcStatus = if (hcPermGranted) "Connected — ready to sync to Google Fit" else "Grant Health Connect permissions to sync"
            }
        }
    }

    LaunchedEffect(Unit) { refreshHcState() }

    val hcLauncher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { refreshHcState() }

    val chartRecords = remember(history, rangeDays) { history.take(rangeDays).reversed() }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Today's Summary", style = MaterialTheme.typography.titleMedium)
                        Button(enabled = isConnected, onClick = { ble.syncHealthDays(7) }) { Text("Sync 7 Days") }
                    }
                    Text("Steps: ${health.steps}  •  ${"%.2f".format(health.distanceMeters / 1000f)} km  •  ${"%.1f".format(health.caloriesRaw / 1000f)} kcal", fontWeight = FontWeight.SemiBold, color = Color(0xFF4FC3F7))
                    val totalSlp = sleep.deepMin + sleep.lightMin + sleep.awakeMin
                    Text("Sleep: ${totalSlp / 60}h ${totalSlp % 60}m (Deep ${sleep.deepMin}m, Light ${sleep.lightMin}m)", color = Color(0xFF81C784), fontSize = 13.sp)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("24h Auto Heart Rate", fontSize = 14.sp)
                            Text("Records HR every 5 min for graphs", fontSize = 11.sp, color = Color.Gray)
                        }
                        Switch(enabled = isConnected, checked = timingHrEnabled ?: false, onCheckedChange = { ble.setTimingHrSwitch(it) })
                    }
                    if (syncStatus.isNotEmpty()) Text(syncStatus, fontSize = 12.sp, color = Color.Gray)
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Google Fit / Health Connect", style = MaterialTheme.typography.titleMedium)
                    Text(hcStatus, fontSize = 12.sp, color = if (hcPermGranted) Color(0xFF81C784) else Color(0xFFFFB74D))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (hcAvailable && !hcPermGranted) {
                            Button(onClick = { hcLauncher.launch(HealthConnectManager.REQUIRED_PERMISSIONS) }) { Text("Grant Permissions") }
                        } else if (hcAvailable) {
                            Button(onClick = {
                                scope.launch {
                                    hcStatus = "Syncing to Health Connect..."
                                    hcStatus = try { HealthConnectManager.syncToHealthConnect(context, db) }
                                    catch (e: Exception) { "Sync error: ${e.message}" }
                                }
                            }) { Text("Sync to Google Fit") }
                        }
                    }
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Charts:", style = MaterialTheme.typography.titleSmall)
                FilterChip(selected = rangeDays == 7, onClick = { rangeDays = 7 }, label = { Text("7 Days") })
                FilterChip(selected = rangeDays == 30, onClick = { rangeDays = 30 }, label = { Text("30 Days") })
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val maxSteps = (chartRecords.maxOfOrNull { it.steps } ?: 0).coerceAtLeast(1000)
                    Text("Steps ($rangeDays-Day Trend • Peak $maxSteps)", style = MaterialTheme.typography.titleSmall)
                    if (chartRecords.isEmpty()) {
                        Text("Tap 'Sync 7 Days' while connected to load data.", fontSize = 12.sp, color = Color.Gray)
                    } else {
                        Canvas(modifier = Modifier.fillMaxWidth().height(120.dp)) {
                            val n = chartRecords.size
                            val barW = (size.width / n.coerceAtLeast(1)) * 0.65f
                            val stepX = size.width / n.coerceAtLeast(1)
                            chartRecords.forEachIndexed { idx, rec ->
                                val h = (rec.steps.toFloat() / maxSteps) * (size.height - 8f)
                                drawRect(Color(0xFF4FC3F7), Offset(idx * stepX + (stepX - barW) / 2f, size.height - h), Size(barW, h.coerceAtLeast(2f)))
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val maxSleep = (chartRecords.maxOfOrNull { it.totalSleepMin } ?: 0).coerceAtLeast(480)
                    Text("Sleep ($rangeDays-Day Deep / Light / Awake)", style = MaterialTheme.typography.titleSmall)
                    if (chartRecords.none { it.totalSleepMin > 0 }) {
                        Text("No sleep data stored yet.", fontSize = 12.sp, color = Color.Gray)
                    } else {
                        Canvas(modifier = Modifier.fillMaxWidth().height(120.dp)) {
                            val n = chartRecords.size
                            val barW = (size.width / n.coerceAtLeast(1)) * 0.65f
                            val stepX = size.width / n.coerceAtLeast(1)
                            chartRecords.forEachIndexed { idx, rec ->
                                val x = idx * stepX + (stepX - barW) / 2f
                                val deepH = (rec.deepMin.toFloat() / maxSleep) * (size.height - 8f)
                                val lightH = (rec.lightMin.toFloat() / maxSleep) * (size.height - 8f)
                                val awakeH = (rec.awakeMin.toFloat() / maxSleep) * (size.height - 8f)
                                var y = size.height
                                if (deepH > 0) { y -= deepH; drawRect(Color(0xFF5C6BC0), Offset(x, y), Size(barW, deepH)) }
                                if (lightH > 0) { y -= lightH; drawRect(Color(0xFF26C6DA), Offset(x, y), Size(barW, lightH)) }
                                if (awakeH > 0) { y -= awakeH; drawRect(Color(0xFFFFB74D), Offset(x, y), Size(barW, awakeH)) }
                            }
                        }
                        Text("Indigo = Deep • Cyan = Light • Amber = Awake", fontSize = 11.sp, color = Color.Gray)
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Heart Rate — $selectedDate", style = MaterialTheme.typography.titleSmall)
                    if (hrPoints.isEmpty()) {
                        Text("No HR readings stored for $selectedDate (enable 24h Auto HR or sync).", fontSize = 12.sp, color = Color.Gray)
                    } else {
                        val minHr = hrPoints.minOf { it.hr }; val maxHr = hrPoints.maxOf { it.hr }
                        val avgHr = hrPoints.map { it.hr }.average().toInt()
                        Text("Min $minHr • Avg $avgHr • Max $maxHr bpm (${hrPoints.size} pts)", fontSize = 12.sp, color = Color(0xFFEF5350))
                        Canvas(modifier = Modifier.fillMaxWidth().height(120.dp)) {
                            val minSec = hrPoints.first().tsSec
                            val spanSec = (hrPoints.last().tsSec - minSec).coerceAtLeast(300L)
                            val yMin = (minHr - 10).coerceAtLeast(30).toFloat()
                            val yMax = (maxHr + 10).coerceAtLeast(120).toFloat()
                            val path = Path()
                            hrPoints.forEachIndexed { idx, pt ->
                                val x = ((pt.tsSec - minSec).toFloat() / spanSec) * size.width
                                val y = size.height - ((pt.hr - yMin) / (yMax - yMin)) * (size.height - 8f) - 4f
                                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                drawCircle(Color(0xFFEF5350), radius = 3f, center = Offset(x, y))
                            }
                            drawPath(path, color = Color(0xFFEF5350), style = Stroke(width = 3f))
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("SpO2 — $selectedDate", style = MaterialTheme.typography.titleSmall)
                    if (spo2Points.isEmpty()) {
                        Text("No SpO2 readings stored for $selectedDate.", fontSize = 12.sp, color = Color.Gray)
                    } else {
                        val minO2 = spo2Points.minOf { it.spo2 }
                        val avgO2 = spo2Points.map { it.spo2 }.average().toInt()
                        Text("Min $minO2% • Avg $avgO2% (${spo2Points.size} pts)", fontSize = 12.sp, color = Color(0xFF81C784))
                        Canvas(modifier = Modifier.fillMaxWidth().height(100.dp)) {
                            val minSec = spo2Points.first().tsSec
                            val spanSec = (spo2Points.last().tsSec - minSec).coerceAtLeast(300L)
                            val path = Path()
                            spo2Points.forEachIndexed { idx, pt ->
                                val x = ((pt.tsSec - minSec).toFloat() / spanSec) * size.width
                                val frac = ((pt.spo2 - 85f) / 15f).coerceIn(0f, 1f)
                                val y = size.height - frac * (size.height - 12f) - 6f
                                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                drawCircle(Color(0xFF81C784), radius = 3.5f, center = Offset(x, y))
                            }
                            drawPath(path, color = Color(0xFF81C784), style = Stroke(width = 3f))
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Blood Pressure — $selectedDate", style = MaterialTheme.typography.titleSmall)
                    if (bpPoints.isEmpty()) {
                        Text("No BP readings stored for $selectedDate.", fontSize = 12.sp, color = Color.Gray)
                    } else {
                        val lastBp = bpPoints.last()
                        val avgSys = bpPoints.map { it.sys }.average().toInt()
                        val avgDia = bpPoints.map { it.dia }.average().toInt()
                        Text("Latest ${lastBp.sys}/${lastBp.dia} • Avg $avgSys/$avgDia mmHg (${bpPoints.size} pts)", fontSize = 12.sp, color = Color(0xFFFFB74D))
                        Canvas(modifier = Modifier.fillMaxWidth().height(110.dp)) {
                            val minSec = bpPoints.first().tsSec
                            val spanSec = (bpPoints.last().tsSec - minSec).coerceAtLeast(300L)
                            val sysPath = Path(); val diaPath = Path()
                            bpPoints.forEachIndexed { idx, pt ->
                                val x = ((pt.tsSec - minSec).toFloat() / spanSec) * size.width
                                val yS = size.height - ((pt.sys - 50f) / 140f).coerceIn(0f, 1f) * (size.height - 10f) - 5f
                                val yD = size.height - ((pt.dia - 50f) / 140f).coerceIn(0f, 1f) * (size.height - 10f) - 5f
                                if (idx == 0) { sysPath.moveTo(x, yS); diaPath.moveTo(x, yD) }
                                else { sysPath.lineTo(x, yS); diaPath.lineTo(x, yD) }
                                drawCircle(Color(0xFFFFB74D), radius = 3.5f, center = Offset(x, yS))
                                drawCircle(Color(0xFF4FC3F7), radius = 3.5f, center = Offset(x, yD))
                            }
                            drawPath(sysPath, color = Color(0xFFFFB74D), style = Stroke(width = 3f))
                            drawPath(diaPath, color = Color(0xFF4FC3F7), style = Stroke(width = 3f))
                        }
                        Text("Amber = Systolic • Blue = Diastolic", fontSize = 11.sp, color = Color.Gray)
                    }
                }
            }
        }

        if (history.isNotEmpty()) {
            item { Text("30-Day Stored History (Tap date for HR/SpO2/BP graphs)", style = MaterialTheme.typography.titleSmall) }
            items(history) { rec ->
                val isSel = rec.date == selectedDate
                Card(
                    modifier = Modifier.fillMaxWidth().clickable { ble.selectHistoryDate(rec.date) },
                    colors = CardDefaults.cardColors(containerColor = if (isSel) Color(0xFF223042) else MaterialTheme.colorScheme.surface)
                ) {
                    Row(modifier = Modifier.padding(12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(rec.date, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal)
                        Text("${rec.steps} steps • ${rec.totalSleepMin / 60}h ${rec.totalSleepMin % 60}m sleep", fontSize = 12.sp, color = Color(0xFF4FC3F7))
                    }
                }
            }
        }
    }
}

@Composable
fun DialsTab(ble: WatchBleManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("boltsync_prefs", Context.MODE_PRIVATE) }

    val progress by ble.pushProgress.collectAsState()
    val pushStatus by ble.pushStatus.collectAsState()
    val detectedRes by ble.detectedResolution.collectAsState()
    val dialList by ble.dialList.collectAsState()
    val currentDial by ble.currentDial.collectAsState()
    val health by ble.healthStats.collectAsState()
    val battery by ble.battery.collectAsState()

    var resolution by remember(detectedRes) { mutableIntStateOf(detectedRes) }
    var theme by remember { mutableIntStateOf(prefs.getInt("dial_theme", 0)) }
    var colorIdx by remember { mutableIntStateOf(prefs.getInt("dial_color", 0)) }
    var timePos by remember { mutableIntStateOf(prefs.getInt("dial_pos", 0)) }
    var topMod by remember { mutableIntStateOf(prefs.getInt("dial_top", 1)) }
    var bottomMod by remember { mutableIntStateOf(prefs.getInt("dial_bottom", 2)) }

    var sourceBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var gifFrames by remember { mutableStateOf<List<Bitmap>>(emptyList()) }
    var gifIntervalMs by remember { mutableIntStateOf(120) }
    var gifMaxFrames by remember { mutableIntStateOf(5) }
    var currentAnimFrame by remember { mutableIntStateOf(0) }
    var isAnimPlaying by remember { mutableStateOf(true) }
    var zoom by remember { mutableFloatStateOf(prefs.getFloat("dial_zoom", 1f)) }
    var panX by remember { mutableFloatStateOf(prefs.getFloat("dial_panX", 0f)) }
    var panY by remember { mutableFloatStateOf(prefs.getFloat("dial_panY", 0f)) }
    var boxSizePx by remember { mutableFloatStateOf(400f) }

    var ringStyle by remember { mutableIntStateOf(prefs.getInt("ov_ring", 0)) }
    var fontStyle by remember { mutableIntStateOf(prefs.getInt("ov_font", 0)) }
    var ovColorIdx by remember { mutableIntStateOf(prefs.getInt("ov_color", 0)) }
    var customOvText by remember { mutableStateOf(prefs.getString("ov_text", "") ?: "") }
    var textYFrac by remember { mutableFloatStateOf(prefs.getFloat("ov_y", 0.80f)) }
    var showWeatherBadge by remember { mutableStateOf(prefs.getBoolean("ov_weather", false)) }
    var experimentalIds by remember { mutableStateOf(false) }

    var localMsg by remember { mutableStateOf("") }
    var customBinName by remember { mutableStateOf("Clock800D0999") }

    val ovColorList = listOf(
        "Cyan" to Color(0xFF4FC3F7), "White" to Color(0xFFFFFFFF), "Gold" to Color(0xFFFFD54F),
        "Coral" to Color(0xFFFF5252), "Neon" to Color(0xFF69F0AE), "Pink" to Color(0xFFFF4081),
        "Purple" to Color(0xFFB388FF), "Orange" to Color(0xFFFF9100), "Ice" to Color(0xFF80D8FF),
        "Lime" to Color(0xFFEEFF41), "Crimson" to Color(0xFFD50000), "Silver" to Color(0xFFB0BEC5)
    )
    val weatherBadgeText = prefs.getString("last_weather_badge", "Sync Weather")?.takeIf { it.isNotBlank() } ?: "Sync Weather"
    val overlaySpec = CyProtocol.DialOverlaySpec(
        ringStyle = ringStyle,
        customText = customOvText,
        fontStyle = fontStyle,
        overlayColor = ovColorList.getOrElse(ovColorIdx) { "Cyan" to Color(0xFF4FC3F7) }.second.toArgb(),
        textYFrac = textYFrac,
        showWeatherBadge = showWeatherBadge,
        weatherBadgeText = weatherBadgeText
    )

    val posNames = listOf("Center", "Top", "Bottom", "Left", "Right")
    val modNames = listOf("None", "Date", "Steps", "Calories", "HR", "Battery")
    val colorLabels = listOf("White", "Orange", "Black", "Red", "Yellow", "Blue", "Green")
    val previewColors = listOf(
        Color(0xFFFFFFFF),
        Color(0xFFF87B28),
        Color(0xFF000000),
        Color(0xFFF05151),
        Color(0xFFFCEF1A),
        Color(0xFF3BB9EE),
        Color(0xFF6AED50)
    )

    LaunchedEffect(gifFrames, isAnimPlaying, gifIntervalMs) {
        if (gifFrames.isNotEmpty() && isAnimPlaying) {
            while (true) {
                kotlinx.coroutines.delay(gifIntervalMs.toLong().coerceAtLeast(30L))
                currentAnimFrame = (currentAnimFrame + 1) % gifFrames.size
            }
        }
    }

    val savedPhotoFile = remember { File(context.filesDir, "last_dial_source.jpg") }
    LaunchedEffect(Unit) {
        if (sourceBitmap == null && savedPhotoFile.exists()) {
            withContext(Dispatchers.IO) {
                BitmapFactory.decodeFile(savedPhotoFile.absolutePath)
            }?.let { sourceBitmap = it }
        }
    }

    fun saveModulePrefs() {
        prefs.edit()
            .putInt("dial_theme", theme)
            .putInt("dial_color", colorIdx)
            .putInt("dial_pos", timePos)
            .putInt("dial_top", topMod)
            .putInt("dial_bottom", bottomMod)
            .putFloat("dial_zoom", zoom)
            .putFloat("dial_panX", panX)
            .putFloat("dial_panY", panY)
            .putInt("ov_ring", ringStyle)
            .putInt("ov_font", fontStyle)
            .putInt("ov_color", ovColorIdx)
            .putString("ov_text", customOvText)
            .putFloat("ov_y", textYFrac)
            .putBoolean("ov_weather", showWeatherBadge)
            .apply()
    }

    var showCropDialog by remember { mutableStateOf(false) }

    fun clampPan(bmp: Bitmap, z: Float, px: Float, py: Float): Pair<Float, Float> {
        val base = maxOf(resolution.toFloat() / bmp.width, resolution.toFloat() / bmp.height) * z.coerceAtLeast(0.5f)
        val maxX = maxOf(resolution * 0.45f, ((bmp.width * base) - resolution) / 2f)
        val maxY = maxOf(resolution * 0.45f, ((bmp.height * base) - resolution) / 2f)
        return px.coerceIn(-maxX, maxX) to py.coerceIn(-maxY, maxY)
    }

    fun getFileName(uri: Uri): String {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) return cursor.getString(idx)
        }
        return "ClockCustom"
    }

    fun buildCustomPacket(changeBg: Boolean): ByteArray =
        CyProtocol.packCustomDialConfig(changeBg = changeBg, useDefaultBg = false, theme = theme, color = colorIdx, timePosition = timePos, timeTop = topMod, timeBottom = bottomMod)

    fun modPreviewText(mod: Int): String = when (mod) {
        1 -> "DEC 09"
        2 -> "${health.steps.takeIf { it > 0 } ?: 7906}"
        3 -> "${(health.caloriesRaw / 1000).takeIf { it > 0 } ?: 240} kcal"
        4 -> "76 bpm"
        5 -> "${battery ?: 85}%"
        else -> ""
    }

    val gifPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            localMsg = "Extracting GIF frames..."
            val frames = withContext(Dispatchers.IO) {
                val list = mutableListOf<Bitmap>()
                var gif: pl.droidsonroids.gif.GifDrawable? = null
                try {
                    gif = pl.droidsonroids.gif.GifDrawable(context.contentResolver, uri)
                    val total = gif.numberOfFrames.coerceAtLeast(1)
                    val maxFrames = 10
                    val step = if (total > maxFrames) total.toFloat() / maxFrames else 1f
                    var i = 0
                    while (i < maxFrames && (i * step).toInt() < total) {
                        val idx = (i * step).toInt()
                        val raw = gif.seekToFrameAndGet(idx)
                        list.add(raw.copy(Bitmap.Config.ARGB_8888, false))
                        if (total == 1) break
                        i++
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                } finally {
                    gif?.recycle()
                }
                list
            }
            if (frames.isEmpty()) {
                localMsg = "Failed to decode GIF"
            } else {
                gifFrames = frames
                sourceBitmap = frames.first()
                currentAnimFrame = 0
                localMsg = "Loaded ${frames.size} animated frame(s)! Adjust speed & tap Flash."
            }
        }
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            localMsg = "Loading photo into cropper..."
            val bmp = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)?.also { decoded ->
                        FileOutputStream(savedPhotoFile).use { out ->
                            decoded.compress(Bitmap.CompressFormat.JPEG, 95, out)
                        }
                    }
                }
            }
            if (bmp == null) {
                localMsg = "Failed to decode image"
            } else {
                sourceBitmap = bmp
                zoom = 1f; panX = 0f; panY = 0f
                saveModulePrefs()
                localMsg = "Drag & pinch to crop, pick modules below, then tap Upload!"
            }
        }
    }

    val binPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val origName = getFileName(uri)
            val pushName = customBinName.trim().ifEmpty { origName.removeSuffix(".bin") }
            val bytes = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }
            if (bytes == null || bytes.isEmpty()) { localMsg = "Failed to read file"; return@launch }
            localMsg = "Pushing '$origName' as '$pushName' (${bytes.size / 1024} KB)..."
            ble.pushWatchFaceFiles(listOf(pushName to bytes), customDialPacket = null, refreshDials = true)
        }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Custom Watch Face Studio", style = MaterialTheme.typography.titleMedium)

                    val modColor = previewColors.getOrElse(colorIdx) { Color.White }
                    val overlayAlign = when (timePos) {
                        1 -> Alignment.TopCenter
                        2 -> Alignment.BottomCenter
                        3 -> Alignment.CenterStart
                        4 -> Alignment.CenterEnd
                        else -> Alignment.Center
                    }

                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Box(
                            modifier = Modifier
                                .size(220.dp)
                                .clip(CircleShape)
                                .background(Color.Black)
                                .border(3.dp, Color(0xFF4FC3F7), CircleShape)
                                .clickable(enabled = sourceBitmap != null) { showCropDialog = true },
                            contentAlignment = overlayAlign
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                drawIntoCanvas { canvas ->
                                    val dispBmp = if (gifFrames.isNotEmpty()) gifFrames.getOrNull(currentAnimFrame) ?: sourceBitmap else sourceBitmap
                                    dispBmp?.let { bmp ->
                                        val ratio = size.width / resolution.toFloat()
                                        val s = maxOf(resolution.toFloat() / bmp.width, resolution.toFloat() / bmp.height) * zoom
                                        val tx = (resolution - bmp.width * s) / 2f + panX
                                        val ty = (resolution - bmp.height * s) / 2f + panY
                                        val m = Matrix().apply { postScale(s * ratio, s * ratio); postTranslate(tx * ratio, ty * ratio) }
                                        canvas.nativeCanvas.drawBitmap(bmp, m, Paint(Paint.FILTER_BITMAP_FLAG))
                                    }
                                    CyProtocol.drawDialOverlay(canvas.nativeCanvas, size.width, overlaySpec)
                                }
                            }
                            if (sourceBitmap == null) {
                                Text("Tap '1. Pick Photo' below", color = Color.Gray, fontSize = 12.sp, modifier = Modifier.align(Alignment.Center))
                            }

                            Column(
                                modifier = Modifier.padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                val tStr = modPreviewText(topMod)
                                if (tStr.isNotEmpty()) Text(tStr, color = modColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "21:24",
                                    color = modColor,
                                    fontSize = when (theme) { 1 -> 34.sp; 2 -> 30.sp; else -> 32.sp },
                                    fontWeight = if (theme == 3) FontWeight.Light else FontWeight.ExtraBold,
                                    fontFamily = if (theme == 4) FontFamily.Monospace else FontFamily.Default
                                )
                                val bStr = modPreviewText(bottomMod)
                                if (bStr.isNotEmpty()) Text(bStr, color = modColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    if (sourceBitmap != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { showCropDialog = true }) { Text("Adjust Crop (Pan & Zoom)") }
                            TextButton(onClick = { zoom = 1f; panX = 0f; panY = 0f; saveModulePrefs() }) { Text("Reset") }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { photoPicker.launch("image/*") }) { Text("1. Pick Photo") }
                        OutlinedButton(onClick = { gifPicker.launch("image/gif") }) { Text("Pick GIF") }
                        OutlinedButton(
                            enabled = sourceBitmap != null,
                            onClick = {
                                val bmp = sourceBitmap ?: return@OutlinedButton
                                saveModulePrefs()
                                scope.launch {
                                    localMsg = "Cropping & packing ${resolution}x$resolution ABM..."
                                    val pair = withContext(Dispatchers.IO) {
                                        val croppedBg = CyProtocol.cropWithTransform(bmp, resolution, resolution, zoom, panX, panY, overlaySpec)
                                        val croppedThumb = Bitmap.createScaledBitmap(croppedBg, 300, 300, true)
                                        CyProtocol.buildAbmBinFromCropped(croppedThumb) to CyProtocol.buildAbmBinFromCropped(croppedBg)
                                    }
                                    localMsg = "Uploading thumb (${pair.first.size / 1024} KB) + bg (${pair.second.size / 1024} KB)..."
                                    ble.pushWatchFaceFiles(
                                        listOf("user_clock_thumb.bin" to pair.first, "user_clock_bg.bin" to pair.second),
                                        customDialPacket = buildCustomPacket(changeBg = true)
                                    )
                                }
                            }
                        ) { Text("2. Upload Wallpaper") }
                    }

                    Text("Resolution", fontSize = 12.sp, color = Color.Gray)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = resolution == 466, onClick = { resolution = 466 }, label = { Text("466×466") })
                        FilterChip(selected = resolution == 454, onClick = { resolution = 454 }, label = { Text("454×454") })
                    }

                    Text("Style / Font (Theme)", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (0..4).forEach { i -> FilterChip(selected = theme == i, onClick = { theme = i; saveModulePrefs() }, label = { Text("Theme ${i + 1}") }) }
                    }

                    Text("Text Color", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        colorLabels.forEachIndexed { i, label ->
                            FilterChip(
                                selected = colorIdx == i,
                                onClick = { colorIdx = i; saveModulePrefs() },
                                leadingIcon = {
                                    Box(modifier = Modifier.size(12.dp).clip(CircleShape).background(previewColors[i]).border(1.dp, Color.Gray, CircleShape))
                                },
                                label = { Text(label) }
                            )
                        }
                    }

                    Text("Time Position", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        posNames.forEachIndexed { i, label -> FilterChip(selected = timePos == i, onClick = { timePos = i; saveModulePrefs() }, label = { Text(label) }) }
                    }

                    Text("Top Module", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        modNames.forEachIndexed { i, label -> FilterChip(selected = topMod == i, onClick = { topMod = i; saveModulePrefs() }, label = { Text(label) }) }
                    }

                    Text("Bottom Module", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        modNames.forEachIndexed { i, label -> FilterChip(selected = bottomMod == i, onClick = { bottomMod = i; saveModulePrefs() }, label = { Text(label) }) }
                    }

                    OutlinedButton(onClick = { saveModulePrefs(); ble.sendNormal(buildCustomPacket(changeBg = false)) }) {
                        Text("Apply Modules Only (No Re-Upload)")
                    }

                    if (gifFrames.isNotEmpty()) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        Text("Animated GIF Watch Face Studio", style = MaterialTheme.typography.titleSmall, color = Color(0xFF81C784))
                        val useCount = minOf(gifMaxFrames, gifFrames.size)
                        Text("Using $useCount/${gifFrames.size} frames • ${gifIntervalMs}ms/frame", fontSize = 12.sp, color = Color.Gray)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Frames: $useCount", fontSize = 12.sp)
                            Slider(
                                value = gifMaxFrames.toFloat(),
                                onValueChange = { gifMaxFrames = it.toInt() },
                                valueRange = 2f..10f,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("${gifIntervalMs}ms", fontSize = 12.sp)
                            Slider(
                                value = gifIntervalMs.toFloat(),
                                onValueChange = { gifIntervalMs = it.toInt() },
                                valueRange = 40f..300f,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                val chosen = gifFrames.take(useCount)
                                scope.launch {
                                    localMsg = "Compiling Clock55013_res (${chosen.size} frames)..."
                                    val compiled = withContext(Dispatchers.IO) {
                                        CyProtocol.buildNativeAnimatedClockBin(chosen, gifIntervalMs)
                                    }
                                    localMsg = "Pushing animated dial ${compiled.first} (${compiled.second.size / 1024} KB)..."
                                    ble.pushWatchFaceFiles(
                                        listOf(compiled.first to compiled.second),
                                        customDialPacket = CyProtocol.packSetCurrentDial("800DD6E5"),
                                        refreshDials = true
                                    )
                                }
                            }
                        ) {
                            Text("⚡ Compile & Flash Animated Watch Face")
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("Wallpaper Overlay Studio (Baked into Background)", style = MaterialTheme.typography.titleSmall, color = Color(0xFF4FC3F7))

                    Text("Bezel Style", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("None", "Ring", "Ticks", "Ring + Ticks").forEachIndexed { i, lbl ->
                            FilterChip(selected = ringStyle == i, onClick = { ringStyle = i; saveModulePrefs() }, label = { Text(lbl) })
                        }
                    }

                    Text("Overlay Color (12 Colors)", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ovColorList.forEachIndexed { i, (lbl, col) ->
                            FilterChip(
                                selected = ovColorIdx == i,
                                onClick = { ovColorIdx = i; saveModulePrefs() },
                                leadingIcon = { Box(modifier = Modifier.size(12.dp).clip(CircleShape).background(col)) },
                                label = { Text(lbl) }
                            )
                        }
                    }

                    Text("Overlay Font", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Bold", "Serif", "Mono", "Light", "Italic").forEachIndexed { i, lbl ->
                            FilterChip(selected = fontStyle == i, onClick = { fontStyle = i; saveModulePrefs() }, label = { Text(lbl) })
                        }
                    }

                    OutlinedTextField(
                        value = customOvText,
                        onValueChange = { customOvText = it },
                        label = { Text("Custom Dial Text / Quote / Name") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0.26f to "Top", 0.78f to "Lower", 0.88f to "Bottom").forEach { (y, lbl) ->
                            FilterChip(selected = textYFrac == y, onClick = { textYFrac = y; saveModulePrefs() }, label = { Text("Text: $lbl") })
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Text("Weather Badge ($weatherBadgeText)", fontSize = 13.sp)
                            Text("Re-upload wallpaper to refresh baked badge", fontSize = 10.sp, color = Color.Gray)
                        }
                        Switch(checked = showWeatherBadge, onCheckedChange = { showWeatherBadge = it; saveModulePrefs() })
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Test Extra Firmware IDs (0x66)", fontSize = 13.sp)
                        Switch(checked = experimentalIds, onCheckedChange = { experimentalIds = it })
                    }
                    if (experimentalIds) {
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = { theme = (theme + 1) % 13 }) { Text("Theme=$theme +") }
                            OutlinedButton(onClick = { colorIdx = (colorIdx + 1) % 16 }) { Text("Color=$colorIdx +") }
                            OutlinedButton(onClick = { topMod = (topMod + 1) % 13 }) { Text("Top=$topMod +") }
                            OutlinedButton(onClick = { bottomMod = (bottomMod + 1) % 13 }) { Text("Bot=$bottomMod +") }
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Push Watch Face Binary (.bin / Clock*)", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(value = customBinName, onValueChange = { customBinName = it }, label = { Text("Watch Filename (no .bin)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedButton(onClick = { binPicker.launch("*/*") }) { Text("Pick .bin Watch Face & Upload") }
                }
            }
        }

        if (localMsg.isNotEmpty()) item { Text(localMsg, fontSize = 13.sp) }
        if (pushStatus.isNotEmpty()) item { Text(pushStatus, fontSize = 13.sp, color = Color(0xFF81C784)) }
        progress?.let { p -> item { LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) } }

        if (dialList.isNotEmpty()) {
            item { Text("Installed Watch Faces (Active: $currentDial)", style = MaterialTheme.typography.titleSmall) }
            items(dialList.take(25)) { dialId ->
                Card(modifier = Modifier.fillMaxWidth().clickable { ble.sendNormal(CyProtocol.packSetCurrentDial(dialId)) }) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(dialId, fontFamily = FontFamily.Monospace, fontWeight = if (dialId == currentDial) FontWeight.Bold else FontWeight.Normal)
                            Text(if (dialId == currentDial) "Active" else "Tap card to apply", color = if (dialId == currentDial) Color(0xFF81C784) else Color(0xFF4FC3F7), fontSize = 11.sp)
                        }
                        IconButton(onClick = {
                            ble.sendNormal(CyProtocol.packDeleteDial(dialId))
                            // Refresh dial list after deleting
                            ble.sendNormal(CyProtocol.packGetAllDials())
                        }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete Dial", tint = Color(0xFFEF5350))
                        }
                    }
                }
            }
        }
    }


    if (showCropDialog && sourceBitmap != null) {
        val bmp = sourceBitmap!!
        AlertDialog(
            onDismissRequest = { saveModulePrefs(); showCropDialog = false },
            title = { Text("Drag to Pan • Pinch or Slide to Zoom") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        modifier = Modifier
                            .size(250.dp)
                            .clip(CircleShape)
                            .background(Color.Black)
                            .border(3.dp, Color(0xFF4FC3F7), CircleShape)
                            .onSizeChanged { boxSizePx = it.width.toFloat().coerceAtLeast(1f) }
                            .pointerInput(bmp, resolution) {
                                detectTransformGestures { _, pan, gestureZoom, _ ->
                                    val newZoom = (zoom * gestureZoom).coerceIn(0.5f, 4f)
                                    val scaleToRes = resolution.toFloat() / boxSizePx
                                    val (cx, cy) = clampPan(bmp, newZoom, panX + pan.x * scaleToRes, panY + pan.y * scaleToRes)
                                    zoom = newZoom; panX = cx; panY = cy
                                }
                            }
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawIntoCanvas { canvas ->
                                val ratio = size.width / resolution.toFloat()
                                val s = maxOf(resolution.toFloat() / bmp.width, resolution.toFloat() / bmp.height) * zoom
                                val tx = (resolution - bmp.width * s) / 2f + panX
                                val ty = (resolution - bmp.height * s) / 2f + panY
                                val m = Matrix().apply { postScale(s * ratio, s * ratio); postTranslate(tx * ratio, ty * ratio) }
                                canvas.nativeCanvas.drawBitmap(bmp, m, Paint(Paint.FILTER_BITMAP_FLAG))
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${"%.1f".format(zoom)}x", fontSize = 12.sp, color = Color.Gray)
                        Slider(
                            value = zoom,
                            onValueChange = { z ->
                                val (cx, cy) = clampPan(bmp, z, panX, panY)
                                zoom = z; panX = cx; panY = cy
                            },
                            valueRange = 0.5f..4f,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = { saveModulePrefs(); showCropDialog = false }) { Text("Done") }
            },
            dismissButton = {
                TextButton(onClick = { zoom = 1f; panX = 0f; panY = 0f }) { Text("Reset") }
            }
        )
    }
}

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

    var fwdNotifs by remember { mutableStateOf(prefs.getBoolean("fwd_notifs", true)) }
    var allowAllApps by remember { mutableStateOf(prefs.getBoolean("notif_allow_all", false)) }
    var allowedPkgs by remember {
        mutableStateOf((prefs.getStringSet("notif_allowed_pkgs", BoltNotificationListener.DEFAULT_ALLOWED) ?: BoltNotificationListener.DEFAULT_ALLOWED).toSet())
    }
    var showAppsDialog by remember { mutableStateOf(false) }

    val notifAccessGranted = remember(isConnected, showAppsDialog) {
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    }

    var repoInput by remember { mutableStateOf(prefs.getString("gh_repo", "") ?: "") }
    var tokenInput by remember { mutableStateOf(prefs.getString("gh_token", "") ?: "") }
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
                    Text("BoltSync App Update", style = MaterialTheme.typography.titleMedium)
                    Text(updateStatus, fontSize = 13.sp, color = if (updateAvailable) Color(0xFF81C784) else Color(0xFF4FC3F7))

                    OutlinedTextField(value = repoInput, onValueChange = { repoInput = it }, label = { Text("GitHub Repo (e.g. username/BoltSync)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = tokenInput, onValueChange = { tokenInput = it }, label = { Text("GitHub Token (blank if Public)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = !isBusy && repoInput.contains("/"),
                            onClick = {
                                prefs.edit().putString("gh_repo", repoInput.trim()).putString("gh_token", tokenInput.trim()).apply()
                                scope.launch {
                                    isBusy = true; updateAvailable = false; updateStatus = "Checking GitHub Releases..."
                                    try {
                                        val rel = UpdateChecker.fetchLatestRelease(repoInput, tokenInput.ifBlank { null })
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
                                            UpdateChecker.downloadApk(rel, dest, tokenInput.ifBlank { null }) { p -> downloadProgress = p }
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
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Watch Firmware", style = MaterialTheme.typography.titleMedium)
                    Text("Status: ${if (isConnected) "Connected" else "Not connected"}", fontSize = 13.sp)
                    if (modelNumber.isNotEmpty()) Text("Model: $modelNumber", fontSize = 13.sp)
                    if (firmware.isNotEmpty()) Text("Firmware: $firmware", fontSize = 13.sp, color = Color(0xFF81C784))
                    if (hardwareRev.isNotEmpty()) Text("Hardware: $hardwareRev", fontSize = 13.sp)
                    if (softwareRev.isNotEmpty()) Text("Software: $softwareRev", fontSize = 13.sp)
                    if (watchSpecs.isNotEmpty()) Text(watchSpecs, fontSize = 13.sp, color = Color(0xFF4FC3F7))

                    Button(enabled = isConnected, onClick = { ble.refreshWatchFirmwareInfo() }) { Text("Check Watch Firmware") }
                    Text("Fire-Boltt's official OTA server is offline and no standalone OTA binaries exist publicly. Flashing unverified firmware files is disabled to protect your watch from bricking.", fontSize = 11.sp, color = Color.Gray)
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

@Composable
fun LogsTab(ble: WatchBleManager) {
    val logs by ble.logs.collectAsState()
    val clipboard = LocalClipboardManager.current
    var rawHex by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = rawHex, onValueChange = { rawHex = it }, label = { Text("Raw Hex -> 6e400002") }, modifier = Modifier.weight(1f), singleLine = true)
            Button(modifier = Modifier.align(Alignment.CenterVertically), onClick = {
                val clean = rawHex.replace(" ", "").trim()
                if (clean.length >= 2 && clean.length % 2 == 0) ble.sendNormal(CyProtocol.hexToBytes(clean))
            }) { Text("Send") }
        }
        Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Live BLE Console", style = MaterialTheme.typography.titleSmall)
            Row {
                TextButton(onClick = { clipboard.setText(AnnotatedString(logs.joinToString("\n"))) }) { Text("Copy") }
                TextButton(onClick = { ble.clearLogs() }) { Text("Clear") }
            }
        }
        Card(modifier = Modifier.fillMaxSize()) {
            LazyColumn(modifier = Modifier.padding(10.dp)) {
                items(logs.reversed()) { line -> Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
            }
        }
    }
}
