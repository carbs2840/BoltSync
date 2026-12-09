package com.boltsync.app.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Percentage
import androidx.health.connect.client.units.Pressure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

object HealthConnectManager {

    val REQUIRED_PERMISSIONS = setOf(
        HealthPermission.getWritePermission(StepsRecord::class),
        HealthPermission.getWritePermission(DistanceRecord::class),
        HealthPermission.getWritePermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getWritePermission(SleepSessionRecord::class),
        HealthPermission.getWritePermission(HeartRateRecord::class),
        HealthPermission.getWritePermission(OxygenSaturationRecord::class),
        HealthPermission.getWritePermission(BloodPressureRecord::class)
    )

    fun isAvailable(context: Context): Boolean =
        HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE

    suspend fun hasAllPermissions(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (!isAvailable(context)) return@withContext false
        val client = HealthConnectClient.getOrCreate(context)
        client.permissionController.getGrantedPermissions().containsAll(REQUIRED_PERMISSIONS)
    }

    suspend fun syncToHealthConnect(context: Context, db: HealthDb): String = withContext(Dispatchers.IO) {
        if (!isAvailable(context)) return@withContext "Health Connect app is not available on this phone."
        val client = HealthConnectClient.getOrCreate(context)
        if (!client.permissionController.getGrantedPermissions().containsAll(REQUIRED_PERMISSIONS)) {
            return@withContext "Please grant Health Connect permissions first."
        }

        val zone = ZoneId.systemDefault()
        val device = Device(manufacturer = "FireBoltt", model = "Invincible Plus", type = Device.TYPE_WATCH)
        val records = mutableListOf<Record>()
        val days = db.loadLast30Days()

        for (day in days) {
            val localDate = runCatching { LocalDate.parse(day.date) }.getOrNull() ?: continue
            val dayStart = localDate.atStartOfDay(zone)
            val now = ZonedDateTime.now(zone)
            val dayEnd = if (localDate == LocalDate.now(zone)) {
                if (now.isAfter(dayStart)) now else dayStart.plusMinutes(1)
            } else {
                dayStart.plusDays(1).minusSeconds(1)
            }

            if (day.steps > 0) {
                records.add(
                    StepsRecord(
                        count = day.steps.toLong(),
                        startTime = dayStart.toInstant(),
                        startZoneOffset = dayStart.offset,
                        endTime = dayEnd.toInstant(),
                        endZoneOffset = dayEnd.offset,
                        metadata = Metadata.autoRecorded(device = device, clientRecordId = "bs_steps_${day.date}")
                    )
                )
            }
            if (day.distanceMeters > 0) {
                records.add(
                    DistanceRecord(
                        startTime = dayStart.toInstant(),
                        startZoneOffset = dayStart.offset,
                        endTime = dayEnd.toInstant(),
                        endZoneOffset = dayEnd.offset,
                        distance = Length.meters(day.distanceMeters.toDouble()),
                        metadata = Metadata.autoRecorded(device = device, clientRecordId = "bs_dist_${day.date}")
                    )
                )
            }
            if (day.caloriesRaw > 0) {
                records.add(
                    TotalCaloriesBurnedRecord(
                        startTime = dayStart.toInstant(),
                        startZoneOffset = dayStart.offset,
                        endTime = dayEnd.toInstant(),
                        endZoneOffset = dayEnd.offset,
                        energy = Energy.kilocalories(day.caloriesRaw / 1000.0),
                        metadata = Metadata.autoRecorded(device = device, clientRecordId = "bs_cal_${day.date}")
                    )
                )
            }
            if (day.totalSleepMin > 0 && day.sleepStart.contains(":") && day.sleepEnd.contains(":")) {
                val sTime = runCatching { LocalTime.parse(day.sleepStart) }.getOrNull()
                val eTime = runCatching { LocalTime.parse(day.sleepEnd) }.getOrNull()
                if (sTime != null && eTime != null) {
                    val endZ = localDate.atTime(eTime).atZone(zone)
                    val startDate = if (sTime.isAfter(eTime)) localDate.minusDays(1) else localDate
                    val startZ = startDate.atTime(sTime).atZone(zone)
                    if (endZ.isAfter(startZ)) {
                        val stages = mutableListOf<SleepSessionRecord.Stage>()
                        var cursor = startZ.toInstant()
                        val endInst = endZ.toInstant()
                        fun addStage(mins: Int, type: Int) {
                            if (mins <= 0 || !cursor.isBefore(endInst)) return
                            val next = cursor.plusSeconds(mins * 60L)
                            val clamped = if (next.isAfter(endInst)) endInst else next
                            if (clamped.isAfter(cursor)) {
                                stages.add(SleepSessionRecord.Stage(cursor, clamped, type))
                                cursor = clamped
                            }
                        }
                        addStage(day.deepMin, SleepSessionRecord.STAGE_TYPE_DEEP)
                        addStage(day.lightMin, SleepSessionRecord.STAGE_TYPE_LIGHT)
                        addStage(day.awakeMin, SleepSessionRecord.STAGE_TYPE_AWAKE)
                        records.add(
                            SleepSessionRecord(
                                startTime = startZ.toInstant(),
                                startZoneOffset = startZ.offset,
                                endTime = endZ.toInstant(),
                                endZoneOffset = endZ.offset,
                                title = "Invincible Plus Sleep",
                                stages = stages,
                                metadata = Metadata.autoRecorded(device = device, clientRecordId = "bs_sleep_${day.date}")
                            )
                        )
                    }
                }
            }

            val hrPts = db.loadHrForDate(day.date)
            if (hrPts.isNotEmpty()) {
                val samples = hrPts.map {
                    HeartRateRecord.Sample(Instant.ofEpochSecond(it.tsSec), it.hr.toLong().coerceIn(30, 220))
                }
                val sInst = samples.first().time
                val eInst = if (samples.last().time.isAfter(sInst)) samples.last().time else sInst.plusSeconds(1)
                records.add(
                    HeartRateRecord(
                        startTime = sInst,
                        startZoneOffset = dayStart.offset,
                        endTime = eInst,
                        endZoneOffset = dayStart.offset,
                        samples = samples,
                        metadata = Metadata.autoRecorded(device = device, clientRecordId = "bs_hr_${day.date}")
                    )
                )
            }

            for (pt in db.loadSpo2ForDate(day.date)) {
                records.add(
                    OxygenSaturationRecord(
                        time = Instant.ofEpochSecond(pt.tsSec),
                        zoneOffset = dayStart.offset,
                        percentage = Percentage(pt.spo2.toDouble().coerceIn(50.0, 100.0)),
                        metadata = Metadata.autoRecorded(device = device, clientRecordId = "bs_spo2_${pt.tsSec}")
                    )
                )
            }

            for (bp in db.loadBpForDate(day.date)) {
                records.add(
                    BloodPressureRecord(
                        time = Instant.ofEpochSecond(bp.tsSec),
                        zoneOffset = dayStart.offset,
                        systolic = Pressure.millimetersOfMercury(bp.sys.toDouble().coerceIn(50.0, 250.0)),
                        diastolic = Pressure.millimetersOfMercury(bp.dia.toDouble().coerceIn(30.0, 180.0)),
                        bodyPosition = BloodPressureRecord.BODY_POSITION_UNKNOWN,
                        measurementLocation = BloodPressureRecord.MEASUREMENT_LOCATION_LEFT_WRIST,
                        metadata = Metadata.autoRecorded(device = device, clientRecordId = "bs_bp_${bp.tsSec}")
                    )
                )
            }
        }

        if (records.isEmpty()) return@withContext "No synced health records to push yet."
        var totalWritten = 0
        for (batch in records.chunked(200)) {
            client.insertRecords(batch)
            totalWritten += batch.size
        }
        "Synced $totalWritten records across ${days.size} day(s) to Health Connect!"
    }
}
