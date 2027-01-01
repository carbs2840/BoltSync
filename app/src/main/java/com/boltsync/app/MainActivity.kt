package com.boltsync.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.health.connect.client.PermissionController
import com.boltsync.app.ble.CyProtocol
import com.boltsync.app.ble.WatchBleManager
import com.boltsync.app.health.HealthConnectManager
import com.boltsync.app.health.HealthDb
import com.boltsync.app.weather.WeatherService
import com.boltsync.app.weather.WeatherSyncWorker
import kotlinx.coroutines.launch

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
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_boltsync_logo),
                            contentDescription = "Logo",
                            tint = Color.Unspecified,
                            modifier = Modifier.size(28.dp)
                        )
                        Column {
                            Text(
                                when (overlayScreen) {
                                    "settings" -> "Settings & Updates"
                                    "logs" -> "Live BLE Console"
                                    else -> "BoltSync v${BuildConfig.VERSION_NAME}.${BuildConfig.BUILD_RUN}"
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp
                            )
                            Text("Made by Suhas Reddy", fontSize = 10.sp, color = Color(0xFF81C784))
                        }
                    }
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
