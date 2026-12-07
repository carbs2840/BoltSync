package com.boltsync.app.ble

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.boltsync.app.weather.WeatherService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.LinkedList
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

    private data class WriteOp(val service: UUID, val charUuid: UUID, val data: ByteArray, var retries: Int = 0)

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager.adapter
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(Dispatchers.IO)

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

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs

    private val _pushProgress = MutableStateFlow<Float?>(null)
    val pushProgress: StateFlow<Float?> = _pushProgress

    private val _pushStatus = MutableStateFlow("")
    val pushStatus: StateFlow<String> = _pushStatus

    private val pendingPushFiles = mutableListOf<Pair<String, ByteArray>>()
    private var pushFileIndex = 0
    private var currentChunks: List<ByteArray> = emptyList()
    private var chunkIndex = 0
    private var isPushingDial = false
    private var waitingForInitAck = false
    private var waitingForVerify = false
    private var postCustomDialPacket: ByteArray? = null

    private val dialHexBuffer = StringBuilder()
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
        } catch (_: Exception) {
        }
    }

    fun log(msg: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            _logs.value = (_logs.value + msg).takeLast(150)
        } else {
            mainHandler.post { _logs.value = (_logs.value + msg).takeLast(150) }
        }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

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
        val scanner = adapter?.bluetoothLeScanner ?: run {
            log("BLE scanner unavailable")
            return
        }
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
        writeQueue.clear()
        isWriting = false
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        _isConnected.value = false
        _connState.value = "Disconnected"
    }

    private fun resetDialPushState() {
        isPushingDial = false
        waitingForInitAck = false
        waitingForVerify = false
        postCustomDialPacket = null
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
                    resetDialPushState()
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
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    log("Service discovery failed: $status")
                    return@post
                }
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
                    log("File notify enabled -> Reading device info...")
                    _isConnected.value = true
                    _connState.value = "Connected (${savedName()})"
                    readDeviceInfoChain(g, handshakeAfter = true)
                }
            }
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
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
                    mainHandler.postDelayed({ sendNextDialChunk() }, 15L)
                } else {
                    drainWriteQueue()
                }
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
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
            writeQueue.poll()
            log("Missing char ${op.charUuid}")
            drainWriteQueue()
            return
        }
        isWriting = true
        if (op.retries == 0 && (!isPushingDial || op.data.size <= 32)) {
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
            if (op.retries < 5) {
                op.retries++
                mainHandler.postDelayed({ drainWriteQueue() }, 35L)
            } else {
                writeQueue.poll()
                log("Write failed after retries for ${op.charUuid}")
                drainWriteQueue()
            }
        }
    }

    fun sendHandshakeAndSync() {
        sendNormal(CyProtocol.packAuthBind())
        sendNormal(CyProtocol.packDeviceTypeAndroid())
        sendNormal(CyProtocol.packDateTimeNow())
        sendNormal(CyProtocol.packGetBattery())
        sendNormal(CyProtocol.packGetFunction())
        sendNormal(CyProtocol.packGetAllDials())
        autoSyncSavedWeatherIfAny()
    }

    private fun autoSyncSavedWeatherIfAny() {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lat = prefs.getFloat("lat", Float.NaN)
        val lon = prefs.getFloat("lon", Float.NaN)
        if (lat.isNaN() || lon.isNaN()) return
        ioScope.launch {
            try {
                val res = WeatherService.fetchForecast(lat.toDouble(), lon.toDouble())
                syncWeatherDays(res.days)
            } catch (e: Exception) {
                log("Auto weather sync skipped: ${e.message}")
            }
        }
    }

    fun syncWeatherDays(days: List<CyProtocol.WeatherDay>) {
        if (!_isConnected.value) {
            log("Not connected; cannot sync weather")
            return
        }
        sendNormal(CyProtocol.packDateTimeNow())
        sendNormal(CyProtocol.packWeatherSwitch(enable = true, unitC = true))
        days.take(5).forEachIndexed { idx, day ->
            mainHandler.postDelayed({
                sendNormal(CyProtocol.packWeatherData(day))
            }, (idx + 1) * 40L)
        }
        log("Queued Weather Switch + ${minOf(days.size, 5)} weather days")
    }

    fun pushWatchFaceFiles(
        files: List<Pair<String, ByteArray>>,
        customDialPacket: ByteArray? = null
    ) {
        if (!_isConnected.value) {
            log("Not connected; cannot push watch face")
            return
        }
        if (isPushingDial) return
        gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        pendingPushFiles.clear()
        pendingPushFiles.addAll(files)
        pushFileIndex = 0
        postCustomDialPacket = customDialPacket
        isPushingDial = true
        _pushProgress.value = 0f
        mainHandler.postDelayed({ startCurrentFilePush() }, 120L)
    }

    private fun startCurrentFilePush() {
        if (pushFileIndex >= pendingPushFiles.size) {
            val applyPkt = postCustomDialPacket
            resetDialPushState()
            _pushProgress.value = 1f
            _pushStatus.value = "Watch face upload complete!"
            log("All watch face files uploaded!")
            if (applyPkt != null) {
                mainHandler.postDelayed({ sendNormal(applyPkt) }, 250L)
            }
            return
        }
        val (name, bytes) = pendingPushFiles[pushFileIndex]
        currentChunks = CyProtocol.buildDialChunks(bytes, negotiatedMtu - 3)
        chunkIndex = 0
        waitingForInitAck = true
        waitingForVerify = false
        _pushStatus.value = "Initializing $name (${bytes.size / 1024} KB)..."
        log("Dial init: $name (${bytes.size} bytes, ${currentChunks.size} slices)")
        sendFileWrite(CyProtocol.buildDialInitPacket(name, bytes))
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

    private fun handleNotify(uuid: UUID, value: ByteArray) {
        val hex = CyProtocol.bytesToHex(value)
        if (uuid == CyProtocol.CHAR_NORMAL_NOTIFY && value.isNotEmpty()) {
            val cmd = value[0].toInt() and 0xFF
            if (cmd != CyProtocol.CMD_GET_ALL_DIAL) log("RX <- $hex")
            when (cmd) {
                CyProtocol.CMD_BATTERY -> if (value.size >= 2) {
                    _battery.value = value[1].toInt() and 0xFF
                }
                CyProtocol.CMD_DEVICE_FUNCTION -> if (value.size >= 5) {
                    val resCode = value[4].toInt() and 0xFF
                    val resPx = when (resCode) {
                        10 -> "320×385"
                        11 -> "410×502"
                        12 -> "390×390"
                        13 -> "466×466"
                        14 -> "400×400"
                        else -> "454×454"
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
                            _currentDial.value = ids[0]
                            _dialList.value = ids.drop(1)
                            log("Dials loaded: current=${ids[0]}, total=${ids.size - 1}")
                        }
                    }
                }
            }
        } else if (uuid == CyProtocol.CHAR_FILE_NOTIFY) {
            log("RX <- $hex")
            if (isPushingDial && value.size >= 2 && (value[0].toInt() and 0xFF) == 0xBC) {
                val ops = value[1].toInt() and 0xFF
                val err = if (value.size > 6) value[6].toInt() and 0xFF else 0
                when (ops) {
                    49 -> if (waitingForInitAck) {
                        waitingForInitAck = false
                        if (err == 0) {
                            log("Watch accepted init -> streaming chunks...")
                            sendNextDialChunk()
                        } else {
                            resetDialPushState()
                            _pushStatus.value = "Rejected by watch (err=$err)"
                            _pushProgress.value = null
                        }
                    }
                    50 -> if (err != 0) {
                        resetDialPushState()
                        _pushStatus.value = "Chunk error ($err)"
                        _pushProgress.value = null
                    }
                    51 -> if (waitingForVerify) {
                        waitingForVerify = false
                        if (err == 0) {
                            log("File ${pushFileIndex + 1} verified!")
                            pushFileIndex++
                            mainHandler.postDelayed({ startCurrentFilePush() }, 150L)
                        } else {
                            resetDialPushState()
                            _pushStatus.value = "Verify error ($err)"
                            _pushProgress.value = null
                        }
                    }
                }
            }
        }
    }
}
