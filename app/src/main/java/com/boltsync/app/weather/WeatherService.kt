package com.boltsync.app.weather

import com.boltsync.app.ble.CyProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object WeatherService {

    data class CityMatch(val name: String, val country: String, val lat: Double, val lon: Double)

    data class WeatherForecastResult(
        val summary: String,
        val currentTempC: Int,
        val days: List<CyProtocol.WeatherDay>
    )

    suspend fun searchCity(query: String): List<CityMatch> = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val url = URL("https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=5&language=en&format=json")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 10_000
        }
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        val results = JSONObject(body).optJSONArray("results") ?: return@withContext emptyList()
        val list = mutableListOf<CityMatch>()
        for (i in 0 until results.length()) {
            val obj = results.getJSONObject(i)
            list.add(
                CityMatch(
                    name = obj.optString("name"),
                    country = obj.optString("country", ""),
                    lat = obj.getDouble("latitude"),
                    lon = obj.getDouble("longitude")
                )
            )
        }
        list
    }

    suspend fun fetchForecast(lat: Double, lon: Double): WeatherForecastResult = withContext(Dispatchers.IO) {
        val urlStr = "https://api.open-meteo.com/v1/forecast" +
            "?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,relative_humidity_2m,weather_code" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min" +
            "&timezone=auto&forecast_days=5"
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 12_000
        }
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        val json = JSONObject(body)
        val current = json.getJSONObject("current")
        val curTemp = Math.round(current.getDouble("temperature_2m")).toInt()
        val curHumidity = current.optInt("relative_humidity_2m", 55)
        val curWmo = current.optInt("weather_code", 0)

        val daily = json.getJSONObject("daily")
        val codes = daily.getJSONArray("weather_code")
        val maxArr = daily.getJSONArray("temperature_2m_max")
        val minArr = daily.getJSONArray("temperature_2m_min")

        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val todayMidnight = fmt.parse(fmt.format(Date())) ?: Date()
        val cal = Calendar.getInstance()

        val days = mutableListOf<CyProtocol.WeatherDay>()
        for (i in 0 until minOf(5, codes.length())) {
            cal.time = todayMidnight
            cal.add(Calendar.DAY_OF_MONTH, i)
            val wmo = if (i == 0) curWmo else codes.getInt(i)
            val cyType = mapWmoToCyType(wmo)
            days.add(
                CyProtocol.WeatherDay(
                    dayIndex = i,
                    midnightEpochSec = cal.timeInMillis / 1000L,
                    weatherType = cyType,
                    minTempC = Math.round(minArr.getDouble(i)).toInt(),
                    maxTempC = Math.round(maxArr.getDouble(i)).toInt(),
                    humidity = curHumidity,
                    needUmbrella = cyType == 3
                )
            )
        }
        WeatherForecastResult(
            summary = "${curTemp}°C (${wmoLabel(curWmo)}), Humidity $curHumidity%",
            currentTempC = curTemp,
            days = days
        )
    }

    fun mapWmoToCyType(wmo: Int): Int = when (wmo) {
        0, 1 -> 1
        2, 3 -> 2
        45, 48 -> 5
        in 51..67, in 80..82 -> 3
        in 71..77, 85, 86 -> 4
        95, 96, 99 -> 6
        else -> 1
    }

    private fun wmoLabel(wmo: Int): String = when (mapWmoToCyType(wmo)) {
        1 -> "Clear"
        2 -> "Cloudy"
        3 -> "Rain"
        4 -> "Snow"
        5 -> "Fog/Smog"
        6 -> "Thunder"
        else -> "Clear"
    }
}
