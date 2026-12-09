package com.boltsync.app.health

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class HealthDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "boltsync_health.db", null, 2) {

    companion object {
        @Volatile
        private var instance: HealthDb? = null

        fun getInstance(context: Context): HealthDb =
            instance ?: synchronized(this) { instance ?: HealthDb(context).also { instance = it } }
    }

    data class DailyRecord(
        val date: String, val steps: Int, val distanceMeters: Int, val caloriesRaw: Int,
        val deepMin: Int, val lightMin: Int, val awakeMin: Int, val sleepStart: String, val sleepEnd: String
    ) {
        val totalSleepMin: Int get() = deepMin + lightMin + awakeMin
    }

    data class HrPoint(val tsSec: Long, val hr: Int)
    data class Spo2Point(val tsSec: Long, val spo2: Int)
    data class BpPoint(val tsSec: Long, val sys: Int, val dia: Int)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE daily_summary (
                date TEXT PRIMARY KEY,
                steps INTEGER NOT NULL DEFAULT 0,
                distance_m INTEGER NOT NULL DEFAULT 0,
                calories_raw INTEGER NOT NULL DEFAULT 0,
                sleep_deep INTEGER NOT NULL DEFAULT 0,
                sleep_light INTEGER NOT NULL DEFAULT 0,
                sleep_awake INTEGER NOT NULL DEFAULT 0,
                sleep_start TEXT NOT NULL DEFAULT '',
                sleep_end TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL("CREATE TABLE hr_samples (ts_sec INTEGER PRIMARY KEY, date TEXT NOT NULL, hr INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE spo2_samples (ts_sec INTEGER PRIMARY KEY, date TEXT NOT NULL, spo2 INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE bp_samples (ts_sec INTEGER PRIMARY KEY, date TEXT NOT NULL, sys INTEGER NOT NULL, dia INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("CREATE TABLE IF NOT EXISTS bp_samples (ts_sec INTEGER PRIMARY KEY, date TEXT NOT NULL, sys INTEGER NOT NULL, dia INTEGER NOT NULL)")
        }
    }

    fun saveSport(date: String, steps: Int, distanceMeters: Int, caloriesRaw: Int) {
        val db = writableDatabase
        db.execSQL("INSERT OR IGNORE INTO daily_summary (date) VALUES (?)", arrayOf(date))
        val cv = ContentValues().apply { put("steps", steps); put("distance_m", distanceMeters); put("calories_raw", caloriesRaw) }
        db.update("daily_summary", cv, "date = ?", arrayOf(date))
        pruneOld(db)
    }

    fun saveSleep(date: String, deepMin: Int, lightMin: Int, awakeMin: Int, start: String, end: String) {
        val db = writableDatabase
        db.execSQL("INSERT OR IGNORE INTO daily_summary (date) VALUES (?)", arrayOf(date))
        val cv = ContentValues().apply {
            put("sleep_deep", deepMin); put("sleep_light", lightMin); put("sleep_awake", awakeMin)
            put("sleep_start", start); put("sleep_end", end)
        }
        db.update("daily_summary", cv, "date = ?", arrayOf(date))
        pruneOld(db)
    }

    fun saveHrSamples(date: String, points: List<HrPoint>) {
        if (points.isEmpty()) return
        val db = writableDatabase; db.beginTransaction()
        try {
            for (p in points) {
                val cv = ContentValues().apply { put("ts_sec", p.tsSec); put("date", date); put("hr", p.hr) }
                db.insertWithOnConflict("hr_samples", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        pruneOld(db)
    }

    fun saveSpo2Samples(date: String, points: List<Spo2Point>) {
        if (points.isEmpty()) return
        val db = writableDatabase; db.beginTransaction()
        try {
            for (p in points) {
                val cv = ContentValues().apply { put("ts_sec", p.tsSec); put("date", date); put("spo2", p.spo2) }
                db.insertWithOnConflict("spo2_samples", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        pruneOld(db)
    }

    fun saveBpSamples(date: String, points: List<BpPoint>) {
        if (points.isEmpty()) return
        val db = writableDatabase; db.beginTransaction()
        try {
            for (p in points) {
                val cv = ContentValues().apply { put("ts_sec", p.tsSec); put("date", date); put("sys", p.sys); put("dia", p.dia) }
                db.insertWithOnConflict("bp_samples", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        pruneOld(db)
    }

    fun loadLast30Days(): List<DailyRecord> {
        val out = mutableListOf<DailyRecord>()
        readableDatabase.rawQuery(
            "SELECT date, steps, distance_m, calories_raw, sleep_deep, sleep_light, sleep_awake, sleep_start, sleep_end FROM daily_summary ORDER BY date DESC LIMIT 30",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(DailyRecord(c.getString(0), c.getInt(1), c.getInt(2), c.getInt(3), c.getInt(4), c.getInt(5), c.getInt(6), c.getString(7), c.getString(8)))
            }
        }
        return out
    }

    fun loadHrForDate(date: String): List<HrPoint> {
        val out = mutableListOf<HrPoint>()
        readableDatabase.rawQuery("SELECT ts_sec, hr FROM hr_samples WHERE date = ? ORDER BY ts_sec ASC", arrayOf(date)).use { c ->
            while (c.moveToNext()) out.add(HrPoint(c.getLong(0), c.getInt(1)))
        }
        return out
    }

    fun loadSpo2ForDate(date: String): List<Spo2Point> {
        val out = mutableListOf<Spo2Point>()
        readableDatabase.rawQuery("SELECT ts_sec, spo2 FROM spo2_samples WHERE date = ? ORDER BY ts_sec ASC", arrayOf(date)).use { c ->
            while (c.moveToNext()) out.add(Spo2Point(c.getLong(0), c.getInt(1)))
        }
        return out
    }

    fun loadBpForDate(date: String): List<BpPoint> {
        val out = mutableListOf<BpPoint>()
        readableDatabase.rawQuery("SELECT ts_sec, sys, dia FROM bp_samples WHERE date = ? ORDER BY ts_sec ASC", arrayOf(date)).use { c ->
            while (c.moveToNext()) out.add(BpPoint(c.getLong(0), c.getInt(1), c.getInt(2)))
        }
        return out
    }

    private fun pruneOld(db: SQLiteDatabase) {
        val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, -35) }
        val cutoff = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(cal.timeInMillis))
        db.delete("daily_summary", "date < ?", arrayOf(cutoff))
        db.delete("hr_samples", "date < ?", arrayOf(cutoff))
        db.delete("spo2_samples", "date < ?", arrayOf(cutoff))
        db.delete("bp_samples", "date < ?", arrayOf(cutoff))
    }
}
