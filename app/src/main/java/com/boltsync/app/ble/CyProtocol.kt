package com.boltsync.app.ble

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32

object CyProtocol {
    val SERVICE_DEVICE_INFO: UUID = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")
    val CHAR_MODEL_NUM: UUID = UUID.fromString("00002a24-0000-1000-8000-00805f9b34fb")
    val CHAR_FIRMWARE_REV: UUID = UUID.fromString("00002a26-0000-1000-8000-00805f9b34fb")
    val CHAR_HW_REV: UUID = UUID.fromString("00002a27-0000-1000-8000-00805f9b34fb")
    val CHAR_SW_REV: UUID = UUID.fromString("00002a28-0000-1000-8000-00805f9b34fb")

    val SERVICE_NORMAL: UUID = UUID.fromString("6E40FFF0-B5A3-F393-E0A9-E50E24DCCA9E")
    val CHAR_NORMAL_WRITE: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
    val CHAR_NORMAL_NOTIFY: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")

    val SERVICE_FILE: UUID = UUID.fromString("de5bf728-d711-4e47-af26-65e3012a5dc7")
    val CHAR_FILE_WRITE: UUID = UUID.fromString("de5bf72a-d711-4e47-af26-65e3012a5dc7")
    val CHAR_FILE_NOTIFY: UUID = UUID.fromString("de5bf729-d711-4e47-af26-65e3012a5dc7")

    val SERVICE_OTA: UUID = UUID.fromString("e49a25f8-f69a-11e8-8eb2-f2801f1b9fd1")
    val CHAR_OTA_WRITE: UUID = UUID.fromString("e49a25e0-f69a-11e8-8eb2-f2801f1b9fd1")
    val CHAR_OTA_NOTIFY: UUID = UUID.fromString("e49a28e1-f69a-11e8-8eb2-f2801f1b9fd1")

    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val CMD_DATE_TIME = 1
    const val CMD_BATTERY = 3
    const val CMD_DEVICE_TYPE = 4
    const val CMD_BRIGHT_SCREEN = 5
    const val CMD_NOT_REMIND = 6
    const val CMD_TOTAL_SPORT = 10
    const val CMD_AUTH_BIND = 16
    const val CMD_TIMING_HR = 21
    const val CMD_TIMING_HR_SWITCH = 22
    const val CMD_WEATHER_SWITCH = 25
    const val CMD_WEATHER_DATA = 26
    const val CMD_TIMING_DATA = 27
    const val CMD_MEASURE_HISTORY = 34
    const val CMD_CLOCK_SET = 35
    const val CMD_CLOCK_GET = 36
    const val CMD_FIND_DEVICE = 80
    const val CMD_TOTAL_SLEEP = 100
    const val CMD_FIND_PHONE = 101
    const val CMD_CUSTOM_DIAL = 102
    const val CMD_GET_ALL_DIAL = 103
    const val CMD_SET_CURRENT_DIAL = 104
    const val CMD_DELETE_PUSH_DIAL = 107
    const val CMD_DEVICE_FUNCTION = 108
    const val CMD_NOTIFY_MSG = 114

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

    data class AlarmItem(
        val slot: Int,
        val enabled: Boolean,
        val hour: Int,
        val minute: Int,
        val days: BooleanArray = BooleanArray(7) { true }
    )

    data class DialOverlaySpec(
        val ringStyle: Int = 0, // 0=None, 1=Ring, 2=Ticks, 3=Ring+Ticks
        val customText: String = "",
        val fontStyle: Int = 0, // 0=Bold, 1=Serif, 2=Mono, 3=Light, 4=Italic
        val overlayColor: Int = 0xFF4FC3F7.toInt(),
        val textYFrac: Float = 0.80f,
        val showWeatherBadge: Boolean = false,
        val weatherBadgeText: String = ""
    )

    fun crc8Sum(data: ByteArray, length: Int = data.size - 1): Byte {
        var sum = 0
        for (i in 0 until length) sum += data[i].toInt() and 0xFF
        return (sum and 0xFF).toByte()
    }

    fun crc16Modbus(data: ByteArray): Int {
        if (data.isEmpty()) return 0xFFFF
        var crc = 0xFFFF
        for (b in data) {
            crc = crc xor (b.toInt() and 0xFF)
            for (i in 0 until 8) crc = if ((crc and 1) != 0) (crc ushr 1) xor 0xA001 else (crc ushr 1)
        }
        return crc and 0xFFFF
    }

    fun packCommand(cmdId: Int, opsType: Int? = null, payload: ByteArray = byteArrayOf()): ByteArray {
        val totalLen = if (payload.size - 3 > 16) payload.size + 3 else 16
        val out = ByteArray(totalLen)
        out[0] = cmdId.toByte()
        if (opsType != null) {
            out[1] = opsType.toByte()
            if (payload.isNotEmpty()) System.arraycopy(payload, 0, out, 2, payload.size)
        } else if (payload.isNotEmpty()) {
            System.arraycopy(payload, 0, out, 1, payload.size)
        }
        out[out.size - 1] = crc8Sum(out)
        return out
    }

    fun toBcd(value: Int): Byte {
        val v = value.coerceIn(0, 99)
        return (((v / 10) shl 4) or (v % 10)).toByte()
    }

    fun fromBcd(b: Byte): Int {
        val v = b.toInt() and 0xFF
        return ((v ushr 4) * 10) + (v and 0x0F)
    }

    fun midnightSecForDayBefore(dayBefore: Int): Long {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val today = fmt.parse(fmt.format(Date())) ?: Date()
        val cal = Calendar.getInstance().apply { time = today; add(Calendar.DAY_OF_MONTH, -dayBefore) }
        return cal.timeInMillis / 1000L
    }

    fun packDateTimeNow(): ByteArray {
        val cal = Calendar.getInstance()
        return packCommand(
            CMD_DATE_TIME, null,
            byteArrayOf(
                toBcd(cal.get(Calendar.YEAR) - 2000), toBcd(cal.get(Calendar.MONTH) + 1),
                toBcd(cal.get(Calendar.DAY_OF_MONTH)), toBcd(cal.get(Calendar.HOUR_OF_DAY)),
                toBcd(cal.get(Calendar.MINUTE)), toBcd(cal.get(Calendar.SECOND))
            )
        )
    }

    fun packAuthBind(): ByteArray = packCommand(CMD_AUTH_BIND)
    fun packDeviceTypeAndroid(): ByteArray = packCommand(CMD_DEVICE_TYPE, null, byteArrayOf(2))
    fun packGetBattery(): ByteArray = packCommand(CMD_BATTERY)
    fun packGetFunction(): ByteArray = packCommand(CMD_DEVICE_FUNCTION)
    fun packGetAllDials(): ByteArray = packCommand(CMD_GET_ALL_DIAL)
    fun packFindDevice(): ByteArray = packCommand(CMD_FIND_DEVICE, null, byteArrayOf(85, -86))
    fun packGetTotalSport(dayBefore: Int = 0): ByteArray = packCommand(CMD_TOTAL_SPORT, null, byteArrayOf(dayBefore.toByte()))
    fun packGetTotalSleep(dayBefore: Int = 0): ByteArray = packCommand(CMD_TOTAL_SLEEP, null, byteArrayOf(dayBefore.toByte()))
    fun packGetBrightScreen(): ByteArray = packCommand(CMD_BRIGHT_SCREEN, OPS_READ)
    fun packSetBrightScreen(enable: Boolean): ByteArray = packCommand(CMD_BRIGHT_SCREEN, OPS_WRITE, byteArrayOf(if (enable) 1 else 2, 0))
    fun packGetTimingHrSwitch(): ByteArray = packCommand(CMD_TIMING_HR_SWITCH, OPS_READ)
    fun packSetTimingHrSwitch(enable: Boolean): ByteArray = packCommand(CMD_TIMING_HR_SWITCH, OPS_WRITE, byteArrayOf(if (enable) 1 else 2, 5))
    fun packDisableDnd(): ByteArray = packCommand(CMD_NOT_REMIND, OPS_WRITE, byteArrayOf(2, 22, 0, 8, 0))
    fun packGetMeasureHistory(type: Int): ByteArray = packCommand(CMD_MEASURE_HISTORY, null, byteArrayOf(type.toByte()))
    fun packGetClock(slot: Int): ByteArray = packCommand(CMD_CLOCK_GET, null, byteArrayOf(slot.toByte()))

    fun packTimingHr(dayBefore: Int): ByteArray {
        val ts = midnightSecForDayBefore(dayBefore)
        return packCommand(CMD_TIMING_HR, null, byteArrayOf((ts and 0xFF).toByte(), ((ts shr 8) and 0xFF).toByte(), ((ts shr 16) and 0xFF).toByte(), ((ts shr 24) and 0xFF).toByte()))
    }

    fun packTimingData(type: Int, dayBefore: Int): ByteArray {
        val ts = midnightSecForDayBefore(dayBefore)
        return packCommand(CMD_TIMING_DATA, null, byteArrayOf(type.toByte(), (ts and 0xFF).toByte(), ((ts shr 8) and 0xFF).toByte(), ((ts shr 16) and 0xFF).toByte(), ((ts shr 24) and 0xFF).toByte()))
    }

    fun packSetClock(alarm: AlarmItem): ByteArray {
        val payload = ByteArray(11)
        payload[0] = alarm.slot.toByte()
        payload[1] = if (alarm.enabled) 1 else 0
        payload[2] = toBcd(alarm.hour)
        payload[3] = toBcd(alarm.minute)
        for (i in 0 until 7) payload[4 + i] = if (alarm.days.getOrElse(i) { true }) 1 else 0
        return packCommand(CMD_CLOCK_SET, null, payload)
    }

    fun packNotificationPackets(msgType: Int, message: String): List<ByteArray> {
        val raw = message.toByteArray(Charsets.UTF_8)
        if (raw.isEmpty()) return emptyList()
        val total = (raw.size + 10) / 11
        val out = mutableListOf<ByteArray>()
        for (i in 0 until total) {
            val start = i * 11
            val len = minOf(11, raw.size - start)
            val pkt = ByteArray(16)
            pkt[0] = CMD_NOTIFY_MSG.toByte()
            pkt[1] = msgType.toByte()
            pkt[2] = total.toByte()
            pkt[3] = (i + 1).toByte()
            System.arraycopy(raw, start, pkt, 4, len)
            pkt[15] = crc8Sum(pkt)
            out.add(pkt)
        }
        return out
    }

    fun packWeatherSwitch(enable: Boolean = true, unitC: Boolean = true): ByteArray =
        packCommand(CMD_WEATHER_SWITCH, OPS_WRITE, byteArrayOf(if (enable) 1 else 2, if (unitC) 1 else 0))

    fun packWeatherData(day: WeatherDay): ByteArray {
        val ts = day.midnightEpochSec
        return packCommand(
            CMD_WEATHER_DATA, null,
            byteArrayOf(
                day.dayIndex.toByte(), (ts and 0xFF).toByte(), ((ts shr 8) and 0xFF).toByte(),
                ((ts shr 16) and 0xFF).toByte(), ((ts shr 24) and 0xFF).toByte(),
                day.weatherType.toByte(), day.minTempC.toByte(), day.maxTempC.toByte(),
                day.humidity.coerceIn(0, 100).toByte(), if (day.needUmbrella) 1 else 0
            )
        )
    }

    fun packCustomDialConfig(changeBg: Boolean = true, useDefaultBg: Boolean = false, theme: Int = 0, color: Int = 0, timePosition: Int = 0, timeTop: Int = 0, timeBottom: Int = 0): ByteArray =
        packCommand(CMD_CUSTOM_DIAL, OPS_WRITE, byteArrayOf(if (changeBg) 1 else 0, if (useDefaultBg) 1 else 0, theme.toByte(), color.toByte(), timePosition.toByte(), timeTop.toByte(), timeBottom.toByte()))

    fun packDeleteDial(dialHex: String): ByteArray =
        packCommand(CMD_DELETE_PUSH_DIAL, null, hexToBytes(dialHex).reversedArray())

    fun packSetCurrentDial(dialHex: String): ByteArray =
        packCommand(CMD_SET_CURRENT_DIAL, null, hexToBytes(dialHex).reversedArray())

    fun buildDialInitPacket(dialResName: String, fileBytes: ByteArray, fileType: Int = 1): ByteArray {
        val nameBytes = dialResName.toByteArray(Charsets.US_ASCII)
        val out = ByteArray(nameBytes.size + 16)
        out[0] = 0xBC.toByte(); out[1] = 0x31
        val innerLen = nameBytes.size + 10
        out[2] = (innerLen and 0xFF).toByte(); out[3] = ((innerLen shr 8) and 0xFF).toByte()
        out[6] = fileType.toByte()
        val fileLen = fileBytes.size
        out[7] = (fileLen and 0xFF).toByte(); out[8] = ((fileLen shr 8) and 0xFF).toByte()
        out[9] = ((fileLen shr 16) and 0xFF).toByte(); out[10] = ((fileLen shr 24) and 0xFF).toByte()
        val fileCrc = crc16Modbus(fileBytes)
        out[11] = (fileCrc and 0xFF).toByte(); out[12] = ((fileCrc shr 8) and 0xFF).toByte()
        out[15] = nameBytes.size.toByte()
        System.arraycopy(nameBytes, 0, out, 16, nameBytes.size)
        val innerCrc = crc16Modbus(out.copyOfRange(6, 6 + innerLen))
        out[4] = (innerCrc and 0xFF).toByte(); out[5] = ((innerCrc shr 8) and 0xFF).toByte()
        return out
    }

    fun buildDialChunks(fileBytes: ByteArray, usableMtu: Int): List<ByteArray> {
        val blockMax = 1024; val sliceSize = usableMtu.coerceIn(20, 509)
        val frames = mutableListOf<ByteArray>(); var offset = 0; var blockIdx = 0
        while (offset < fileBytes.size) {
            val len = minOf(blockMax, fileBytes.size - offset)
            val block = ByteArray(len + 8)
            System.arraycopy(fileBytes, offset, block, 8, len)
            block[0] = 0xBC.toByte(); block[1] = 0x32
            val payloadLen = len + 2
            block[2] = (payloadLen and 0xFF).toByte(); block[3] = ((payloadLen shr 8) and 0xFF).toByte()
            blockIdx++; block[6] = (blockIdx and 0xFF).toByte(); block[7] = ((blockIdx shr 8) and 0xFF).toByte()
            val crc = crc16Modbus(block.copyOfRange(8, 8 + len))
            block[4] = (crc and 0xFF).toByte(); block[5] = ((crc shr 8) and 0xFF).toByte()
            frames.add(block); offset += len
        }
        val slices = mutableListOf<ByteArray>()
        for (frame in frames) {
            var pos = 0
            while (pos < frame.size) { val end = minOf(pos + sliceSize, frame.size); slices.add(frame.copyOfRange(pos, end)); pos = end }
        }
        return slices
    }

    fun dialFinishPacket(): ByteArray = hexToBytes("BC330000FFFF")

    private fun encodeDevBmpBgra(bmp: Bitmap): ByteArray {
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        val payloadLen = 12 + pixels.size * 4
        val buf = ByteBuffer.allocate(8 + payloadLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0x04.toByte())
        buf.put(0x01.toByte())
        buf.put((payloadLen and 0xFF).toByte())
        buf.put(((payloadLen ushr 8) and 0xFF).toByte())
        buf.put(((payloadLen ushr 16) and 0xFF).toByte())
        buf.put((w and 0xFF).toByte())
        buf.put((((w ushr 8) and 0x0F) or ((h and 0x0F) shl 4)).toByte())
        buf.put(((h ushr 4) and 0xFF).toByte())
        buf.put('P'.code.toByte())
        buf.put('B'.code.toByte())
        buf.put('M'.code.toByte())
        buf.put(0x00.toByte())
        buf.put(4.toByte())
        buf.put(4.toByte())
        buf.putShort(w.toShort())
        buf.putShort(h.toShort())
        buf.putShort(0.toShort())
        for (px in pixels) buf.putInt(px)
        return buf.array()
    }

    private fun renderClockGlyph(text: String, w: Int, h: Int, colorArgb: Int, theme: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val tf = when (theme) {
            1 -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
            2 -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            3 -> Typeface.create("sans-serif-light", Typeface.NORMAL)
            4 -> Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
            else -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorArgb
            textSize = h * 0.82f
            textAlign = Paint.Align.CENTER
            typeface = tf
            setShadowLayer(h * 0.08f, 0f, h * 0.04f, 0xCC000000.toInt())
        }
        val fm = paint.fontMetrics
        val cy = (h / 2f) - ((fm.ascent + fm.descent) / 2f)
        canvas.drawText(text, w / 2f, cy, paint)
        return bmp
    }

    fun buildNativeAnimatedClockBin(
        frames: List<Bitmap>,
        intervalMs: Int = 200,
        thumb: Bitmap? = null,
        resolution: Int = 466,
        animSize: Int = resolution,
        timeColor: Int = 0xFFFFFFFF.toInt(),
        timeTheme: Int = 0,
        timePos: Int = 0
    ): Pair<String, ByteArray> {
        val clockId = 10000 // 0x2710 <= 49999 -> /1:/res/Clock10000_res
        val resName = "Clock${clockId}_res"
        val safeIntervalMs = intervalMs.coerceAtLeast(200)
        val boxSize = animSize.coerceIn(120, resolution)

        val firstFrame = frames.firstOrNull() ?: Bitmap.createBitmap(resolution, resolution, Bitmap.Config.ARGB_8888)
        val thumbBmp = thumb ?: cropWithTransform(firstFrame, 300, 300)
        val thumbAbm = buildAbmBinFromCropped(thumbBmp)

        val frameAbms = frames.map { frame ->
            val cropped = if (frame.width == boxSize && frame.height == boxSize) frame else cropWithTransform(frame, boxSize, boxSize)
            buildAbmBinFromCropped(cropped)
        }

        val dw = (resolution * 0.082f).toInt().coerceAtLeast(30)
        val dh = (resolution * 0.125f).toInt().coerceAtLeast(44)
        val cw = (dw * 0.52f).toInt().coerceAtLeast(16)
        val digitBlobs = (0..9).map { d ->
            val g = renderClockGlyph(d.toString(), dw, dh, timeColor, timeTheme)
            encodeDevBmpBgra(g).also { g.recycle() }
        }
        val colonBlob = renderClockGlyph(":", cw, dh, timeColor, timeTheme).let { g ->
            encodeDevBmpBgra(g).also { g.recycle() }
        }

        val thumbStart = 0x20
        val thumbLen = thumbAbm.size
        var cursor = thumbStart + thumbLen

        val imgStartAddr = cursor
        var resCursor = 0
        val colonOffInRes = resCursor
        resCursor += colonBlob.size

        val digitOffsInRes = mutableListOf<Pair<Int, Int>>()
        for (db in digitBlobs) {
            digitOffsInRes.add(resCursor to db.size)
            resCursor += db.size
        }
        val imgLength = resCursor
        cursor += imgLength

        val frameOffsets = mutableListOf<Pair<Int, Int>>()
        for (fAbm in frameAbms) {
            frameOffsets.add(cursor to fAbm.size)
            cursor += fAbm.size
        }

        val infoStartAddr = cursor
        val infoBlock = ByteArrayOutputStream(1024)
        fun writeU32BE(out: ByteArrayOutputStream, v: Int) {
            out.write((v ushr 24) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write(v and 0xFF)
        }

        // Layer 0: Animated GIF (drawType=20 streaming, dataType=52 ANIMAL_COUNTER, centered)
        writeU32BE(infoBlock, 20)
        writeU32BE(infoBlock, 52)
        writeU32BE(infoBlock, safeIntervalMs)
        writeU32BE(infoBlock, 1)
        writeU32BE(infoBlock, resolution / 2)
        writeU32BE(infoBlock, resolution / 2)
        writeU32BE(infoBlock, frameOffsets.size)
        for ((absOff, len) in frameOffsets) {
            writeU32BE(infoBlock, absOff)
            writeU32BE(infoBlock, len)
        }

        val totalClockW = dw * 4 + cw
        val x0 = when (timePos) {
            3 -> (resolution * 0.08f).toInt()
            4 -> resolution - totalClockW - (resolution * 0.08f).toInt()
            else -> (resolution - totalClockW) / 2
        }
        val y0 = when (timePos) {
            1 -> (resolution * 0.14f).toInt()
            2 -> (resolution * 0.68f).toInt()
            else -> (resolution - dh) / 2
        }

        // Layer 1: Hour (drawType=1 in res_data, dataType=11)
        writeU32BE(infoBlock, 1)
        writeU32BE(infoBlock, 11)
        writeU32BE(infoBlock, 0)
        writeU32BE(infoBlock, x0)
        writeU32BE(infoBlock, y0)
        writeU32BE(infoBlock, 10)
        for ((relOff, len) in digitOffsInRes) {
            writeU32BE(infoBlock, relOff)
            writeU32BE(infoBlock, len)
        }

        // Layer 2: Colon (drawType=0 in res_data, dataType=0)
        writeU32BE(infoBlock, 0)
        writeU32BE(infoBlock, 0)
        writeU32BE(infoBlock, 0)
        writeU32BE(infoBlock, x0 + dw * 2)
        writeU32BE(infoBlock, y0)
        writeU32BE(infoBlock, 1)
        writeU32BE(infoBlock, colonOffInRes)
        writeU32BE(infoBlock, colonBlob.size)

        // Layer 3: Minute (drawType=1 in res_data, dataType=12)
        writeU32BE(infoBlock, 1)
        writeU32BE(infoBlock, 12)
        writeU32BE(infoBlock, 0)
        writeU32BE(infoBlock, x0 + dw * 2 + cw)
        writeU32BE(infoBlock, y0)
        writeU32BE(infoBlock, 10)
        for ((relOff, len) in digitOffsInRes) {
            writeU32BE(infoBlock, relOff)
            writeU32BE(infoBlock, len)
        }

        val infoBytes = infoBlock.toByteArray()
        val fileOut = ByteArrayOutputStream(infoStartAddr + infoBytes.size)
        fileOut.write("Sb@*O2GG".toByteArray(Charsets.US_ASCII))
        writeU32BE(fileOut, 0x000D0000 or (clockId and 0xFFFF))
        writeU32BE(fileOut, thumbStart)
        writeU32BE(fileOut, thumbLen)
        writeU32BE(fileOut, imgStartAddr)
        writeU32BE(fileOut, imgLength)
        writeU32BE(fileOut, infoStartAddr)
        fileOut.write(thumbAbm)
        fileOut.write(colonBlob)
        for (db in digitBlobs) fileOut.write(db)
        for (fAbm in frameAbms) fileOut.write(fAbm)
        fileOut.write(infoBytes)

        return resName to fileOut.toByteArray()
    }

    private fun quantizeMedianCut2048(counts: IntArray): Pair<IntArray, IntArray> {
        val uniqueList = IntArray(counts.count { it > 0 })
        var uIdx = 0
        for (c in 0 until 65536) if (counts[c] > 0) uniqueList[uIdx++] = c
        if (uniqueList.size <= 3950) {
            val remap = IntArray(65536) { it }
            return uniqueList.sortedDescending().toIntArray() to remap
        }
        val buckets = mutableListOf(uniqueList)
        while (buckets.size < 2048) {
            var bestIdx = -1; var bestRange = -1; var bestChannel = 0
            for (i in buckets.indices) {
                val b = buckets[i]; if (b.size < 2) continue
                var rMin = 31; var rMax = 0; var gMin = 63; var gMax = 0; var bMin = 31; var bMax = 0
                for (c in b) {
                    val r = (c ushr 11) and 0x1F; val g = (c ushr 5) and 0x3F; val bl = c and 0x1F
                    if (r < rMin) rMin = r; if (r > rMax) rMax = r
                    if (g < gMin) gMin = g; if (g > gMax) gMax = g
                    if (bl < bMin) bMin = bl; if (bl > bMax) bMax = bl
                }
                val rSpan = (rMax - rMin) * 8; val gSpan = (gMax - gMin) * 4; val bSpan = (bMax - bMin) * 8
                val span = maxOf(rSpan, gSpan, bSpan)
                if (span > bestRange) { bestRange = span; bestIdx = i; bestChannel = when (span) { rSpan -> 0; gSpan -> 1; else -> 2 } }
            }
            if (bestIdx < 0 || bestRange <= 0) break
            val target = buckets.removeAt(bestIdx)
            val sorted = when (bestChannel) {
                0 -> target.sortedBy { (it ushr 11) and 0x1F }
                1 -> target.sortedBy { (it ushr 5) and 0x3F }
                else -> target.sortedBy { it and 0x1F }
            }.toIntArray()
            val mid = sorted.size / 2
            buckets.add(sorted.copyOfRange(0, mid)); buckets.add(sorted.copyOfRange(mid, sorted.size))
        }
        val remap = IntArray(65536)
        val outPaletteSet = HashSet<Int>(buckets.size)
        for (bucket in buckets) {
            var rSum = 0L; var gSum = 0L; var bSum = 0L; var wSum = 0L
            for (c in bucket) {
                val w = counts[c].toLong()
                rSum += ((c ushr 11) and 0x1F) * w; gSum += ((c ushr 5) and 0x3F) * w; bSum += (c and 0x1F) * w; wSum += w
            }
            val rep = (((rSum / wSum).toInt().coerceIn(0, 31)) shl 11) or (((gSum / wSum).toInt().coerceIn(0, 63)) shl 5) or ((bSum / wSum).toInt().coerceIn(0, 31))
            outPaletteSet.add(rep)
            for (c in bucket) remap[c] = rep
        }
        return outPaletteSet.toIntArray().sortedDescending().toIntArray() to remap
    }

    fun drawDialOverlay(canvas: Canvas, sizePx: Float, spec: DialOverlaySpec) {
        val cx = sizePx / 2f
        val cy = sizePx / 2f
        if (spec.ringStyle == 1 || spec.ringStyle == 3) {
            val rp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = spec.overlayColor
                strokeWidth = sizePx * 0.016f
            }
            canvas.drawCircle(cx, cy, sizePx * 0.475f, rp)
        }
        if (spec.ringStyle == 2 || spec.ringStyle == 3) {
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = spec.overlayColor
                strokeCap = Paint.Cap.ROUND
            }
            for (i in 0 until 60) {
                val major = i % 5 == 0
                val ang = Math.toRadians((i * 6.0) - 90.0)
                val rOut = sizePx * 0.485f
                val rIn = sizePx * (if (major) 0.435f else 0.460f)
                tp.strokeWidth = sizePx * (if (major) 0.011f else 0.005f)
                tp.alpha = if (major) 255 else 170
                canvas.drawLine(
                    (cx + Math.cos(ang) * rIn).toFloat(),
                    (cy + Math.sin(ang) * rIn).toFloat(),
                    (cx + Math.cos(ang) * rOut).toFloat(),
                    (cy + Math.sin(ang) * rOut).toFloat(),
                    tp
                )
            }
        }
        if (spec.showWeatherBadge && spec.weatherBadgeText.isNotBlank()) {
            val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = spec.overlayColor
                textSize = sizePx * 0.052f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val tw = bp.measureText(spec.weatherBadgeText)
            val padX = sizePx * 0.045f
            val padY = sizePx * 0.025f
            val yCenter = sizePx * 0.175f
            val rect = RectF(cx - tw / 2f - padX, yCenter - bp.textSize * 0.7f - padY, cx + tw / 2f + padX, yCenter + bp.textSize * 0.3f + padY)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xAA000000.toInt(); style = Paint.Style.FILL }
            val brPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = spec.overlayColor; style = Paint.Style.STROKE; strokeWidth = sizePx * 0.006f }
            canvas.drawRoundRect(rect, sizePx * 0.04f, sizePx * 0.04f, bgPaint)
            canvas.drawRoundRect(rect, sizePx * 0.04f, sizePx * 0.04f, brPaint)
            canvas.drawText(spec.weatherBadgeText, cx, yCenter, bp)
        }
        if (spec.customText.isNotBlank()) {
            val tf = when (spec.fontStyle) {
                1 -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
                2 -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                3 -> Typeface.create("sans-serif-light", Typeface.NORMAL)
                4 -> Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
                else -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = spec.overlayColor
                textSize = sizePx * 0.072f
                textAlign = Paint.Align.CENTER
                typeface = tf
                setShadowLayer(sizePx * 0.015f, 0f, sizePx * 0.004f, 0xCC000000.toInt())
            }
            canvas.drawText(spec.customText.trim(), cx, sizePx * spec.textYFrac, tp)
        }
    }

    fun cropWithTransform(
        src: Bitmap,
        dstW: Int,
        dstH: Int,
        zoom: Float = 1f,
        panX: Float = 0f,
        panY: Float = 0f,
        overlay: DialOverlaySpec? = null
    ): Bitmap {
        val baseScale = maxOf(dstW.toFloat() / src.width, dstH.toFloat() / src.height) * zoom.coerceAtLeast(0.5f)
        val maxPanX = maxOf(dstW * 0.45f, ((src.width * baseScale) - dstW) / 2f)
        val maxPanY = maxOf(dstH * 0.45f, ((src.height * baseScale) - dstH) / 2f)
        val cx = panX.coerceIn(-maxPanX, maxPanX)
        val cy = panY.coerceIn(-maxPanY, maxPanY)
        val out = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(android.graphics.Color.BLACK)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        val m = Matrix().apply {
            postScale(baseScale, baseScale)
            postTranslate((dstW - src.width * baseScale) / 2f + cx, (dstH - src.height * baseScale) / 2f + cy)
        }
        canvas.drawBitmap(src, m, paint)
        if (overlay != null) drawDialOverlay(canvas, dstW.toFloat(), overlay)
        return out
    }

    fun buildAbmBinFromCropped(cropped: Bitmap): ByteArray {
        val width = cropped.width; val height = cropped.height
        val totalPixels = width * height
        val argb = IntArray(totalPixels)
        cropped.getPixels(argb, 0, width, 0, 0, width, height)

        val counts = IntArray(65536)
        val raw565 = IntArray(totalPixels)
        for (i in 0 until totalPixels) {
            val px = argb[i]
            val c16 = ((px ushr 8) and 0xF800) or ((px ushr 5) and 0x07E0) or ((px ushr 3) and 0x001F)
            raw565[i] = c16; counts[c16]++
        }

        val (palette, remap) = quantizeMedianCut2048(counts)
        val colorCount = palette.size
        val colorToIdx = HashMap<Int, Int>(colorCount * 2)
        for (i in palette.indices) colorToIdx[palette[i]] = i + 1

        val indices = IntArray(totalPixels)
        if (counts.count { it > 0 } > 3950) {
            val rErr = IntArray(width + 2); val gErr = IntArray(width + 2); val bErr = IntArray(width + 2)
            val rNext = IntArray(width + 2); val gNext = IntArray(width + 2); val bNext = IntArray(width + 2)
            for (y in 0 until height) {
                rNext.fill(0); gNext.fill(0); bNext.fill(0)
                for (x in 0 until width) {
                    val idx = y * width + x; val px = argb[idx]
                    val r = (((px ushr 16) and 0xFF) + rErr[x + 1]).coerceIn(0, 255)
                    val g = (((px ushr 8) and 0xFF) + gErr[x + 1]).coerceIn(0, 255)
                    val b = ((px and 0xFF) + bErr[x + 1]).coerceIn(0, 255)
                    val c16 = ((r and 0xF8) shl 8) or ((g and 0xFC) shl 3) or (b ushr 3)
                    val mapped = remap[c16]
                    indices[idx] = colorToIdx[mapped] ?: 1
                    val mr = ((mapped ushr 11) and 0x1F) * 255 / 31
                    val mg = ((mapped ushr 5) and 0x3F) * 255 / 63
                    val mb = (mapped and 0x1F) * 255 / 31
                    val er = (r - mr) / 2; val eg = (g - mg) / 2; val eb = (b - mb) / 2
                    rErr[x + 2] += (er * 7) / 16; gErr[x + 2] += (eg * 7) / 16; bErr[x + 2] += (eb * 7) / 16
                    rNext[x] += (er * 3) / 16; gNext[x] += (eg * 3) / 16; bNext[x] += (eb * 3) / 16
                    rNext[x + 1] += (er * 5) / 16; gNext[x + 1] += (eg * 5) / 16; bNext[x + 1] += (eb * 5) / 16
                    rNext[x + 2] += er / 16; gNext[x + 2] += eg / 16; bNext[x + 2] += eb / 16
                }
                System.arraycopy(rNext, 0, rErr, 0, width + 2)
                System.arraycopy(gNext, 0, gErr, 0, width + 2)
                System.arraycopy(bNext, 0, bErr, 0, width + 2)
            }
        } else {
            for (i in 0 until totalPixels) indices[i] = colorToIdx[remap[raw565[i]]] ?: 1
        }

        val totalSyms = colorCount + 1
        var bitsPerIndex = 1
        while ((1 shl bitsPerIndex) < totalSyms && bitsPerIndex < 15) bitsPerIndex++
        val minRun = ((bitsPerIndex + 7) / bitsPerIndex) + 1

        val ab2 = ByteArrayOutputStream(totalPixels / 2 + 8192)
        fun writeU16(v: Int) { ab2.write(v and 0xFF); ab2.write((v ushr 8) and 0xFF) }

        writeU16((width and 0xFFF) or ((height and 0xF) shl 12))
        writeU16((height ushr 4) and 0xFF)
        writeU16(0); writeU16(0x1500)
        writeU16(colorCount); writeU16(0)
        for (c in palette) writeU16(c)

        var bitBuf = 0; var bitPos = 0
        fun writeBits(value: Int, count: Int) {
            bitBuf = bitBuf or ((value and ((1 shl count) - 1)) shl bitPos)
            bitPos += count
            while (bitPos >= 16) { writeU16(bitBuf and 0xFFFF); bitBuf = bitBuf ushr 16; bitPos -= 16 }
        }

        var pos = 0
        while (pos < totalPixels) {
            val cur = indices[pos]; var run = 1
            while (pos + run < totalPixels && indices[pos + run] == cur) run++
            if (run >= minRun) {
                var rem = run
                while (rem > 0) { val chunk = minOf(128, rem); writeBits(chunk - 1, 8); writeBits(cur, bitsPerIndex); rem -= chunk }
                pos += run
            } else {
                var litEnd = pos + 1
                while (litEnd < totalPixels) {
                    val v = indices[litEnd]; var r2 = 1
                    while (litEnd + r2 < totalPixels && indices[litEnd + r2] == v && r2 < minRun) r2++
                    if (r2 >= minRun) break
                    litEnd++
                }
                var curLit = pos
                while (curLit < litEnd) {
                    val chunk = minOf(128, litEnd - curLit)
                    writeBits(0x80 or (chunk - 1), 8)
                    for (k in 0 until chunk) writeBits(indices[curLit + k], bitsPerIndex)
                    curLit += chunk
                }
                pos = litEnd
            }
        }
        if (bitPos > 0) writeU16(bitBuf and 0xFFFF)

        val ab2Bytes = ab2.toByteArray()
        val wrapper = ByteArray(8)
        wrapper[0] = 0x34; wrapper[1] = 0x01
        val ab2Len = ab2Bytes.size
        wrapper[2] = (ab2Len and 0xFF).toByte(); wrapper[3] = ((ab2Len ushr 8) and 0xFF).toByte(); wrapper[4] = ((ab2Len ushr 16) and 0xFF).toByte()
        wrapper[5] = (height and 0xFF).toByte()
        wrapper[6] = (((height ushr 8) and 0x0F) or ((width and 0x0F) shl 4)).toByte()
        wrapper[7] = ((width ushr 4) and 0xFF).toByte()
        return wrapper + ab2Bytes
    }


    fun crc32Bytes(data: ByteArray): Int {
        val crc = CRC32()
        crc.update(data)
        return crc.value.toInt()
    }

    fun buildOtaTlv(type: Int, value: ByteArray): ByteArray {
        val out = ByteArray(3 + value.size)
        out[0] = type.toByte()
        out[1] = (value.size and 0xFF).toByte()
        out[2] = ((value.size ushr 8) and 0xFF).toByte()
        System.arraycopy(value, 0, out, 3, value.size)
        return out
    }

    fun buildOtaCmd(cmdId: Int, payload: ByteArray = byteArrayOf()): ByteArray {
        val out = ByteArray(5 + payload.size)
        out[0] = 0x09
        out[1] = cmdId.toByte()
        out[2] = 0x80.toByte()
        out[3] = (payload.size and 0xFF).toByte()
        out[4] = ((payload.size ushr 8) and 0xFF).toByte()
        if (payload.isNotEmpty()) System.arraycopy(payload, 0, out, 5, payload.size)
        return out
    }

    fun buildOtaRequestUpgrade(): ByteArray {
        val tlv9 = buildOtaTlv(0x09, byteArrayOf(0x01))
        val tlvA = buildOtaTlv(0x0A, byteArrayOf(0x00, 0x00, 0x00, 0x00))
        return buildOtaCmd(0x01, tlv9 + tlvA)
    }

    fun buildOtaNegotiation(): ByteArray = buildOtaCmd(0x02)

    fun buildOtaNegotiationResult(accept: Boolean = true): ByteArray =
        buildOtaCmd(0x09, buildOtaTlv(0x01, byteArrayOf(if (accept) 1 else 0)))

    fun buildOtaDataPacketWithCrc(psn: Int, chunk: ByteArray): ByteArray {
        val crc = crc32Bytes(chunk)
        val payload = ByteArray(5 + chunk.size)
        payload[0] = (psn and 0xFF).toByte()
        payload[1] = (crc and 0xFF).toByte()
        payload[2] = ((crc ushr 8) and 0xFF).toByte()
        payload[3] = ((crc ushr 16) and 0xFF).toByte()
        payload[4] = ((crc ushr 24) and 0xFF).toByte()
        System.arraycopy(chunk, 0, payload, 5, chunk.size)
        return buildOtaCmd(0x0B, payload)
    }

    fun bytesToHex(bytes: ByteArray): String = bytes.joinToString("") { "%02X".format(it.toInt() and 0xFF) }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.replace(" ", "").trim()
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        return out
    }
}
