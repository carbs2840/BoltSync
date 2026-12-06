package com.boltsync.app.weather

import android.content.Context
import androidx.work.*
import com.boltsync.app.ble.WatchBleManager
import java.util.concurrent.TimeUnit

class WeatherSyncWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("boltsync_prefs", Context.MODE_PRIVATE)
        val lat = prefs.getFloat("lat", Float.NaN)
        val lon = prefs.getFloat("lon", Float.NaN)
        if (lat.isNaN() || lon.isNaN()) return Result.success()

        val ble = WatchBleManager.getInstance(applicationContext)
        if (!ble.isConnected.value) {
            ble.savedMac()?.let { ble.connect(it, ble.savedName()) }
            return Result.retry()
        }

        return try {
            val forecast = WeatherService.fetchForecast(lat.toDouble(), lon.toDouble())
            ble.syncWeatherDays(forecast.days)
            Result.success()
        } catch (e: Exception) {
            ble.log("Auto weather sync failed: ${e.message}")
            Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "boltsync_weather_periodic"

        fun scheduleHourly(context: Context) {
            val req = PeriodicWorkRequestBuilder<WeatherSyncWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                req
            )
        }
    }
}
