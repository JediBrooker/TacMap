package com.tacmap.map

import com.tacmap.localization.L10n
import com.tacmap.localization.Messages

import com.tacmap.settings.OpsecSettings
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

/** Current-conditions reading from Open-Meteo (same provider as elevation).
 *  Units: °C, m/s, metres. */
data class WeatherReading(
    val temperatureC: Double?,
    val windSpeedMs: Double?,
    val windGustsMs: Double?,
    val visibilityM: Double?,
    val weatherCode: Int?,
    val observedAtSeconds: Long? = null,
)

/** UAV flight-safety risk, overall = worst of all components. */
enum class UAVRisk {
    INSUFFICIENT, SAFE, CAUTION, DANGER;

    val label: String get() = when (this) {
        INSUFFICIENT -> Messages.weatherInsufficient()
        SAFE -> Messages.weatherWithinLimits()
        CAUTION -> L10n.text("Marginal — caution")
        DANGER -> L10n.text("Do not fly")
    }
}

/** Default UAV thresholds, small/consumer drone oriented. Tunable later. */
data class UAVThresholds(
    val windCautionMs: Double = 7.0, val windDangerMs: Double = 10.0,
    val gustCautionMs: Double = 8.0, val gustDangerMs: Double = 12.0,
    val visCautionM: Double = 5000.0, val visDangerM: Double = 1500.0,
    val tempLowDangerC: Double = -10.0, val tempLowCautionC: Double = 0.0,
    val tempHighCautionC: Double = 40.0, val tempHighDangerC: Double = 45.0
)

object UAVAssessment {
    // Two 15-minute model periods, with a small allowance for device clock skew.
    fun risk(
        r: WeatherReading,
        t: UAVThresholds = UAVThresholds(),
        nowSeconds: Long = System.currentTimeMillis() / 1000,
    ): UAVRisk {
        var level = UAVRisk.SAFE
        fun bump(x: UAVRisk) { if (x.ordinal > level.ordinal) level = x }

        r.windSpeedMs?.let { if (it >= t.windDangerMs) bump(UAVRisk.DANGER) else if (it >= t.windCautionMs) bump(UAVRisk.CAUTION) }
        r.windGustsMs?.let { if (it >= t.gustDangerMs) bump(UAVRisk.DANGER) else if (it >= t.gustCautionMs) bump(UAVRisk.CAUTION) }
        r.visibilityM?.let { if (it <= t.visDangerM) bump(UAVRisk.DANGER) else if (it <= t.visCautionM) bump(UAVRisk.CAUTION) }
        r.temperatureC?.let {
            if (it <= t.tempLowDangerC || it >= t.tempHighDangerC) bump(UAVRisk.DANGER)
            else if (it <= t.tempLowCautionC || it >= t.tempHighCautionC) bump(UAVRisk.CAUTION)
        }
        // WMO codes used by Open-Meteo. Keep known hazards even for partial readings.
        when (r.weatherCode) {
            48, 56, 57, 65, 66, 67, 75, 82, 86, 95, 96, 97, 99 -> return UAVRisk.DANGER
            45, 51, 53, 55, 61, 63, 71, 73, 77, 80, 81, 85 -> bump(UAVRisk.CAUTION)
            0, 1, 2, 3 -> Unit
            else -> return if (level == UAVRisk.DANGER) level else UAVRisk.INSUFFICIENT
        }
        if (level == UAVRisk.DANGER) return level
        if (r.observedAtSeconds == null || r.observedAtSeconds !in (nowSeconds - 1800)..(nowSeconds + 120) ||
            r.temperatureC?.isFinite() != true ||
            r.windSpeedMs?.let { it.isFinite() && it >= 0 } != true ||
            r.windGustsMs?.let { it.isFinite() && it >= 0 } != true ||
            r.visibilityM?.let { it.isFinite() && it >= 0 } != true
        ) return UAVRisk.INSUFFICIENT
        return level
    }
}

/** Fetches current conditions from Open-Meteo's forecast endpoint. */
class WeatherService {

    @Serializable
    private data class Response(
        val current: Current? = null
    ) {
        @Serializable
        data class Current(
            val time: Long? = null,
            val visibility: Double? = null,
            val temperature_2m: Double? = null,
            val wind_speed_10m: Double? = null,
            val wind_gusts_10m: Double? = null,
            val weather_code: Int? = null
        )
    }

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun reading(lat: Double, lng: Double): WeatherReading? {
        // OPSEC: weather lookup transmits coord to Open-Meteo, only proceed
        // if user opted in. Without this the dialog leaked map-centre even
        // with online lookups off.
        if (OpsecSettings.shared?.onlineLookups?.value != true) return null
        if (lat == 0.0 && lng == 0.0) return null
        // Coarsen to ~110m so exact position isn't disclosed.
        val cLat = (lat * 1000).roundToInt() / 1000.0
        val cLng = (lng * 1000).roundToInt() / 1000.0
        val url = "https://api.open-meteo.com/v1/forecast" +
            "?latitude=$cLat&longitude=$cLng" +
            "&current=temperature_2m,wind_speed_10m,wind_gusts_10m,weather_code,visibility" +
            "&timeformat=unixtime&wind_speed_unit=ms&forecast_days=1"

        val body = boundedHttpsGet(url, MAX_RESPONSE_BYTES) ?: return null
        if (OpsecSettings.shared?.onlineLookups?.value != true) return null

        return decode(body)
    }

    internal fun decode(body: String): WeatherReading? {
        val decoded = runCatching { json.decodeFromString<Response>(body) }.getOrNull() ?: return null
        val c = decoded.current ?: return null
        return WeatherReading(
            temperatureC = c.temperature_2m,
            windSpeedMs = c.wind_speed_10m,
            windGustsMs = c.wind_gusts_10m,
            visibilityM = c.visibility,
            weatherCode = c.weather_code,
            observedAtSeconds = c.time,
        )
    }

    private companion object { const val MAX_RESPONSE_BYTES = 1024 * 1024 }
}
