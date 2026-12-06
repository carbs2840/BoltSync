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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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

    private data class WriteOp(val service: UUID, val charUuid: UUID, val data: ByteArray)

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager.adapter
    private val mainHandler = Handler(Looper.getMainLooper())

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

    private val _battery = MutableStateFlow<Int?>(null)
    val battery: StateFlow<Int?> = _battery

    private val _firmware = MutableStateFlow<String>("")
    val firmware: StateFlow<String> = _firmware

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
    private var postPushCustomConfig = false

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

    fun log(msg: String) {
        mainHandler.post {
            val next = (_logs.value + msg).takeLast(120)
            _logs.value = next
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
        isPushingDial = false
        writeQueue.clear()
        isWriting = false
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        _isConnected.value = false
        _connState.value = "Disconnected"
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                _connState.value = "Discovering services..."
                log("Connected (status=$status), discovering services...")
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                _isConnected.value = false
                _connState.value = "Disconnected ($status)"
                isPushingDial = false
                writeQueue.clear()
                isWriting = false
                log("Disconnected (status=$status)")
                g.close()
                if (gatt == g) gatt = null
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                log("Service discovery failed: $status")
                return
            }
            log("Services discovered! Requesting MTU 512...")
            g.requestMtu(512)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            negotiatedMtu = mtu
            log("MTU = $mtu (status=$status)")
            enableNotify(g, CyProtocol.SERVICE_NORMAL, CyProtocol.CHAR_NORMAL_NOTIFY)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            val charUuid = descriptor.characteristic.uuid
            if (charUuid == CyProtocol.CHAR_NORMAL_NOTIFY) {
                log("Normal notify enabled")
                enableNotify(g, CyProtocol.SERVICE_FILE, CyProtocol.CHAR_FILE_NOTIFY)
            } else if (charUuid == CyProtocol.CHAR_FILE_NOTIFY) {
                log("File notify enabled -> Ready!")
                _isConnected.value = true
                _connState.value = "Connected (${savedName()})"
                readFirmware(g)
                sendHandshakeAndSync()
            }
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            handleCharRead(characteristic.uuid, value)
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            handleCharRead(characteristic.uuid, characteristic.value ?: byteArrayOf())
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            isWriting = false
            if (isPushingDial && characteristic.uuid == CyProtocol.CHAR_FILE_WRITE && writeQueue.isEmpty()) {
                sendNextDialChunk()
            } else {
                drainWriteQueue()
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleNotify(characteristic.uuid, value)
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            handleNotify(characteristic.uuid, characteristic.value ?: byteArrayOf())
        }
    }

    private fun handleCharRead(uuid: UUID, value: ByteArray) {
        if (uuid == CyProtocol.CHAR_FIRMWARE_REV) {
            val fw = value.toString(Charsets.UTF_8).trim()
            _firmware.value = fw
            log("Firmware: $fw")
        }
    }

    private fun readFirmware(g: BluetoothGatt) {
        val ch = g.getService(CyProtocol.SERVICE_DEVICE_INFO)?.getCharacteristic(CyProtocol.CHAR_FIRMWARE_REV)
        if (ch != null) g.readCharacteristic(ch)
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
        val op = writeQueue.poll() ?: return
        val ch = g.getService(op.service)?.getCharacteristic(op.charUuid) ?: run {
            log("Missing char ${op.charUuid}")
            drainWriteQueue()
            return
        }
        isWriting = true
        if (!isPushingDial || op.data.size <= 32) {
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
        if (!ok) {
            isWriting = false
            log("Write failed for ${op.charUuid}")
        }
    }

    fun sendHandshakeAndSync() {
        sendNormal(CyProtocol.packAuthBind())
        sendNormal(CyProtocol.packDeviceTypeAndroid())
        sendNormal(CyProtocol.packDateTimeNow())
        sendNormal(CyProtocol.packGetBattery())
        sendNormal(CyProtocol.packGetFunction())
        sendNormal(CyProtocol.packGetAllDials())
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

    fun pushWatchFaceFiles(files: List<Pair<String, ByteArray>>, applyCustomDialAfter: Boolean = false) {
        if (!_isConnected.value) {
            log("Not connected; cannot push watch face")
            return
        }
        if (isPushingDial) return
        pendingPushFiles.clear()
        pendingPushFiles.addAll(files)
        pushFileIndex = 0
        postPushCustomConfig = applyCustomDialAfter
        isPushingDial = true
        _pushProgress.value = 0f
        startCurrentFilePush()
    }

    private fun startCurrentFilePush() {
        if (pushFileIndex >= pendingPushFiles.size) {
            isPushingDial = false
            _pushProgress.value = 1f
            _pushStatus.value = "Watch face upload complete!"
            log("All watch face files uploaded!")
            if (postPushCustomConfig) {
                sendNormal(CyProtocol.packCustomDialConfig(changeBg = true, useDefaultBg = false))
            }
            return
        }
        val (name, bytes) = pendingPushFiles[pushFileIndex]
        currentChunks = CyProtocol.buildDialChunks(bytes, negotiatedMtu - 3)
        chunkIndex = 0
        _pushStatus.value = "Initializing $name (${bytes.size / 1024} KB)..."
        log("Dial init: $name (${bytes.size} bytes, ${currentChunks.size} slices)")
        sendFileWrite(CyProtocol.buildDialInitPacket(name, bytes))
    }

    private fun sendNextDialChunk() {
        if (!isPushingDial) return
        if (chunkIndex >= currentChunks.size) {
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
        log("RX <- $hex")
        if (value.isEmpty()) return

        if (uuid == CyProtocol.CHAR_NORMAL_NOTIFY) {
            when (value[0].toInt() and 0xFF) {
                CyProtocol.CMD_BATTERY -> if (value.size >= 2) {
                    _battery.value = value[1].toInt() and 0xFF
                }
            }
        } else if (uuid == CyProtocol.CHAR_FILE_NOTIFY && isPushingDial) {
            if (value.size >= 2 && (value[0].toInt() and 0xFF) == 0xBC) {
                val ops = value[1].toInt() and 0xFF
                val err = if (value.size > 6) value[6].toInt() and 0xFF else 0
                when (ops) {
                    49 -> {
                        if (err == 0) {
                            log("Watch accepted init -> streaming chunks...")
                            sendNextDialChunk()
                        } else {
                            isPushingDial = false
                            _pushStatus.value = "Rejected by watch (err=$err)"
                            _pushProgress.value = null
                        }
                    }
                    50 -> {
                        if (err != 0) {
                            isPushingDial = false
                            _pushStatus.value = "Chunk error ($err)"
                            _pushProgress.value = null
                        }
                    }
                    51 -> {
                        if (err == 0) {
                            log("File ${pushFileIndex + 1} verified!")
                            pushFileIndex++
                            startCurrentFilePush()
                        } else {
                            isPushingDial = false
                            _pushStatus.value = "Verify error ($err)"
                            _pushProgress.value = null
                        }
                    }
                }
            }
        }
    }
}
