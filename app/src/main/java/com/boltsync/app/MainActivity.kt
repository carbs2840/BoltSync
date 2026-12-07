package com.boltsync.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.boltsync.app.ble.CyProtocol
import com.boltsync.app.ble.WatchBleManager
import com.boltsync.app.update.UpdateChecker
import com.boltsync.app.weather.WeatherService
import com.boltsync.app.weather.WeatherSyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("BoltSync v${BuildConfig.VERSION_NAME} — Invincible Plus", fontWeight = FontWeight.SemiBold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = selectedTab == 0, onClick = { selectedTab = 0 }, icon = { Icon(Icons.Filled.Bluetooth, null) }, label = { Text("Watch", fontSize = 11.sp, maxLines = 1) })
                NavigationBarItem(selected = selectedTab == 1, onClick = { selectedTab = 1 }, icon = { Icon(Icons.Filled.WbSunny, null) }, label = { Text("Weather", fontSize = 11.sp, maxLines = 1) })
                NavigationBarItem(selected = selectedTab == 2, onClick = { selectedTab = 2 }, icon = { Icon(Icons.Filled.Wallpaper, null) }, label = { Text("Dials", fontSize = 11.sp, maxLines = 1) })
                NavigationBarItem(selected = selectedTab == 3, onClick = { selectedTab = 3 }, icon = { Icon(Icons.Filled.Settings, null) }, label = { Text("Settings", fontSize = 11.sp, maxLines = 1) })
                NavigationBarItem(selected = selectedTab == 4, onClick = { selectedTab = 4 }, icon = { Icon(Icons.Filled.Terminal, null) }, label = { Text("Logs", fontSize = 11.sp, maxLines = 1) })
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            when (selectedTab) {
                0 -> WatchTab(ble) { permLauncher.launch(requiredPermissions) }
                1 -> WeatherTab(ble)
                2 -> DialsTab(ble)
                3 -> SettingsTab(ble)
                4 -> LogsTab(ble)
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
    val savedMac = remember { ble.savedMac() }

    LaunchedEffect(Unit) { ble.refreshKnownDevices() }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                            OutlinedButton(onClick = { ble.connect(savedMac, ble.savedName()) }) {
                                Text("Reconnect")
                            }
                        }
                    } else {
                        OutlinedButton(onClick = { ble.disconnect() }) { Text("Disconnect") }
                        Button(onClick = { ble.sendHandshakeAndSync() }) { Text("Sync All") }
                    }
                }
                if (!isConnected) {
                    TextButton(onClick = onRequestPerms) { Text("Grant Bluetooth & Location Permissions") }
                }
            }
        }

        if (isConnected) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Quick Actions", style = MaterialTheme.typography.titleMedium)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(modifier = Modifier.weight(1f), onClick = { ble.sendNormal(CyProtocol.packFindDevice()) }) {
                            Text("Find Watch")
                        }
                        OutlinedButton(modifier = Modifier.weight(1f), onClick = { ble.sendNormal(CyProtocol.packGetFunction()) }) {
                            Text("Read Specs")
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(modifier = Modifier.weight(1f), onClick = { ble.sendNormal(CyProtocol.packGetAllDials()) }) {
                            Text("List Dials")
                        }
                        OutlinedButton(modifier = Modifier.weight(1f), onClick = { ble.sendNormal(CyProtocol.packGetBattery()) }) {
                            Text("Read Battery")
                        }
                    }
                }
            }
        } else {
            Text("Paired / Nearby BLE Devices", style = MaterialTheme.typography.titleSmall)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(knownDevices) { dev ->
                    Card(modifier = Modifier.fillMaxWidth().clickable { ble.connect(dev.address, dev.name) }) {
                        Row(
                            modifier = Modifier.padding(14.dp).fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(dev.name, fontWeight = FontWeight.Medium)
                                Text(dev.address, fontSize = 12.sp, color = Color.Gray)
                            }
                            Text("Paired", fontSize = 12.sp, color = Color(0xFF81C784))
                        }
                    }
                }
                items(devices) { dev ->
                    Card(modifier = Modifier.fillMaxWidth().clickable { ble.connect(dev.address, dev.name) }) {
                        Row(
                            modifier = Modifier.padding(14.dp).fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(dev.name, fontWeight = FontWeight.Medium)
                                Text(dev.address, fontSize = 12.sp, color = Color.Gray)
                            }
                            Text("${dev.rssi} dBm", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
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
                                if (!hasLoc) {
                                    statusText = "Grant Location permission on the Watch tab first."
                                    return@Button
                                }
                                val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                                @Suppress("MissingPermission")
                                val loc = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                                    ?: lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                                if (loc != null) {
                                    syncCoords(loc.latitude, loc.longitude, "GPS (${"%.2f".format(loc.latitude)}, ${"%.2f".format(loc.longitude)})")
                                } else {
                                    statusText = "No cached GPS fix found—search your city below!"
                                }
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
                OutlinedTextField(
                    value = cityQuery,
                    onValueChange = { cityQuery = it },
                    label = { Text("Search City") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                Button(
                    modifier = Modifier.align(Alignment.CenterVertically),
                    onClick = {
                        if (cityQuery.isBlank()) return@Button
                        scope.launch {
                            try {
                                cityMatches = WeatherService.searchCity(cityQuery)
                            } catch (e: Exception) {
                                statusText = "Search error: ${e.message}"
                            }
                        }
                    }
                ) { Text("Find") }
            }
        }

        items(cityMatches) { match ->
            Card(
                modifier = Modifier.fillMaxWidth().clickable {
                    val label = "${match.name}, ${match.country}"
                    cityMatches = emptyList()
                    syncCoords(match.lat, match.lon, label)
                }
            ) {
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
fun DialsTab(ble: WatchBleManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val progress by ble.pushProgress.collectAsState()
    val pushStatus by ble.pushStatus.collectAsState()
    val detectedRes by ble.detectedResolution.collectAsState()
    val dialList by ble.dialList.collectAsState()
    val currentDial by ble.currentDial.collectAsState()

    var resolution by remember(detectedRes) { mutableIntStateOf(detectedRes) }
    var theme by remember { mutableIntStateOf(0) }
    var colorIdx by remember { mutableIntStateOf(0) }
    var timePos by remember { mutableIntStateOf(0) }
    var topMod by remember { mutableIntStateOf(1) }
    var bottomMod by remember { mutableIntStateOf(2) }
    var localMsg by remember { mutableStateOf("") }
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }

    val posNames = listOf("Center", "Top", "Bottom", "Left", "Right")
    val modNames = listOf("None", "Date", "Steps", "Calories", "HR", "Battery")

    fun getFileName(uri: Uri): String {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) return cursor.getString(idx)
        }
        return "ClockCustom.bin"
    }

    fun buildCustomPacket(changeBg: Boolean): ByteArray =
        CyProtocol.packCustomDialConfig(
            changeBg = changeBg,
            useDefaultBg = false,
            theme = theme,
            color = colorIdx,
            timePosition = timePos,
            timeTop = topMod,
            timeBottom = bottomMod
        )

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            localMsg = "Packing ${resolution}x$resolution (2048-color Median-Cut ABM)..."
            val res = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val bmp = BitmapFactory.decodeStream(stream) ?: return@use null
                    val cropped = CyProtocol.centerCropBitmap(bmp, resolution, resolution)
                    val bg = CyProtocol.buildAbmBin(bmp, resolution, resolution)
                    val thumb = CyProtocol.buildAbmBin(bmp, 300, 300)
                    Triple(cropped, thumb, bg)
                }
            }
            if (res == null) {
                localMsg = "Failed to decode image"
                return@launch
            }
            previewBitmap = res.first
            localMsg = "Uploading thumb (${res.second.size / 1024} KB) + bg (${res.third.size / 1024} KB)..."
            ble.pushWatchFaceFiles(
                listOf("user_clock_thumb.bin" to res.second, "user_clock_bg.bin" to res.third),
                customDialPacket = buildCustomPacket(changeBg = true)
            )
        }
    }

    val binPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val name = getFileName(uri)
            val bytes = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }
            if (bytes == null || bytes.isEmpty()) {
                localMsg = "Failed to read file"
                return@launch
            }
            localMsg = "Pushing dial $name (${bytes.size / 1024} KB)..."
            ble.pushWatchFaceFiles(listOf(name to bytes), customDialPacket = null)
        }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Custom Dial Modules & Wallpaper", style = MaterialTheme.typography.titleMedium)

                    previewBitmap?.let { bmp ->
                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "Watch preview",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(160.dp)
                                    .clip(CircleShape)
                                    .border(2.dp, Color(0xFF4FC3F7), CircleShape)
                            )
                        }
                    }

                    Text("Resolution", fontSize = 12.sp, color = Color.Gray)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = resolution == 466, onClick = { resolution = 466 }, label = { Text("466×466") })
                        FilterChip(selected = resolution == 454, onClick = { resolution = 454 }, label = { Text("454×454") })
                    }

                    Text("Style / Font (Theme)", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (0..4).forEach { i ->
                            FilterChip(selected = theme == i, onClick = { theme = i }, label = { Text("Theme ${i + 1}") })
                        }
                    }

                    Text("Text Color", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (0..6).forEach { i ->
                            FilterChip(selected = colorIdx == i, onClick = { colorIdx = i }, label = { Text("Color ${i + 1}") })
                        }
                    }

                    Text("Time Position", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        posNames.forEachIndexed { i, label ->
                            FilterChip(selected = timePos == i, onClick = { timePos = i }, label = { Text(label) })
                        }
                    }

                    Text("Top Module", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        modNames.forEachIndexed { i, label ->
                            FilterChip(selected = topMod == i, onClick = { topMod = i }, label = { Text(label) })
                        }
                    }

                    Text("Bottom Module", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        modNames.forEachIndexed { i, label ->
                            FilterChip(selected = bottomMod == i, onClick = { bottomMod = i }, label = { Text(label) })
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { photoPicker.launch("image/*") }) {
                            Text("Pick Photo & Upload")
                        }
                        OutlinedButton(onClick = { ble.sendNormal(buildCustomPacket(changeBg = false)) }) {
                            Text("Apply Modules")
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Push Watch Face Binary (.bin / Clock*)", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(onClick = { binPicker.launch("*/*") }) {
                        Text("Pick .bin Watch Face & Upload")
                    }
                }
            }
        }

        if (localMsg.isNotEmpty()) item { Text(localMsg, fontSize = 13.sp) }
        if (pushStatus.isNotEmpty()) item { Text(pushStatus, fontSize = 13.sp, color = Color(0xFF81C784)) }
        progress?.let { p ->
            item { LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) }
        }

        if (dialList.isNotEmpty()) {
            item { Text("Installed Watch Faces (Active: $currentDial)", style = MaterialTheme.typography.titleSmall) }
            items(dialList.take(20)) { dialId ->
                Card(
                    modifier = Modifier.fillMaxWidth().clickable {
                        ble.sendNormal(CyProtocol.packSetCurrentDial(dialId))
                    }
                ) {
                    Row(modifier = Modifier.padding(12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(dialId, fontFamily = FontFamily.Monospace)
                        Text(if (dialId == currentDial) "Active" else "Tap to Apply", color = Color(0xFF4FC3F7), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

private fun isRemoteNewer(tag: String): Boolean {
    val clean = tag.removePrefix("v").trim()
    val parts = clean.split("-")
    val verStr = parts.getOrNull(0) ?: return false
    val remoteRun = parts.getOrNull(1)?.toIntOrNull() ?: 0
    if (BuildConfig.BUILD_RUN > 0 && remoteRun > 0) {
        return remoteRun > BuildConfig.BUILD_RUN
    }
    return verStr != BuildConfig.VERSION_NAME
}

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

    var repoInput by remember { mutableStateOf(prefs.getString("gh_repo", "") ?: "") }
    var tokenInput by remember { mutableStateOf(prefs.getString("gh_token", "") ?: "") }
    var updateStatus by remember {
        mutableStateOf("Installed: v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.BUILD_RUN})")
    }
    var latestRelease by remember { mutableStateOf<UpdateChecker.ReleaseInfo?>(null) }
    var updateAvailable by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableStateOf<Float?>(null) }
    var isBusy by remember { mutableStateOf(false) }

    fun installApk(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            updateStatus = "Allow 'Install unknown apps' for BoltSync, then tap Download & Install again."
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("BoltSync App Update", style = MaterialTheme.typography.titleMedium)
                    Text(
                        updateStatus,
                        fontSize = 13.sp,
                        color = if (updateAvailable) Color(0xFF81C784) else Color(0xFF4FC3F7)
                    )

                    OutlinedTextField(
                        value = repoInput,
                        onValueChange = { repoInput = it },
                        label = { Text("GitHub Repo (e.g. username/BoltSync)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        label = { Text("GitHub Token (blank if Public)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = !isBusy && repoInput.contains("/"),
                            onClick = {
                                prefs.edit()
                                    .putString("gh_repo", repoInput.trim())
                                    .putString("gh_token", tokenInput.trim())
                                    .apply()
                                scope.launch {
                                    isBusy = true
                                    updateAvailable = false
                                    updateStatus = "Checking GitHub Releases..."
                                    try {
                                        val rel = UpdateChecker.fetchLatestRelease(repoInput, tokenInput.ifBlank { null })
                                        latestRelease = rel
                                        val newer = isRemoteNewer(rel.tagName)
                                        updateAvailable = newer
                                        updateStatus = if (newer) {
                                            "Update available: ${rel.releaseName} (${rel.tagName})"
                                        } else {
                                            "You are on the latest version (${rel.tagName})"
                                        }
                                    } catch (e: Exception) {
                                        updateStatus = "Check failed: ${e.message}"
                                    } finally {
                                        isBusy = false
                                    }
                                }
                            }
                        ) { Text("Check Update") }

                        if (updateAvailable && latestRelease != null) {
                            OutlinedButton(
                                enabled = !isBusy,
                                onClick = {
                                    val rel = latestRelease ?: return@OutlinedButton
                                    scope.launch {
                                        isBusy = true
                                        downloadProgress = 0f
                                        updateStatus = "Downloading ${rel.apkFileName}..."
                                        try {
                                            val dest = File(context.cacheDir, rel.apkFileName)
                                            UpdateChecker.downloadApk(rel, dest, tokenInput.ifBlank { null }) { p ->
                                                downloadProgress = p
                                            }
                                            updateStatus = "Downloaded! Launching installer..."
                                            installApk(dest)
                                        } catch (e: Exception) {
                                            updateStatus = "Download failed: ${e.message}"
                                        } finally {
                                            isBusy = false
                                            downloadProgress = null
                                        }
                                    }
                                }
                            ) { Text("Download & Install") }
                        }
                    }

                    downloadProgress?.let { p ->
                        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                    }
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

                    Button(
                        enabled = isConnected,
                        onClick = { ble.refreshWatchFirmwareInfo() }
                    ) { Text("Check Watch Firmware") }

                    Text(
                        "Fire-Boltt's official OTA firmware server is offline and no standalone OTA binaries exist publicly. Flashing unverified firmware files is disabled to protect your watch from bricking.",
                        fontSize = 11.sp,
                        color = Color.Gray
                    )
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
            OutlinedTextField(
                value = rawHex,
                onValueChange = { rawHex = it },
                label = { Text("Raw Hex -> 6e400002") },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
            Button(
                modifier = Modifier.align(Alignment.CenterVertically),
                onClick = {
                    val clean = rawHex.replace(" ", "").trim()
                    if (clean.length >= 2 && clean.length % 2 == 0) {
                        ble.sendNormal(CyProtocol.hexToBytes(clean))
                    }
                }
            ) { Text("Send") }
        }
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Live BLE Console", style = MaterialTheme.typography.titleSmall)
            Row {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(logs.joinToString("\n")))
                }) { Text("Copy") }
                TextButton(onClick = { ble.clearLogs() }) { Text("Clear") }
            }
        }
        Card(modifier = Modifier.fillMaxSize()) {
            LazyColumn(modifier = Modifier.padding(10.dp)) {
                items(logs.reversed()) { line ->
                    Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            }
        }
    }
}
