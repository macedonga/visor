package com.macedonga.visor.phone

import androidx.annotation.StringRes
import com.macedonga.visor.R
import com.macedonga.visor.kit.protocol.LayoutIconName
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** The weather from Open-Meteo (open-meteo.com): free, with no key and no account. Blocking: call it off the main thread. */
internal object OpenMeteo {
    class Place(val name: String, val latitude: Double, val longitude: Double)
    class Hour(val time: LocalDateTime, val celsius: Double, val sky: Sky, val day: Boolean)
    class Day(val date: LocalDate, val high: Double, val low: Double, val sky: Sky, val rain: Int?)
    class Forecast(
        val place: String, val celsius: Double, val feels: Double, val sky: Sky, val day: Boolean, val windKmh: Double,
        val humidity: Int, val hours: List<Hour>, val days: List<Day>,
    )

    /** The town or city [name] the wearer said, named in [language], or null when Open-Meteo knows none. */
    fun place(name: String, language: String): Place? {
        val json = get("https://geocoding-api.open-meteo.com/v1/search?count=1&format=json&language=$language&name=" + URLEncoder.encode(name, "UTF-8"))
        val found = json.optJSONArray("results")?.optJSONObject(0) ?: return null
        val label = listOf(found.optString("name"), found.optString("country")).filter { it.isNotBlank() }.distinct().joinToString(", ")
        return Place(label.ifEmpty { name }, found.getDouble("latitude"), found.getDouble("longitude"))
    }

    /** Now, the next [HOURS] hours and [days] days from today at [place], in its own time zone. */
    fun forecast(place: Place, days: Int): Forecast {
        val json = get(
            "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f&timezone=auto&forecast_days=%d&forecast_hours=%d".format(
                Locale.ROOT, place.latitude, place.longitude, days, HOURS + 1,
            ) +
                "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,is_day,wind_speed_10m" +
                "&hourly=temperature_2m,weather_code,is_day" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max",
        )
        val now = json.getJSONObject("current")
        val at = LocalDateTime.parse(now.getString("time"))
        val hourly = json.getJSONObject("hourly")
        val hours = hourly.getJSONArray("time").let { times ->
            (0 until times.length()).map { i ->
                Hour(
                    LocalDateTime.parse(times.getString(i)), hourly.getJSONArray("temperature_2m").getDouble(i),
                    Sky.of(hourly.getJSONArray("weather_code").getInt(i)), hourly.getJSONArray("is_day").getInt(i) == 1,
                )
            }
        }.filter { it.time.isAfter(at) }.take(HOURS)
        val daily = json.getJSONObject("daily")
        val dayList = daily.getJSONArray("time").let { dates ->
            (0 until dates.length()).map { i ->
                Day(
                    LocalDate.parse(dates.getString(i)), daily.getJSONArray("temperature_2m_max").getDouble(i),
                    daily.getJSONArray("temperature_2m_min").getDouble(i), Sky.of(daily.getJSONArray("weather_code").getInt(i)),
                    daily.optJSONArray("precipitation_probability_max")?.intOrNull(i),
                )
            }
        }
        return Forecast(
            place.name, now.getDouble("temperature_2m"), now.getDouble("apparent_temperature"), Sky.of(now.getInt("weather_code")),
            now.getInt("is_day") == 1, now.getDouble("wind_speed_10m"), now.getInt("relative_humidity_2m"), hours, dayList,
        )
    }

    private fun JSONArray.intOrNull(i: Int): Int? = if (isNull(i)) null else optInt(i)

    private fun get(url: String): JSONObject {
        val http = URL(url).openConnection() as HttpURLConnection
        try {
            http.connectTimeout = TIMEOUT_MS
            http.readTimeout = TIMEOUT_MS
            val code = http.responseCode
            val body = (if (code in 200..299) http.inputStream else http.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            // Open-Meteo says what went wrong as {"error": true, "reason": "..."}.
            if (code !in 200..299) error(runCatching { JSONObject(body).optString("reason") }.getOrNull()?.ifBlank { null } ?: "HTTP $code")
            return JSONObject(body)
        } finally {
            http.disconnect()
        }
    }

    const val HOURS = 5
    private const val TIMEOUT_MS = 10_000
}

/** The sky as the Display draws it, from a WMO weather code. [words] is for the model, [label] for the wearer. */
internal enum class Sky(val words: String, @StringRes val label: Int, private val dayIcon: LayoutIconName, private val nightIcon: LayoutIconName) {
    CLEAR("clear", R.string.sky_clear, LayoutIconName.WEATHER_SUNNY, LayoutIconName.WEATHER_NIGHT_CLEAR),
    PARTLY_CLOUDY("partly cloudy", R.string.sky_partly_cloudy, LayoutIconName.WEATHER_PARTLY_CLOUDY, LayoutIconName.WEATHER_NIGHT_PARTLY_CLOUDY),
    CLOUDY("cloudy", R.string.sky_cloudy, LayoutIconName.WEATHER_CLOUDY, LayoutIconName.WEATHER_NIGHT_CLOUDY),
    FOG("fog", R.string.sky_fog, LayoutIconName.WEATHER_FOGGY, LayoutIconName.WEATHER_NIGHT_FOGGY),
    DRIZZLE("drizzle", R.string.sky_drizzle, LayoutIconName.WEATHER_RAINY, LayoutIconName.WEATHER_NIGHT_RAINY),
    RAIN("rain", R.string.sky_rain, LayoutIconName.WEATHER_RAINY, LayoutIconName.WEATHER_NIGHT_RAINY),
    SNOW("snow", R.string.sky_snow, LayoutIconName.WEATHER_SNOW, LayoutIconName.WEATHER_NIGHT_SNOW),
    THUNDERSTORM("thunderstorms", R.string.sky_thunderstorm, LayoutIconName.WEATHER_THUNDERSTORM, LayoutIconName.WEATHER_NIGHT_THUNDERSTORM);

    fun icon(day: Boolean): LayoutIconName = if (day) dayIcon else nightIcon

    companion object {
        // The WMO codes Open-Meteo uses: open-meteo.com/en/docs, "WMO Weather interpretation codes".
        fun of(code: Int): Sky = when (code) {
            0, 1 -> CLEAR
            2 -> PARTLY_CLOUDY
            45, 48 -> FOG
            in 51..57 -> DRIZZLE
            in 61..67, in 80..82 -> RAIN
            in 71..77, 85, 86 -> SNOW
            in 95..99 -> THUNDERSTORM
            else -> CLOUDY
        }
    }
}
