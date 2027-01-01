package com.boltsync.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.boltsync.app.ble.CyProtocol
import com.boltsync.app.ble.WatchBleManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.droidsonroids.gif.GifDrawable
import java.io.File
import java.io.FileOutputStream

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
    var gifIntervalMs by remember { mutableIntStateOf(200) }
    var gifMaxFrames by remember { mutableIntStateOf(10) }
    var gifFastSize by remember { mutableStateOf(false) }
    var currentAnimFrame by remember { mutableIntStateOf(0) }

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

    var localMsg by remember { mutableStateOf("") }
    var showCropDialog by remember { mutableStateOf(false) }

    val posNames = listOf("Center", "Top", "Bottom", "Left", "Right")
    val modNames = listOf("None", "Date", "Steps", "Calories", "HR", "Battery")
    val colorLabels = listOf("White", "Orange", "Black", "Red", "Yellow", "Blue", "Green")
    val previewColors = listOf(
        Color(0xFFFFFFFF), Color(0xFFF87B28), Color(0xFF000000),
        Color(0xFFF05151), Color(0xFFFCEF1A), Color(0xFF3BB9EE), Color(0xFF6AED50)
    )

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

    val savedPhotoFile = remember { File(context.filesDir, "last_dial_source.jpg") }
    LaunchedEffect(Unit) {
        if (sourceBitmap == null && savedPhotoFile.exists()) {
            withContext(Dispatchers.IO) { BitmapFactory.decodeFile(savedPhotoFile.absolutePath) }?.let { sourceBitmap = it }
        }
    }

    LaunchedEffect(gifFrames, gifIntervalMs) {
        if (gifFrames.isNotEmpty()) {
            while (true) {
                delay(gifIntervalMs.toLong().coerceAtLeast(30L))
                currentAnimFrame = (currentAnimFrame + 1) % gifFrames.size
            }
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

    fun clampPan(bmp: Bitmap, z: Float, px: Float, py: Float): Pair<Float, Float> {
        val base = maxOf(resolution.toFloat() / bmp.width, resolution.toFloat() / bmp.height) * z.coerceAtLeast(0.5f)
        val maxX = maxOf(resolution * 0.45f, ((bmp.width * base) - resolution) / 2f)
        val maxY = maxOf(resolution * 0.45f, ((bmp.height * base) - resolution) / 2f)
        return px.coerceIn(-maxX, maxX) to py.coerceIn(-maxY, maxY)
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

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            localMsg = "Loading photo into studio..."
            val bmp = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)?.also { decoded ->
                        FileOutputStream(savedPhotoFile).use { out -> decoded.compress(Bitmap.CompressFormat.JPEG, 95, out) }
                    }
                }
            }
            if (bmp == null) {
                localMsg = "Failed to decode image"
            } else {
                gifFrames = emptyList()
                sourceBitmap = bmp
                zoom = 1f; panX = 0f; panY = 0f
                saveModulePrefs()
                localMsg = "Photo loaded! Adjust frame/modules, then tap Flash to Watch."
            }
        }
    }

    val gifPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            localMsg = "Extracting GIF frames..."
            val frames = withContext(Dispatchers.IO) {
                val list = mutableListOf<Bitmap>()
                var gif: GifDrawable? = null
                try {
                    gif = GifDrawable(context.contentResolver, uri)
                    val total = gif.numberOfFrames.coerceAtLeast(1)
                    val maxFrames = 24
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
                localMsg = "Loaded ${frames.size} animated frames! Adjust speed & tap Flash."
            }
        }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Watch Face Studio", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                    val modColor = previewColors.getOrElse(colorIdx) { Color.White }
                    val overlayAlign = when (timePos) {
                        1 -> Alignment.TopCenter
                        2 -> Alignment.BottomCenter
                        3 -> Alignment.CenterStart
                        4 -> Alignment.CenterEnd
                        else -> Alignment.Center
                    }

                    Box(
                        modifier = Modifier
                            .size(210.dp)
                            .clip(CircleShape)
                            .background(Color.Black)
                            .border(3.5.dp, Color(0xFF4FC3F7), CircleShape)
                            .clickable(enabled = sourceBitmap != null && gifFrames.isEmpty()) { showCropDialog = true },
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
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.align(Alignment.Center)) {
                                Icon(Icons.Filled.Wallpaper, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(36.dp))
                                Spacer(Modifier.height(4.dp))
                                Text("Pick Photo or GIF", color = Color.Gray, fontSize = 12.sp)
                            }
                        }

                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            val tStr = modPreviewText(topMod)
                            if (tStr.isNotEmpty()) Text(tStr, color = modColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                "10:08",
                                color = modColor,
                                fontSize = when (theme) { 1 -> 34.sp; 2 -> 30.sp; else -> 32.sp },
                                fontWeight = if (theme == 3) FontWeight.Light else FontWeight.ExtraBold,
                                fontFamily = if (theme == 4) FontFamily.Monospace else FontFamily.Default
                            )
                            val bStr = modPreviewText(bottomMod)
                            if (bStr.isNotEmpty()) Text(bStr, color = modColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(modifier = Modifier.weight(1f), onClick = { photoPicker.launch("image/*") }) { Text("📷 Photo") }
                        OutlinedButton(modifier = Modifier.weight(1f), onClick = { gifPicker.launch("image/gif") }) { Text("🎞️ GIF") }
                        if (sourceBitmap != null && gifFrames.isEmpty()) {
                            OutlinedButton(modifier = Modifier.weight(1f), onClick = { showCropDialog = true }) { Text("✂️ Crop") }
                        }
                    }

                    Button(
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        enabled = sourceBitmap != null,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4FC3F7), contentColor = Color.Black),
                        onClick = {
                            val bmp = sourceBitmap ?: return@Button
                            saveModulePrefs()
                            scope.launch {
                                if (gifFrames.isNotEmpty()) {
                                    val useCount = minOf(gifMaxFrames, gifFrames.size)
                                    val chosen = gifFrames.take(useCount)
                                    localMsg = "Compiling native Clock10000_res (${chosen.size} frames)..."
                                    val compiled = withContext(Dispatchers.IO) {
                                        CyProtocol.buildNativeAnimatedClockBin(chosen, gifIntervalMs, resolution = resolution, animSize = if (gifFastSize) 320 else resolution, timeColor = previewColors.getOrElse(colorIdx) { Color.White }.toArgb(), timeTheme = theme, timePos = timePos)
                                    }
                                    localMsg = "Pushing animated dial (${compiled.second.size / 1024} KB)..."
                                    ble.pushWatchFaceFiles(
                                        listOf(compiled.first to compiled.second),
                                        customDialPacket = CyProtocol.packSetCurrentDial("000D2710"),
                                        refreshDials = true
                                    )
                                } else {
                                    localMsg = "Packing ${resolution}x$resolution ABM..."
                                    val pair = withContext(Dispatchers.IO) {
                                        val croppedBg = CyProtocol.cropWithTransform(bmp, resolution, resolution, zoom, panX, panY, overlaySpec)
                                        val croppedThumb = Bitmap.createScaledBitmap(croppedBg, 300, 300, true)
                                        CyProtocol.buildAbmBinFromCropped(croppedThumb) to CyProtocol.buildAbmBinFromCropped(croppedBg)
                                    }
                                    localMsg = "Uploading to watch (${pair.second.size / 1024} KB)..."
                                    ble.pushWatchFaceFiles(
                                        listOf("user_clock_thumb.bin" to pair.first, "user_clock_bg.bin" to pair.second),
                                        customDialPacket = buildCustomPacket(changeBg = true)
                                    )
                                }
                            }
                        }
                    ) {
                        Icon(Icons.Filled.FlashOn, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(if (gifFrames.isNotEmpty()) "Flash Animated Watch Face" else "Flash Wallpaper to Watch", fontWeight = FontWeight.Bold)
                    }

                    if (localMsg.isNotEmpty()) Text(localMsg, fontSize = 12.sp, color = Color(0xFF81C784))
                    if (pushStatus.isNotEmpty()) Text(pushStatus, fontSize = 12.sp, color = Color(0xFF4FC3F7))
                    progress?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) }
                }
            }
        }

        if (gifFrames.isNotEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("GIF Animation Speed & Frames", style = MaterialTheme.typography.titleSmall, color = Color(0xFF81C784))
                        val useCount = minOf(gifMaxFrames, gifFrames.size)
                        Text("Using $useCount/${gifFrames.size} frames • ${gifIntervalMs}ms/frame", fontSize = 12.sp, color = Color.Gray)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = gifFastSize, onClick = { gifFastSize = true }, label = { Text("320px (2x Faster)") })
                            FilterChip(selected = !gifFastSize, onClick = { gifFastSize = false }, label = { Text("${resolution}px (Full)") })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Frames: $useCount", fontSize = 12.sp)
                            Slider(value = gifMaxFrames.toFloat(), onValueChange = { gifMaxFrames = it.toInt() }, valueRange = 2f..24f, modifier = Modifier.weight(1f))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("${gifIntervalMs}ms", fontSize = 12.sp)
                            Slider(value = gifIntervalMs.toFloat(), onValueChange = { gifIntervalMs = it.toInt() }, valueRange = 200f..1000f, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Watch Style & Colors", style = MaterialTheme.typography.titleMedium)

                    Text("Text Color (7 Official Colors)", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        colorLabels.forEachIndexed { i, label ->
                            FilterChip(
                                selected = colorIdx == i,
                                onClick = { colorIdx = i; saveModulePrefs() },
                                leadingIcon = { Box(modifier = Modifier.size(12.dp).clip(CircleShape).background(previewColors[i]).border(1.dp, Color.Gray, CircleShape)) },
                                label = { Text(label) }
                            )
                        }
                    }

                    Text("Font Style (Theme 1–5)", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (0..4).forEach { i -> FilterChip(selected = theme == i, onClick = { theme = i; saveModulePrefs() }, label = { Text("Theme ${i + 1}") }) }
                    }

                    Text("Clock Position", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        posNames.forEachIndexed { i, label -> FilterChip(selected = timePos == i, onClick = { timePos = i; saveModulePrefs() }, label = { Text(label) }) }
                    }

                    Text("Top Complication", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        modNames.forEachIndexed { i, label -> FilterChip(selected = topMod == i, onClick = { topMod = i; saveModulePrefs() }, label = { Text(label) }) }
                    }

                    Text("Bottom Complication", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        modNames.forEachIndexed { i, label -> FilterChip(selected = bottomMod == i, onClick = { bottomMod = i; saveModulePrefs() }, label = { Text(label) }) }
                    }

                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { saveModulePrefs(); ble.sendNormal(buildCustomPacket(changeBg = false)) }
                    ) {
                        Text("Apply Complications Only (No Re-Upload)")
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Studio Overlays (Bake into Wallpaper)", style = MaterialTheme.typography.titleMedium, color = Color(0xFF4FC3F7))

                    Text("Bezel Ring Style", fontSize = 12.sp, color = Color.Gray)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("None", "Ring", "Ticks", "Ring + Ticks").forEachIndexed { i, lbl ->
                            FilterChip(selected = ringStyle == i, onClick = { ringStyle = i; saveModulePrefs() }, label = { Text(lbl) })
                        }
                    }

                    Text("Overlay Color (12 Shades)", fontSize = 12.sp, color = Color.Gray)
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

                    OutlinedTextField(
                        value = customOvText,
                        onValueChange = { customOvText = it; saveModulePrefs() },
                        label = { Text("Custom Quote / Name") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Text("Weather Snapshot Badge ($weatherBadgeText)", fontSize = 13.sp)
                            Text("Bakes latest weather on dial", fontSize = 11.sp, color = Color.Gray)
                        }
                        Switch(checked = showWeatherBadge, onCheckedChange = { showWeatherBadge = it; saveModulePrefs() })
                    }
                }
            }
        }

        if (dialList.isNotEmpty()) {
            val dupCounts = dialList.groupingBy { it }.eachCount()
            val sortedDials = dialList.sortedWith(
                compareByDescending<String> { (dupCounts[it] ?: 0) > 1 }
                    .thenByDescending { !it.startsWith("800D", ignoreCase = true) }
                    .thenByDescending { it == currentDial }
            )
            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Installed Dials (${dialList.size} • Active: $currentDial)", style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = { ble.sendNormal(CyProtocol.packGetAllDials()) }) { Text("Refresh") }
                }
            }
            items(sortedDials) { dialId ->
                val isDup = (dupCounts[dialId] ?: 0) > 1
                val isCustom = !dialId.startsWith("800D", ignoreCase = true)
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).clickable { ble.sendNormal(CyProtocol.packSetCurrentDial(dialId)) }) {
                            Text(
                                buildString {
                                    append(dialId)
                                    if (isDup) append(" [DUPLICATE x${dupCounts[dialId]}]")
                                    else if (isCustom) append(" [Custom]")
                                },
                                fontFamily = FontFamily.Monospace,
                                fontWeight = if (dialId == currentDial || isDup || isCustom) FontWeight.Bold else FontWeight.Normal,
                                color = if (isDup) Color(0xFFFFB74D) else Color.Unspecified
                            )
                            Text(if (dialId == currentDial) "Active on watch" else "Tap to switch", color = if (dialId == currentDial) Color(0xFF81C784) else Color(0xFF4FC3F7), fontSize = 11.sp)
                        }
                        IconButton(onClick = {
                            if (!dialId.startsWith("800D", ignoreCase = true)) {
                            val idNum = dialId.toLongOrNull(16)?.toInt() ?: 0
                            val clockId = idNum and 0xFFFF
                            val resName = "Clock${clockId}_res"
                            ble.pushWatchFaceFiles(listOf(resName to "BADMAGIC                        ".toByteArray(Charsets.US_ASCII)), refreshDials = true)
                        } else {
                            ble.sendNormal(CyProtocol.packDeleteDial(dialId))
                        }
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
            title = { Text("Frame Wallpaper (Drag & Pinch)") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        modifier = Modifier
                            .size(240.dp)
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
            confirmButton = { Button(onClick = { saveModulePrefs(); showCropDialog = false }) { Text("Done") } },
            dismissButton = { TextButton(onClick = { zoom = 1f; panX = 0f; panY = 0f }) { Text("Reset") } }
        )
    }
}
