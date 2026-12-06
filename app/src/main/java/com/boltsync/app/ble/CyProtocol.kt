package com.boltsync.app.ble

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import java.io.ByteArrayOutputStream
import java.util.Calendar
import java.util.UUID

object CyProtocol {
    val SERVICE_DEVICE_INFO: UUID = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")
    val CHAR_FIRMWARE_REV: UUID = UUID.fromString("00002a26-0000-1000-8000-00805f9b34fb")

    val SERVICE_BATTERY: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    val CHAR_BATTERY_LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")

    val SERVICE_NORMAL: UUID = UUID.fromString("6E40FFF0-B5A3-F393-E0A9-E50E24DCCA9E")
    val CHAR_NORMAL_WRITE: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
    val CHAR_NORMAL_NOTIFY: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")

    val SERVICE_FILE: UUID = UUID.fromString("de5bf728-d711-4e47-af26-65e3012a5dc7")
    val CHAR_FILE_WRITE: UUID = UUID.fromString("de5bf72a-d711-4e47-af26-65e3012a5dc7")
    val CHAR_FILE_NOTIFY: UUID = UUID.fromString("de5bf729-d711-4e47-af26-65e3012a5dc7")

    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val CMD_DATE_TIME = 1
    const val CMD_BATTERY = 3
    const val CMD_DEVICE_TYPE = 4
    const val CMD_AUTH_BIND = 16
    const val CMD_WEATHER_SWITCH = 25
    const val CMD_WEATHER_DATA = 26
    const val CMD_FIND_DEVICE = 80
    const val CMD_START_SYNC = 98
    const val CMD_STOP_SYNC = 99
    const val CMD_CUSTOM_DIAL = 102
    const val CMD_GET_ALL_DIAL = 103
    const val CMD_SET_CURRENT_DIAL = 104
    const val CMD_DELETE_PUSH_DIAL = 107
    const val CMD_DEVICE_FUNCTION = 108

    const val OPS_READ = 1
    const val OPS_WRITE = 2

    data class WeatherDay(
        val dayIndex: Int,
        val midnightEpochSec: Long,
        val weatherType: Int,
        val minTempC: Int,
        val maxTempC: Int,
        val humidity: Int,
        val needUmbrella: Boolean
    )

    fun crc8Sum(data: ByteArray, length: Int = data.size - 1): Byte {
        var sum = 0
        for (i in 0 until length) {
            sum += data[i].toInt() and 0xFF
        }
        return (sum and 0xFF).toByte()
    }

    fun crc16Modbus(data: ByteArray): Int {
        if (data.isEmpty()) return 0xFFFF
        var crc = 0xFFFF
        for (b in data) {
            crc = crc xor (b.toInt() and 0xFF)
            for (i in 0 until 8) {
                crc = if ((crc and 1) != 0) (crc ushr 1) xor 0xA001 else (crc ushr 1)
            }
        }
        return crc and 0xFFFF
    }

    fun packCommand(cmdId: Int, opsType: Int? = null, payload: ByteArray = byteArrayOf()): ByteArray {
        val totalLen = if (payload.size - 3 > 16) payload.size + 3 else 16
        val out = ByteArray(totalLen)
        out[0] = cmdId.toByte()
        if (opsType != null) {
            out[1] = opsType.toByte()
            if (payload.isNotEmpty()) {
                System.arraycopy(payload, 0, out, 2, payload.size)
            }
        } else if (payload.isNotEmpty()) {
            System.arraycopy(payload, 0, out, 1, payload.size)
        }
        out[out.size - 1] = crc8Sum(out)
        return out
    }

    private fun toBcd(value: Int): Byte {
        val v = value.coerceIn(0, 99)
        return (((v / 10) shl 4) or (v % 10)).toByte()
    }

    fun packDateTimeNow(): ByteArray {
        val cal = Calendar.getInstance()
        val payload = byteArrayOf(
            toBcd(cal.get(Calendar.YEAR) - 2000),
            toBcd(cal.get(Calendar.MONTH) + 1),
            toBcd(cal.get(Calendar.DAY_OF_MONTH)),
            toBcd(cal.get(Calendar.HOUR_OF_DAY)),
            toBcd(cal.get(Calendar.MINUTE)),
            toBcd(cal.get(Calendar.SECOND))
        )
        return packCommand(CMD_DATE_TIME, null, payload)
    }

    fun packAuthBind(): ByteArray = packCommand(CMD_AUTH_BIND)
    fun packDeviceTypeAndroid(): ByteArray = packCommand(CMD_DEVICE_TYPE, null, byteArrayOf(2))
    fun packStartSync(): ByteArray = packCommand(CMD_START_SYNC)
    fun packStopSync(): ByteArray = packCommand(CMD_STOP_SYNC)
    fun packGetBattery(): ByteArray = packCommand(CMD_BATTERY)
    fun packGetFunction(): ByteArray = packCommand(CMD_DEVICE_FUNCTION)
    fun packGetAllDials(): ByteArray = packCommand(CMD_GET_ALL_DIAL)
    fun packFindDevice(): ByteArray = packCommand(CMD_FIND_DEVICE, null, byteArrayOf(85, -86))

    fun packWeatherSwitch(enable: Boolean = true, unitC: Boolean = true): ByteArray {
        val payload = byteArrayOf(if (enable) 1 else 2, if (unitC) 1 else 0)
        return packCommand(CMD_WEATHER_SWITCH, OPS_WRITE, payload)
    }

    fun packWeatherData(day: WeatherDay): ByteArray {
        val ts = day.midnightEpochSec
        val payload = byteArrayOf(
            day.dayIndex.toByte(),
            (ts and 0xFF).toByte(),
            ((ts shr 8) and 0xFF).toByte(),
            ((ts shr 16) and 0xFF).toByte(),
            ((ts shr 24) and 0xFF).toByte(),
            day.weatherType.toByte(),
            day.minTempC.toByte(),
            day.maxTempC.toByte(),
            day.humidity.coerceIn(0, 100).toByte(),
            if (day.needUmbrella) 1 else 0
        )
        return packCommand(CMD_WEATHER_DATA, null, payload)
    }

    fun packCustomDialConfig(
        changeBg: Boolean = true,
        useDefaultBg: Boolean = false,
        theme: Int = 0,
        color: Int = 0,
        timePosition: Int = 0,
        timeTop: Int = 0,
        timeBottom: Int = 0
    ): ByteArray {
        val payload = byteArrayOf(
            if (changeBg) 1 else 0,
            if (useDefaultBg) 1 else 0,
            theme.toByte(),
            color.toByte(),
            timePosition.toByte(),
            timeTop.toByte(),
            timeBottom.toByte()
        )
        return packCommand(CMD_CUSTOM_DIAL, OPS_WRITE, payload)
    }

    fun packSetCurrentDial(dialHex: String): ByteArray {
        val raw = hexToBytes(dialHex).reversedArray()
        return packCommand(CMD_SET_CURRENT_DIAL, null, raw)
    }

    fun packDeleteDial(dialHex: String): ByteArray {
        val raw = hexToBytes(dialHex).reversedArray()
        return packCommand(CMD_DELETE_PUSH_DIAL, null, raw)
    }

    fun buildDialInitPacket(dialResName: String, fileBytes: ByteArray): ByteArray {
        val nameBytes = dialResName.toByteArray(Charsets.US_ASCII)
        val out = ByteArray(nameBytes.size + 16)
        out[0] = 0xBC.toByte()
        out[1] = 0x31
        val innerLen = nameBytes.size + 10
        out[2] = (innerLen and 0xFF).toByte()
        out[3] = ((innerLen shr 8) and 0xFF).toByte()
        out[6] = 1
        val fileLen = fileBytes.size
        out[7] = (fileLen and 0xFF).toByte()
        out[8] = ((fileLen shr 8) and 0xFF).toByte()
        out[9] = ((fileLen shr 16) and 0xFF).toByte()
        out[10] = ((fileLen shr 24) and 0xFF).toByte()
        val fileCrc = crc16Modbus(fileBytes)
        out[11] = (fileCrc and 0xFF).toByte()
        out[12] = ((fileCrc shr 8) and 0xFF).toByte()
        out[13] = 0
        out[14] = 0
        out[15] = nameBytes.size.toByte()
        System.arraycopy(nameBytes, 0, out, 16, nameBytes.size)
        val inner = out.copyOfRange(6, 6 + innerLen)
        val innerCrc = crc16Modbus(inner)
        out[4] = (innerCrc and 0xFF).toByte()
        out[5] = ((innerCrc shr 8) and 0xFF).toByte()
        return out
    }

    fun buildDialChunks(fileBytes: ByteArray, usableMtu: Int): List<ByteArray> {
        val blockMax = 1024
        val sliceSize = usableMtu.coerceIn(20, 509)
        val frames = mutableListOf<ByteArray>()
        var offset = 0
        var blockIdx = 0
        while (offset < fileBytes.size) {
            val len = minOf(blockMax, fileBytes.size - offset)
            val block = ByteArray(len + 8)
            System.arraycopy(fileBytes, offset, block, 8, len)
            block[0] = 0xBC.toByte()
            block[1] = 0x32
            val payloadLen = len + 2
            block[2] = (payloadLen and 0xFF).toByte()
            block[3] = ((payloadLen shr 8) and 0xFF).toByte()
            blockIdx++
            block[6] = (blockIdx and 0xFF).toByte()
            block[7] = ((blockIdx shr 8) and 0xFF).toByte()
            val dataOnly = block.copyOfRange(8, 8 + len)
            val crc = crc16Modbus(dataOnly)
            block[4] = (crc and 0xFF).toByte()
            block[5] = ((crc shr 8) and 0xFF).toByte()
            frames.add(block)
            offset += len
        }
        val slices = mutableListOf<ByteArray>()
        for (frame in frames) {
            var pos = 0
            while (pos < frame.size) {
                val end = minOf(pos + sliceSize, frame.size)
                slices.add(frame.copyOfRange(pos, end))
                pos = end
            }
        }
        return slices
    }

    fun dialFinishPacket(): ByteArray = hexToBytes("BC330000FFFF")

    fun buildJx3085sJpgBin(bitmap: Bitmap, width: Int, height: Int, quality: Int = 92): ByteArray {
        val scaled = centerCropAndScale(bitmap, width, height)
        val jpgStream = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, jpgStream)
        val jpg = jpgStream.toByteArray()
        val header = ByteArray(16)
        header[0] = 9
        header[1] = 1
        val len = jpg.size
        header[2] = (len and 0xFF).toByte()
        header[3] = ((len shr 8) and 0xFF).toByte()
        header[4] = ((len shr 16) and 0xFF).toByte()
        header[5] = (height and 0xFF).toByte()
        header[6] = (((height shr 8) and 0x0F) or ((width and 0x0F) shl 4)).toByte()
        header[7] = ((width shr 4) and 0xFF).toByte()
        return header + jpg
    }

    private fun centerCropAndScale(src: Bitmap, dstW: Int, dstH: Int): Bitmap {
        val scale = maxOf(dstW.toFloat() / src.width, dstH.toFloat() / src.height)
        val out = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val m = Matrix().apply {
            postScale(scale, scale)
            postTranslate((dstW - src.width * scale) / 2f, (dstH - src.height * scale) / 2f)
        }
        canvas.drawBitmap(src, m, null)
        return out
    }

    fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02X".format(it.toInt() and 0xFF) }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.replace(" ", "").trim()
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
