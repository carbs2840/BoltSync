package com.boltsync.app.ble

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.boltsync.app.health.HealthDb
import com.boltsync.app.weather.WeatherService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedList
import java.util.Locale
import java.io.ByteArrayOutputStream
import java.util.UUID

@SuppressLint("MissingPermission")
class WatchBleManager private constructor(private val context: Context) {

    companion object {
        @Volatile
        private var instance: WatchBleManager? = null

        fun getInstance(context: Context): WatchBleManager =
            instance ?: synchronized(this) {
                instance ?: WatchBleManager(context.applicationContext).also { instance = it }
            }

        private const val PREFS = "boltsync_prefs"
        private const val KEY_MAC = "saved_mac"
        private const val KEY_NAME = "saved_name"
    }

    data class ScannedDevice(val name: String, val address: String, val rssi: Int)
    data class HealthStats(val steps: Int = 0, val distanceMeters: Int = 0, val caloriesRaw: Int = 0)
    data class SleepStats(val deepMin: Int = 0, val lightMin: Int = 0, val awakeMin: Int = 0, val start: String = "", val end: String = "")

    private data class WriteOp(val service: UUID, val charUuid: UUID, val data: ByteArray, var retries: Int = 0)
    private data class HealthStep(val cmd: ByteArray, val expectedOpcode: Int, val expectedDate: String, val label: String)

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager.adapter
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(Dispatchers.IO)
    private val db = HealthDb.getInstance(context)

    private var gatt: BluetoothGatt? = null
    private var negotiatedMtu = 247
    private val writeQueue = LinkedList<WriteOp>()
    private var isWriting = false

    private val _connState = MutableStateFlow("Disconnected")
    val connState: StateFlow<String> = _connState

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning

    private val _scannedDevices = MutableStateFlow<List<ScannedDevice>>(emptyList())
    val scannedDevices: StateFlow<List<ScannedDevice>> = _scannedDevices

    private val _knownDevices = MutableStateFlow<List<ScannedDevice>>(emptyList())
    val knownDevices: StateFlow<List<ScannedDevice>> = _knownDevices

    private val _battery = MutableStateFlow<Int?>(null)
    val battery: StateFlow<Int?> = _battery

    private val _firmware = MutableStateFlow("")
    val firmware: StateFlow<String> = _firmware

    private val _modelNumber = MutableStateFlow("")
    val modelNumber: StateFlow<String> = _modelNumber

    private val _hardwareRev = MutableStateFlow("")
    val hardwareRev: StateFlow<String> = _hardwareRev

    private val _softwareRev = MutableStateFlow("")
    val softwareRev: StateFlow<String> = _softwareRev

    private val _watchSpecs = MutableStateFlow("")
    val watchSpecs: StateFlow<String> = _watchSpecs

    private val _detectedResolution = MutableStateFlow(466)
    val detectedResolution: StateFlow<Int> = _detectedResolution

    private val _currentDial = MutableStateFlow("")
    val currentDial: StateFlow<String> = _currentDial

    private val _dialList = MutableStateFlow<List<String>>(emptyList())
    val dialList: StateFlow<List<String>> = _dialList

    private val _healthStats = MutableStateFlow(HealthStats())
    val healthStats: StateFlow<HealthStats> = _healthStats

    private val _sleepStats = MutableStateFlow(SleepStats())
    val sleepStats: StateFlow<SleepStats> = _sleepStats

    private val _history30Days = MutableStateFlow<List<HealthDb.DailyRecord>>(db.loadLast30Days())
    val history30Days: StateFlow<List<HealthDb.DailyRecord>> = _history30Days

    private val _selectedDate = MutableStateFlow(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()))
    val selectedDate: StateFlow<String> = _selectedDate

    private val _selectedHr = MutableStateFlow<List<HealthDb.HrPoint>>(db.loadHrForDate(_selectedDate.value))
    val selectedHr: StateFlow<List<HealthDb.HrPoint>> = _selectedHr

    private val _selectedSpo2 = MutableStateFlow<List<HealthDb.Spo2Point>>(db.loadSpo2ForDate(_selectedDate.value))
    val selectedSpo2: StateFlow<List<HealthDb.Spo2Point>> = _selectedSpo2

    private val _selectedBp = MutableStateFlow<List<HealthDb.BpPoint>>(db.loadBpForDate(_selectedDate.value))
    val selectedBp: StateFlow<List<HealthDb.BpPoint>> = _selectedBp

    private val _healthSyncStatus = MutableStateFlow("")
    val healthSyncStatus: StateFlow<String> = _healthSyncStatus

    private val _timingHrEnabled = MutableStateFlow<Boolean?>(null)
    val timingHrEnabled: StateFlow<Boolean?> = _timingHrEnabled

    private val _raiseToWake = MutableStateFlow<Boolean?>(null)
    val raiseToWake: StateFlow<Boolean?> = _raiseToWake

    private val _alarms = MutableStateFlow<List<CyProtocol.AlarmItem>>(
        (0..4).map { CyProtocol.AlarmItem(it, false, 7, 0) }
    )
    val alarms: StateFlow<List<CyProtocol.AlarmItem>> = _alarms

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs

    private val _pushProgress = MutableStateFlow<Float?>(null)
    val pushProgress: StateFlow<Float?> = _pushProgress

    private val _pushStatus = MutableStateFlow("")
    val pushStatus: StateFlow<String> = _pushStatus

    private var isOtaActive = false
    private var otaBytes: ByteArray = byteArrayOf()
    private var otaUnitSize = 256
    private val otaRxBuf = ByteArrayOutputStream()
    private var otaBytesSent = 0L

    private val pendingPushFiles = mutableListOf<Pair<String, ByteArray>>()
    private var pushFileIndex = 0
    private var currentChunks: List<ByteArray> = emptyList()
    private var chunkIndex = 0
    private var isPushingDial = false
    private var waitingForInitAck = false
    private var waitingForVerify = false
    private var postCustomDialPacket: ByteArray? = null
    private var refreshDialsAfterPush = false

    private val dialHexBuffer = StringBuilder()
    private var sportPkt0: ByteArray? = null
    private var sportCurrentDate = ""
    private val hrPackets = mutableListOf<ByteArray>()
    private var hrTotalPackets = 0
    private val timingPackets = mutableListOf<ByteArray>()
    private var timingTotalPackets = 0

    private val healthQueue = LinkedList<HealthStep>()
    private var activeHealthStep: HealthStep? = null
    private val healthTimeoutRunnable = Runnable {
        activeHealthStep?.let { log("Timeout on ${it.label}") }
        advanceHealthQueue()
    }

    private val infoChars = listOf(
        CyProtocol.CHAR_FIRMWARE_REV,
        CyProtocol.CHAR_MODEL_NUM,
        CyProtocol.CHAR_HW_REV,
        CyProtocol.CHAR_SW_REV
    )
    private var infoStep = 0
    private var runHandshakeAfterInfo = false

    fun savedMac(): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MAC, null)

    fun savedName(): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_NAME, "FireBoltt 097") ?: "FireBoltt 097"

    private fun saveDevice(name: String, mac: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MAC, mac)
            .putString(KEY_NAME, name)
            .apply()
    }

    fun selectHistoryDate(date: String) {
        _selectedDate.value = date
        _selectedHr.value = db.loadHrForDate(date)
        _selectedSpo2.value = db.loadSpo2ForDate(date)
        _selectedBp.value = db.loadBpForDate(date)
    }

    private fun refreshDbFlows() {
        val list = db.loadLast30Days()
        _history30Days.value = list
        val sel = _selectedDate.value
        _selectedHr.value = db.loadHrForDate(sel)
        _selectedSpo2.value = db.loadSpo2ForDate(sel)
        _selectedBp.value = db.loadBpForDate(sel)
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        list.firstOrNull { it.date == today }?.let { rec ->
            _healthStats.value = HealthStats(rec.steps, rec.distanceMeters, rec.caloriesRaw)
            if (rec.totalSleepMin > 0) {
                _sleepStats.value = SleepStats(rec.deepMin, rec.lightMin, rec.awakeMin, rec.sleepStart, rec.sleepEnd)
            }
        }
    }

    fun refreshKnownDevices() {
        try {
            val map = LinkedHashMap<String, ScannedDevice>()
            bluetoothManager.getConnectedDevices(BluetoothProfile.GATT).forEach { dev ->
                map[dev.address] = ScannedDevice(dev.name ?: "Connected BLE", dev.address, 0)
            }
            adapter?.bondedDevices?.forEach { dev ->
                if (!map.containsKey(dev.address)) {
                    map[dev.address] = ScannedDevice(dev.name ?: "Bonded Device", dev.address, 0)
                }
            }
            _knownDevices.value = map.values.toList()
        } catch (_: Exception) {}
    }

    fun log(msg: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            _logs.value = (_logs.value + msg).takeLast(180)
        } else {
            mainHandler.post { _logs.value = (_logs.value + msg).takeLast(180) }
        }
    }

    fun clearLogs() { _logs.value = emptyList() }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val name = dev.name ?: result.scanRecord?.deviceName ?: return
            val mac = dev.address ?: return
            val list = _scannedDevices.value.toMutableList()
            val idx = list.indexOfFirst { it.address == mac }
            val item = ScannedDevice(name, mac, result.rssi)
            if (idx >= 0) list[idx] = item else list.add(item)
            _scannedDevices.value = list.sortedByDescending { it.rssi }
        }
    }

    fun startScan() {
        refreshKnownDevices()
        val scanner = adapter?.bluetoothLeScanner ?: run { log("BLE scanner unavailable"); return }
        _scannedDevices.value = emptyList()
        _isScanning.value = true
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, scanCallback)
        log("Scanning BLE devices...")
        mainHandler.postDelayed({ stopScan() }, 10_000L)
    }

    fun stopScan() {
        if (_isScanning.value) {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
            _isScanning.value = false
        }
    }

    fun connect(address: String, name: String = "FireBoltt 097") {
        stopScan()
        disconnect()
        val dev = adapter?.getRemoteDevice(address) ?: return
        saveDevice(name, address)
        _connState.value = "Connecting to $name..."
        log("Connecting to $address...")
        gatt = dev.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnect() {
        resetDialPushState()
        healthQueue.clear()
        activeHealthStep = null
        mainHandler.removeCallbacks(healthTimeoutRunnable)
        writeQueue.clear()
        isWriting = false
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        _isConnected.value = false
        _connState.value = "Disconnected"
    }

    private fun resetDialPushState() {
        isOtaActive = false
        otaBytes = byteArrayOf()
        otaRxBuf.reset()
        isPushingDial = false
        waitingForInitAck = false
        waitingForVerify = false
        postCustomDialPacket = null
        refreshDialsAfterPush = false
        gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
    }

    fun refreshWatchFirmwareInfo() {
        val g = gatt ?: return
        if (!_isConnected.value) return
        readDeviceInfoChain(g, handshakeAfter = false)
    }

    private fun readDeviceInfoChain(g: BluetoothGatt, handshakeAfter: Boolean) {
        infoStep = 0
        runHandshakeAfterInfo = handshakeAfter
        readNextInfoStep(g)
    }

    private fun readNextInfoStep(g: BluetoothGatt) {
        val svc = g.getService(CyProtocol.SERVICE_DEVICE_INFO)
        while (infoStep < infoChars.size) {
            val uuid = infoChars[infoStep++]
            val ch = svc?.getCharacteristic(uuid)
            if (ch != null && g.readCharacteristic(ch)) return
        }
        if (runHandshakeAfterInfo) {
            runHandshakeAfterInfo = false
            sendHandshakeAndSync()
        } else {
            sendNormal(CyProtocol.packGetFunction())
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            mainHandler.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    _connState.value = "Discovering services..."
                    log("Connected (status=$status), discovering services...")
                    g.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    _isConnected.value = false
                    _connState.value = "Disconnected ($status)"
                    if (isPushingDial) {
                        _pushStatus.value = "Upload stopped: disconnected ($status)"
                        _pushProgress.value = null
                    }
                    resetDialPushState()
                    healthQueue.clear()
                    activeHealthStep = null
                    writeQueue.clear()
                    isWriting = false
                    log("Disconnected (status=$status)")
                    g.close()
                    if (gatt == g) gatt = null
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            mainHandler.post {
                if (status != BluetoothGatt.GATT_SUCCESS) { log("Service discovery failed: $status"); return@post }
                log("Services discovered! Requesting MTU 512...")
                g.requestMtu(512)
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            mainHandler.post {
                negotiatedMtu = mtu
                log("MTU = $mtu (status=$status)")
                enableNotify(g, CyProtocol.SERVICE_NORMAL, CyProtocol.CHAR_NORMAL_NOTIFY)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            mainHandler.post {
                val charUuid = descriptor.characteristic.uuid
                if (charUuid == CyProtocol.CHAR_NORMAL_NOTIFY) {
                    log("Normal notify enabled")
                    enableNotify(g, CyProtocol.SERVICE_FILE, CyProtocol.CHAR_FILE_NOTIFY)
                } else if (charUuid == CyProtocol.CHAR_FILE_NOTIFY) {
                    val hasOta = g.getService(CyProtocol.SERVICE_OTA)?.getCharacteristic(CyProtocol.CHAR_OTA_NOTIFY) != null
                    if (hasOta) {
                        log("File notify enabled -> Enabling OTA notify...")
                        enableNotify(g, CyProtocol.SERVICE_OTA, CyProtocol.CHAR_OTA_NOTIFY)
                    } else {
                        log("File notify enabled -> Reading device info...")
                        _isConnected.value = true
                        _connState.value = "Connected (${savedName()})"
                        readDeviceInfoChain(g, handshakeAfter = true)
                    }
                } else if (charUuid == CyProtocol.CHAR_OTA_NOTIFY) {
                    log("OTA notify enabled -> Reading device info...")
                    _isConnected.value = true
                    _connState.value = "Connected (${savedName()})"
                    readDeviceInfoChain(g, handshakeAfter = true)
                }
            }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            mainHandler.post { handleCharRead(g, characteristic.uuid, value) }
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            val v = characteristic.value ?: byteArrayOf()
            mainHandler.post { handleCharRead(g, characteristic.uuid, v) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            mainHandler.post {
                isWriting = false
                if (isPushingDial && !waitingForInitAck && !waitingForVerify &&
                    characteristic.uuid == CyProtocol.CHAR_FILE_WRITE && writeQueue.isEmpty()
                ) {
                    sendNextDialChunk()
                } else {
                    drainWriteQueue()
                }
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            mainHandler.post { handleNotify(characteristic.uuid, value) }
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            val v = characteristic.value ?: byteArrayOf()
            mainHandler.post { handleNotify(characteristic.uuid, v) }
        }
    }

    private fun handleCharRead(g: BluetoothGatt, uuid: UUID, value: ByteArray) {
        val text = value.toString(Charsets.UTF_8).trim()
        when (uuid) {
            CyProtocol.CHAR_FIRMWARE_REV -> { _firmware.value = text; log("Firmware: $text") }
            CyProtocol.CHAR_MODEL_NUM -> { _modelNumber.value = text; log("Model: $text") }
            CyProtocol.CHAR_HW_REV -> { _hardwareRev.value = text; log("Hardware: $text") }
            CyProtocol.CHAR_SW_REV -> { _softwareRev.value = text; log("Software: $text") }
        }
        readNextInfoStep(g)
    }

    private fun enableNotify(g: BluetoothGatt, serviceUuid: UUID, charUuid: UUID) {
        val ch = g.getService(serviceUuid)?.getCharacteristic(charUuid) ?: return
        g.setCharacteristicNotification(ch, true)
        val desc = ch.getDescriptor(CyProtocol.CCCD_UUID) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            @Suppress("DEPRECATION")
            desc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            g.writeDescriptor(desc)
        }
    }

    fun sendNormal(data: ByteArray) {
        enqueueWrite(CyProtocol.SERVICE_NORMAL, CyProtocol.CHAR_NORMAL_WRITE, data)
    }

    private fun sendFileWrite(data: ByteArray) {
        enqueueWrite(CyProtocol.SERVICE_FILE, CyProtocol.CHAR_FILE_WRITE, data)
    }

    private fun enqueueWrite(service: UUID, charUuid: UUID, data: ByteArray) {
        mainHandler.post {
            writeQueue.add(WriteOp(service, charUuid, data))
            if (!isWriting) drainWriteQueue()
        }
    }

    private fun drainWriteQueue() {
        val g = gatt ?: return
        if (isWriting || writeQueue.isEmpty()) return
        val op = writeQueue.peek() ?: return
        val ch = g.getService(op.service)?.getCharacteristic(op.charUuid) ?: run {
            writeQueue.poll(); log("Missing char ${op.charUuid}"); drainWriteQueue(); return
        }
        isWriting = true
        if (op.retries == 0 && ((!isPushingDial && !isOtaActive) || op.data.size <= 32)) {
            log("TX -> ${CyProtocol.bytesToHex(op.data)}")
        }
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(ch, op.data, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            @Suppress("DEPRECATION")
            ch.value = op.data
            @Suppress("DEPRECATION")
            g.writeCharacteristic(ch)
        }
        if (ok) {
            writeQueue.poll()
        } else {
            isWriting = false
            if (op.retries < 10) {
                op.retries++
                mainHandler.postDelayed({ drainWriteQueue() }, 40L)
            } else {
                writeQueue.poll()
                log("Write failed after retries")
                if (isPushingDial) {
                    resetDialPushState()
                    _pushStatus.value = "Upload failed (BLE write busy — try fewer frames)"
                    _pushProgress.value = null
                } else {
                    drainWriteQueue()
                }
            }
        }
    }

    fun sendHandshakeAndSync() {
        sendNormal(CyProtocol.packAuthBind())
        sendNormal(CyProtocol.packDeviceTypeAndroid())
        sendNormal(CyProtocol.packDateTimeNow())
        sendNormal(CyProtocol.packGetBattery())
        sendNormal(CyProtocol.packGetFunction())
        sendNormal(CyProtocol.packGetBrightScreen())
        sendNormal(CyProtocol.packGetTimingHrSwitch())
        (0..4).forEach { sendNormal(CyProtocol.packGetClock(it)) }
        sendNormal(CyProtocol.packGetAllDials())
        syncHealthDays(days = 2)
        autoSyncSavedWeatherIfAny()
    }

    fun syncHealthDays(days: Int = 7) {
        if (!_isConnected.value) return
        gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        sendNormal(CyProtocol.packCommand(98)) // START_SYNC_DATA
        healthQueue.clear()
        mainHandler.removeCallbacks(healthTimeoutRunnable)
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val todayStr = fmt.format(Date())
        healthQueue.add(HealthStep(CyProtocol.packGetMeasureHistory(1), CyProtocol.CMD_MEASURE_HISTORY, todayStr, "Manual HR"))
        healthQueue.add(HealthStep(CyProtocol.packGetMeasureHistory(2), CyProtocol.CMD_MEASURE_HISTORY, todayStr, "Manual BP"))
        healthQueue.add(HealthStep(CyProtocol.packGetMeasureHistory(3), CyProtocol.CMD_MEASURE_HISTORY, todayStr, "Manual SpO2"))
        for (d in 0 until days) {
            val dStr = fmt.format(Date(CyProtocol.midnightSecForDayBefore(d) * 1000L))
            val label = if (d == 0) "Today" else "${d}d ago"
            healthQueue.add(HealthStep(CyProtocol.packGetTotalSport(d), CyProtocol.CMD_TOTAL_SPORT, dStr, "Steps $label"))
            healthQueue.add(HealthStep(CyProtocol.packGetTotalSleep(d), CyProtocol.CMD_TOTAL_SLEEP, dStr, "Sleep $label"))
            healthQueue.add(HealthStep(CyProtocol.packTimingHr(d), CyProtocol.CMD_TIMING_HR, dStr, "24h HR $label"))
            healthQueue.add(HealthStep(CyProtocol.packTimingData(1, d), CyProtocol.CMD_TIMING_DATA, dStr, "SpO2 $label"))
            healthQueue.add(HealthStep(CyProtocol.packTimingData(2, d), CyProtocol.CMD_TIMING_DATA, dStr, "BP $label"))
        }
        advanceHealthQueue()
    }

    private fun advanceHealthQueue() {
        mainHandler.removeCallbacks(healthTimeoutRunnable)
        val next = healthQueue.poll()
        activeHealthStep = next
        if (next == null) {
            sendNormal(CyProtocol.packCommand(99)) // STOP_SYNC_DATA
            gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
            _healthSyncStatus.value = "Watch health sync complete!"
            refreshDbFlows()
            return
        }
        _healthSyncStatus.value = "Syncing ${next.label}..."
        sendNormal(next.cmd)
        mainHandler.postDelayed(healthTimeoutRunnable, 1500L)
    }

    private fun bumpHealthTimeout() {
        mainHandler.removeCallbacks(healthTimeoutRunnable)
        mainHandler.postDelayed(healthTimeoutRunnable, 1500L)
    }

    fun setRaiseToWake(enable: Boolean) {
        _raiseToWake.value = enable
        sendNormal(CyProtocol.packSetBrightScreen(enable))
    }

    fun setTimingHrSwitch(enable: Boolean) {
        _timingHrEnabled.value = enable
        sendNormal(CyProtocol.packSetTimingHrSwitch(enable))
    }

    fun disableWatchDnd() {
        sendNormal(CyProtocol.packDisableDnd())
    }

    fun saveAlarm(alarm: CyProtocol.AlarmItem) {
        val updated = _alarms.value.toMutableList()
        if (alarm.slot in updated.indices) updated[alarm.slot] = alarm
        _alarms.value = updated
        sendNormal(CyProtocol.packSetClock(alarm))
    }

    fun pushNotification(msgType: Int, message: String) {
        if (!_isConnected.value || isPushingDial) return
        val pkts = CyProtocol.packNotificationPackets(msgType, message)
        pkts.forEachIndexed { idx, pkt ->
            mainHandler.postDelayed({ sendNormal(pkt) }, idx * 20L)
        }
    }

    private fun autoSyncSavedWeatherIfAny() {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lat = prefs.getFloat("lat", Float.NaN)
        val lon = prefs.getFloat("lon", Float.NaN)
        if (lat.isNaN() || lon.isNaN()) return
        ioScope.launch {
            try {
                val res = WeatherService.fetchForecast(lat.toDouble(), lon.toDouble())
                prefs.edit().putString("last_weather_badge", "${res.currentTempC}°C").apply()
                syncWeatherDays(res.days)
            } catch (e: Exception) {
                log("Auto weather sync skipped: ${e.message}")
            }
        }
    }

    fun syncWeatherDays(days: List<CyProtocol.WeatherDay>) {
        if (!_isConnected.value) return
        sendNormal(CyProtocol.packDateTimeNow())
        sendNormal(CyProtocol.packWeatherSwitch(enable = true, unitC = true))
        days.take(5).forEachIndexed { idx, day ->
            mainHandler.postDelayed({ sendNormal(CyProtocol.packWeatherData(day)) }, (idx + 1) * 40L)
        }
        log("Queued Weather Switch + ${minOf(days.size, 5)} weather days")
    }


    fun startActionsOta(aotaBytes: ByteArray) {
        val g = gatt ?: return
        if (!_isConnected.value || isPushingDial || isOtaActive) return
        if (g.getService(CyProtocol.SERVICE_OTA)?.getCharacteristic(CyProtocol.CHAR_OTA_WRITE) == null) {
            _pushStatus.value = "Watch OTA BLE service (e49a25f8) not found!"
            return
        }
        if (aotaBytes.size < 0x800 || aotaBytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) != "AOTA") {
            _pushStatus.value = "Invalid firmware: select ota_patched_V1.03.11.bin (AOTA)"
            return
        }
        g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        isOtaActive = true
        otaBytes = aotaBytes
        otaUnitSize = 256
        otaBytesSent = 0L
        otaRxBuf.reset()
        _pushProgress.value = 0f
        _pushStatus.value = "Waking Watch OTA service (CMD 19)..."
        log("Actions OTA start: ${aotaBytes.size} bytes -> sending CMD 19")
        sendNormal(CyProtocol.packCommand(19))
        mainHandler.postDelayed({
            if (isOtaActive) {
                _pushStatus.value = "Requesting Watch OTA upgrade..."
                enqueueWrite(CyProtocol.SERVICE_OTA, CyProtocol.CHAR_OTA_WRITE, CyProtocol.buildOtaRequestUpgrade())
            }
        }, 450L)
    }

    private fun parseTlvs(buf: ByteArray, start: Int, end: Int): Map<Int, ByteArray> {
        val map = LinkedHashMap<Int, ByteArray>()
        var i = start
        while (i + 3 <= end) {
            val t = buf[i].toInt() and 0xFF
            val l = (buf[i + 1].toInt() and 0xFF) or ((buf[i + 2].toInt() and 0xFF) shl 8)
            i += 3
            if (i + l > end) break
            map[t] = buf.copyOfRange(i, i + l)
            i += l
        }
        return map
    }

    private fun handleOtaNotify(value: ByteArray) {
        if (!isOtaActive) return
        otaRxBuf.write(value)
        while (true) {
            val buf = otaRxBuf.toByteArray()
            if (buf.size < 5) break
            if ((buf[0].toInt() and 0xFF) != 0x09) {
                log("OTA bad svc_id: ${CyProtocol.bytesToHex(buf)}")
                otaRxBuf.reset()
                break
            }
            val cmdId = buf[1].toInt() and 0xFF
            val paramLen = (buf[3].toInt() and 0xFF) or ((buf[4].toInt() and 0xFF) shl 8)
            val totalLen = 5 + paramLen
            if (buf.size < totalLen) break
            val tlvs = parseTlvs(buf, 5, totalLen)
            val rem = if (buf.size > totalLen) buf.copyOfRange(totalLen, buf.size) else byteArrayOf()
            otaRxBuf.reset()
            if (rem.isNotEmpty()) otaRxBuf.write(rem)

            when (cmdId) {
                0x01 -> {
                    val err = tlvs[0x7F]?.let { if (it.size >= 4) u32LE(it, 0) else 0L } ?: 0L
                    log("OTA CMD 0x01 reply: err=$err (0x${err.toString(16)})")
                    if (err == 100000L || err == 0L) {
                        _pushStatus.value = "OTA accepted -> negotiating MTU..."
                        enqueueWrite(CyProtocol.SERVICE_OTA, CyProtocol.CHAR_OTA_WRITE, CyProtocol.buildOtaNegotiation())
                    } else {
                        _pushStatus.value = "Watch rejected OTA request (err=$err)"
                        _pushProgress.value = null
                        resetDialPushState()
                    }
                }
                0x02 -> {
                    otaUnitSize = tlvs[0x03]?.let { if (it.size >= 2) u16LE(it, 0) else 256 } ?: 256
                    log("OTA CMD 0x02 reply: unitSize=$otaUnitSize")
                    _pushStatus.value = "OTA negotiated (unit=$otaUnitSize) -> starting stream..."
                    enqueueWrite(CyProtocol.SERVICE_OTA, CyProtocol.CHAR_OTA_WRITE, CyProtocol.buildOtaNegotiationResult(true))
                }
                0x03 -> {
                    val off = tlvs[0x01]?.let { if (it.size >= 4) u32LE(it, 0).toInt() else 0 } ?: 0
                    val len = tlvs[0x02]?.let { if (it.size >= 4) u32LE(it, 0).toInt() else 0 } ?: 0
                    log("OTA watch requests offset=0x${off.toString(16)} len=$len")
                    if (off < 0 || off + len > otaBytes.size) {
                        _pushStatus.value = "Watch requested out-of-range OTA offset!"
                        resetDialPushState()
                        return
                    }
                    val maxPayload = minOf(otaUnitSize - 5, negotiatedMtu - 13).coerceIn(20, 230)
                    var pos = off
                    val end = off + len
                    var psn = 0
                    while (pos < end) {
                        val n = minOf(maxPayload, end - pos)
                        val chunk = otaBytes.copyOfRange(pos, pos + n)
                        enqueueWrite(CyProtocol.SERVICE_OTA, CyProtocol.CHAR_OTA_WRITE, CyProtocol.buildOtaDataPacketWithCrc(psn, chunk))
                        psn = (psn + 1) and 0xFF
                        pos += n
                    }
                    otaBytesSent += len
                    val frac = (otaBytesSent.toFloat() / otaBytes.size.coerceAtLeast(1)).coerceIn(0f, 0.99f)
                    _pushProgress.value = frac
                    _pushStatus.value = "Flashing OTA: ${(frac * 100).toInt()}% (offset 0x${off.toString(16)})"
                }
                0x06 -> {
                    val valid = tlvs[0x01]?.firstOrNull()?.toInt() ?: 0
                    log("OTA CMD 0x06 report valid=$valid")
                    if (valid == 1) {
                        _pushProgress.value = 1f
                        _pushStatus.value = "OTA verified! Watch is rebooting to install..."
                    } else {
                        _pushProgress.value = null
                        _pushStatus.value = "Watch rejected OTA image (valid=$valid / board or CRC mismatch)"
                    }
                    resetDialPushState()
                }
                else -> log("OTA unknown cmd 0x${cmdId.toString(16)} len=$paramLen")
            }
        }
    }

    fun pushWatchFaceFiles(
        files: List<Pair<String, ByteArray>>,
        customDialPacket: ByteArray? = null,
        refreshDials: Boolean = false
    ) {
        if (!_isConnected.value || isPushingDial) return
        gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        pendingPushFiles.clear()
        pendingPushFiles.addAll(files)
        pushFileIndex = 0
        postCustomDialPacket = customDialPacket
        refreshDialsAfterPush = refreshDials
        isPushingDial = true
        _pushProgress.value = 0f
        mainHandler.postDelayed({ startCurrentFilePush() }, 120L)
    }

    private fun startCurrentFilePush() {
        if (pushFileIndex >= pendingPushFiles.size) {
            val applyPkt = postCustomDialPacket
            val shouldRefresh = refreshDialsAfterPush
            resetDialPushState()
            _pushProgress.value = 1f
            _pushStatus.value = "Watch face upload complete!"
            log("All watch face files uploaded!")
            if (applyPkt != null) mainHandler.postDelayed({ sendNormal(applyPkt) }, 250L)
            if (shouldRefresh) mainHandler.postDelayed({ sendNormal(CyProtocol.packGetAllDials()) }, 450L)
            return
        }
        val (name, bytes) = pendingPushFiles[pushFileIndex]
        currentChunks = CyProtocol.buildDialChunks(bytes, negotiatedMtu - 3)
        chunkIndex = 0
        waitingForInitAck = true
        waitingForVerify = false
        _pushStatus.value = "Initializing $name (${bytes.size / 1024} KB)..."
        log("Dial init: $name (${bytes.size} bytes, ${currentChunks.size} slices)")
        val isFirmware = name.equals("TEMP.bin", ignoreCase = true) || name.equals("sdfs_k.bin", ignoreCase = true)
        sendFileWrite(CyProtocol.buildDialInitPacket(name, bytes, fileType = if (isFirmware) 2 else 1))
    }

    private fun sendNextDialChunk() {
        if (!isPushingDial || waitingForInitAck || waitingForVerify) return
        if (chunkIndex >= currentChunks.size) {
            waitingForVerify = true
            _pushStatus.value = "Verifying file ${pushFileIndex + 1}/${pendingPushFiles.size}..."
            sendFileWrite(CyProtocol.dialFinishPacket())
            return
        }
        val slice = currentChunks[chunkIndex]
        chunkIndex++
        val total = currentChunks.size.coerceAtLeast(1)
        val fileFrac = chunkIndex.toFloat() / total
        _pushProgress.value = (pushFileIndex + fileFrac) / pendingPushFiles.size.coerceAtLeast(1)
        _pushStatus.value = "Uploading ${pendingPushFiles[pushFileIndex].first}: ${(fileFrac * 100).toInt()}%"
        sendFileWrite(slice)
    }

    private fun u24BE(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 16) or ((b[off + 1].toInt() and 0xFF) shl 8) or (b[off + 2].toInt() and 0xFF)

    private fun u32LE(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFF) or
            ((b[off + 1].toLong() and 0xFF) shl 8) or
            ((b[off + 2].toLong() and 0xFF) shl 16) or
            ((b[off + 3].toLong() and 0xFF) shl 24)

    private fun u16LE(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun u16BE(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun handleMeasureHistory(pkt: ByteArray) {
        if (pkt.size < 3) return
        val type = pkt[1].toInt() and 0xFF
        val count = pkt[2].toInt() and 0xFF
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        var off = 3
        for (i in 0 until count) {
            if (off + 6 > pkt.size) break
            val tsSec = u32LE(pkt, off)
            if (tsSec > 0L) {
                val dateStr = fmt.format(Date(tsSec * 1000L))
                when (type) {
                    1 -> {
                        val hr = u16LE(pkt, off + 4)
                        if (hr in 30..220) db.saveHrSamples(dateStr, listOf(HealthDb.HrPoint(tsSec, hr)))
                    }
                    2 -> {
                        val sys = pkt[off + 4].toInt() and 0xFF
                        val dia = pkt[off + 5].toInt() and 0xFF
                        if (sys in 50..250 && dia in 30..180) db.saveBpSamples(dateStr, listOf(HealthDb.BpPoint(tsSec, sys, dia)))
                    }
                    3 -> {
                        val o2 = u16LE(pkt, off + 4)
                        if (o2 in 50..100) db.saveSpo2Samples(dateStr, listOf(HealthDb.Spo2Point(tsSec, o2)))
                    }
                }
            }
            off += 6
        }
        log("0x22 history type=$type count=$count")
        refreshDbFlows()
        if (activeHealthStep?.expectedOpcode == CyProtocol.CMD_MEASURE_HISTORY) advanceHealthQueue()
    }

    private fun handleTimingHr(pkt: ByteArray) {
        if (pkt.size < 3) return
        val sub = pkt[1].toInt() and 0xFF
        if (sub == 255) {
            if (activeHealthStep?.expectedOpcode == CyProtocol.CMD_TIMING_HR) advanceHealthQueue()
            return
        }
        if (pkt.size < 15) return
        if (activeHealthStep?.expectedOpcode == CyProtocol.CMD_TIMING_HR) bumpHealthTimeout()
        if (sub == 0) {
            hrTotalPackets = pkt[2].toInt() and 0xFF
            hrPackets.clear()
        }
        hrPackets.add(pkt)
        if (hrTotalPackets >= 3 && hrPackets.size >= hrTotalPackets) {
            val dataPkts = hrPackets.drop(1)
            hrPackets.clear()
            if (dataPkts.size >= 2) {
                val p0 = dataPkts[0]
                val tsMs = u32LE(p0, 2) * 1000L
                val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                val dateStr = if (tsMs > 0L) fmt.format(Date(tsMs)) else (activeHealthStep?.expectedDate ?: fmt.format(Date()))
                val midnightSec = (fmt.parse(dateStr)?.time ?: tsMs) / 1000L
                val pts = mutableListOf<HealthDb.HrPoint>()
                var slot = 0
                for (idx in 6..14) {
                    val v = p0[idx].toInt() and 0xFF
                    if (v > 0) pts.add(HealthDb.HrPoint(midnightSec + slot * 300L, v))
                    slot++
                }
                for (k in 1 until dataPkts.size - 1) {
                    val b = dataPkts[k]
                    for (idx in 2..14) {
                        val v = b[idx].toInt() and 0xFF
                        if (v > 0) pts.add(HealthDb.HrPoint(midnightSec + slot * 300L, v))
                        slot++
                    }
                }
                val last = dataPkts.last()
                for (idx in 2..7) {
                    val v = last[idx].toInt() and 0xFF
                    if (v > 0) pts.add(HealthDb.HrPoint(midnightSec + slot * 300L, v))
                    slot++
                }
                db.saveHrSamples(dateStr, pts)
                log("0x15 saved ${pts.size} HR pts for $dateStr")
                refreshDbFlows()
            }
            if (activeHealthStep?.expectedOpcode == CyProtocol.CMD_TIMING_HR) advanceHealthQueue()
        }
    }

    private fun handleTimingData(pkt: ByteArray) {
        if (pkt.size < 4) return
        val type = pkt[1].toInt() and 0xFF
        val sub = pkt[2].toInt() and 0xFF
        if (sub == 255) {
            log("0x1B type=$type empty")
            if (activeHealthStep?.expectedOpcode == CyProtocol.CMD_TIMING_DATA) advanceHealthQueue()
            return
        }
        if (activeHealthStep?.expectedOpcode == CyProtocol.CMD_TIMING_DATA) bumpHealthTimeout()
        if (sub == 0) {
            timingTotalPackets = pkt[3].toInt() and 0xFF
            timingPackets.clear()
            log("0x1B type=$type header total=$timingTotalPackets (len=${pkt.size})")
        }
        timingPackets.add(pkt)
        if (timingTotalPackets >= 3 && timingPackets.size >= timingTotalPackets) {
            val dataPkts = timingPackets.drop(1)
            timingPackets.clear()
            if ((type == 1 || type == 2) && dataPkts.size >= 2) {
                val p0 = dataPkts[0]
                val tsMs = if (p0.size >= 7) u32LE(p0, 3) * 1000L else 0L
                val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                val dateStr = if (tsMs > 0L) fmt.format(Date(tsMs)) else (activeHealthStep?.expectedDate ?: fmt.format(Date()))
                val midnightSec = (fmt.parse(dateStr)?.time ?: tsMs) / 1000L
                val spo2List = mutableListOf<HealthDb.Spo2Point>()
                val bpList = mutableListOf<HealthDb.BpPoint>()
                var slot = 0

                fun addAt(b: ByteArray, off: Int) {
                    if (off + 1 >= b.size) return
                    if (type == 1) {
                        val v = u16LE(b, off)
                        if (v in 50..100) spo2List.add(HealthDb.Spo2Point(midnightSec + slot * 300L, v))
                    } else {
                        val s = b[off].toInt() and 0xFF
                        val d = b[off + 1].toInt() and 0xFF
                        if (s in 50..250 && d in 30..180) bpList.add(HealthDb.BpPoint(midnightSec + slot * 300L, s, d))
                    }
                    slot++
                }

                for (i6 in 0 until 12 step 2) addAt(p0, 7 + i6)
                for (k in 1 until dataPkts.size - 1) {
                    val b = dataPkts[k]
                    for (i5 in 3 until 19 step 2) addAt(b, i5)
                }
                val last = dataPkts.last()
                for (i11 in 3 until 7 step 2) addAt(last, i11)

                if (type == 1) {
                    db.saveSpo2Samples(dateStr, spo2List)
                    log("0x1B saved ${spo2List.size} SpO2 pts for $dateStr")
                } else {
                    db.saveBpSamples(dateStr, bpList)
                    log("0x1B saved ${bpList.size} BP pts for $dateStr")
                }
                refreshDbFlows()
            }
            if (activeHealthStep?.expectedOpcode == CyProtocol.CMD_TIMING_DATA) advanceHealthQueue()
        }
    }

    private fun handleNotify(uuid: UUID, value: ByteArray) {
        val hex = CyProtocol.bytesToHex(value)
        if (uuid == CyProtocol.CHAR_NORMAL_NOTIFY && value.isNotEmpty()) {
            val cmd = value[0].toInt() and 0xFF
            if (cmd != CyProtocol.CMD_GET_ALL_DIAL && cmd != CyProtocol.CMD_TIMING_HR && cmd != CyProtocol.CMD_TIMING_DATA) {
                log("RX <- $hex")
            }
            when (cmd) {
                CyProtocol.CMD_BATTERY -> if (value.size >= 2) _battery.value = value[1].toInt() and 0xFF
                CyProtocol.CMD_BRIGHT_SCREEN -> if (value.size >= 3 && (value[1].toInt() and 0xFF) == 1) {
                    _raiseToWake.value = (value[2].toInt() and 0xFF) == 1
                }
                CyProtocol.CMD_TIMING_HR_SWITCH -> if (value.size >= 3 && (value[1].toInt() and 0xFF) == 1) {
                    _timingHrEnabled.value = (value[2].toInt() and 0xFF) == 1
                }
                CyProtocol.CMD_TOTAL_SPORT -> if (value.size >= 14) {
                    val sub = value[1].toInt() and 0xFF
                    if (sub == 0) {
                        sportPkt0 = value.copyOf()
                        val yy = CyProtocol.fromBcd(value[3]); val mm = CyProtocol.fromBcd(value[4]); val dd = CyProtocol.fromBcd(value[5])
                        sportCurrentDate = "%04d-%02d-%02d".format(yy + 2000, mm, dd)
                    } else if (sub == 1) {
                        val p0 = sportPkt0
                        val dist = if (p0 != null && p0.size >= 9) u24BE(p0, 6) else 0
                        val steps = u24BE(value, 8); val calRaw = u24BE(value, 11)
                        if (sportCurrentDate.isNotEmpty()) {
                            db.saveSport(sportCurrentDate, steps, dist, calRaw)
                            refreshDbFlows()
                        }
                        sportPkt0 = null
                        if (activeHealthStep?.expectedOpcode == CyProtocol.CMD_TOTAL_SPORT) advanceHealthQueue()
                    } else if (sub == 255 && activeHealthStep?.expectedOpcode == CyProtocol.CMD_TOTAL_SPORT) {
                        advanceHealthQueue()
                    }
                }
                CyProtocol.CMD_TOTAL_SLEEP -> if (value.size >= 14) {
                    val yy = CyProtocol.fromBcd(value[1]); val mm = CyProtocol.fromBcd(value[2]); val dd = CyProtocol.fromBcd(value[3])
                    if (yy > 0 && mm in 1..12 && dd in 1..31) {
                        val dateStr = "%04d-%02d-%02d".format(yy + 2000, mm, dd)
                        val sH = CyProtocol.fromBcd(value[4]); val sM = CyProtocol.fromBcd(value[5])
                        val eH = CyProtocol.fromBcd(value[6]); val eM = CyProtocol.fromBcd(value[7])
                        val deep = u16BE(value, 8); val light = u16BE(value, 10); val awake = u16BE(value, 12)
                        db.saveSleep(dateStr, deep, light, awake, "%02d:%02d".format(sH, sM), "%02d:%02d".format(eH, eM))
                        refreshDbFlows()
                    }
                    if (activeHealthStep?.expectedOpcode == CyProtocol.CMD_TOTAL_SLEEP) advanceHealthQueue()
                }
                CyProtocol.CMD_TIMING_HR -> handleTimingHr(value)
                CyProtocol.CMD_TIMING_DATA -> handleTimingData(value)
                CyProtocol.CMD_MEASURE_HISTORY -> handleMeasureHistory(value)
                CyProtocol.CMD_CLOCK_GET -> if (value.size >= 12) {
                    val slot = value[1].toInt() and 0xFF
                    if (slot in 0..4) {
                        val item = CyProtocol.AlarmItem(
                            slot = slot, enabled = (value[2].toInt() and 0xFF) >= 1,
                            hour = CyProtocol.fromBcd(value[3]), minute = CyProtocol.fromBcd(value[4]),
                            days = BooleanArray(7) { i -> (value[5 + i].toInt() and 0xFF) == 1 }
                        )
                        val list = _alarms.value.toMutableList(); list[slot] = item; _alarms.value = list
                    }
                }
                CyProtocol.CMD_FIND_PHONE -> {
                    log("Watch triggered Find Phone!")
                    try {
                        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                        RingtoneManager.getRingtone(context, uri)?.play()
                    } catch (_: Exception) {}
                }
                CyProtocol.CMD_DEVICE_FUNCTION -> if (value.size >= 5) {
                    val resCode = value[4].toInt() and 0xFF
                    val resPx = when (resCode) {
                        10 -> "320×385"; 11 -> "410×502"; 12 -> "390×390"
                        13 -> "466×466"; 14 -> "400×400"; else -> "454×454"
                    }
                    _detectedResolution.value = if (resCode == 13) 466 else 454
                    val customSupported = ((value[3].toInt() and 0xFF) and 1) == 1
                    _watchSpecs.value = "Screen: $resPx (code $resCode) | Custom Dial: ${if (customSupported) "Yes" else "No"}"
                }
                CyProtocol.CMD_GET_ALL_DIAL -> if (value.size >= 19) {
                    val totalPkts = value[1].toInt() and 0xFF
                    val curPkt = value[2].toInt() and 0xFF
                    val dialCount = (value[3].toInt() and 0xFF) + 1
                    if (curPkt == 1) dialHexBuffer.clear()
                    dialHexBuffer.append(CyProtocol.bytesToHex(value.copyOfRange(4, 19)))
                    if (curPkt == totalPkts) {
                        val full = dialHexBuffer.toString()
                        val ids = mutableListOf<String>()
                        val maxSlots = minOf(full.length / 8, dialCount)
                        for (i in 0 until maxSlots) {
                            val sub = full.substring(i * 8, i * 8 + 8)
                            ids.add(CyProtocol.bytesToHex(CyProtocol.hexToBytes(sub).reversedArray()))
                        }
                        if (ids.isNotEmpty()) {
                            _currentDial.value = ids[0]; _dialList.value = ids.drop(1)
                            log("Dials loaded: current=${ids[0]}, total=${ids.size - 1}")
                        }
                    }
                }
            }
        } else if (uuid == CyProtocol.CHAR_OTA_NOTIFY) {
            handleOtaNotify(value)
        } else if (uuid == CyProtocol.CHAR_FILE_NOTIFY) {
            log("RX <- $hex")
            if (isPushingDial && value.size >= 2 && (value[0].toInt() and 0xFF) == 0xBC) {
                val ops = value[1].toInt() and 0xFF
                val err = if (value.size > 6) value[6].toInt() and 0xFF else 0
                when (ops) {
                    49 -> if (waitingForInitAck) {
                        waitingForInitAck = false
                        if (err == 0) { log("Watch accepted init -> streaming chunks..."); sendNextDialChunk() }
                        else { resetDialPushState(); _pushStatus.value = "Rejected by watch (err=$err)"; _pushProgress.value = null }
                    }
                    50 -> if (err != 0) { resetDialPushState(); _pushStatus.value = "Chunk error ($err)"; _pushProgress.value = null }
                    51 -> if (waitingForVerify) {
                        waitingForVerify = false
                        if (err == 0) { log("File ${pushFileIndex + 1} verified!"); pushFileIndex++; mainHandler.postDelayed({ startCurrentFilePush() }, 150L) }
                        else { resetDialPushState(); _pushStatus.value = "Verify error ($err)"; _pushProgress.value = null }
                    }
                }
            }
        }
    }
}
