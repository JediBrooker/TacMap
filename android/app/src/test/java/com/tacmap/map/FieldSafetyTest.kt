package com.tacmap.map

import com.tacmap.drawings.DrawingLayer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FieldSafetyTest {
    @Test fun quickPinPrefersVisibleActiveLayerThenVisibleFallback() {
        val first = DrawingLayer(name = "First")
        val active = DrawingLayer(name = "Active")
        assertEquals(active.id, visibleSymbolLayerId(listOf(first, active), active.id))
        val hidden = active.copy(isVisible = false)
        assertEquals(first.id, visibleSymbolLayerId(listOf(first, hidden), active.id))
        assertEquals(null, visibleSymbolLayerId(listOf(hidden), active.id))
    }

    @Test fun typingLocalNameDoesNotRequestPlacesEvenWithOnlineWeatherEnabled() = runBlocking {
        val offline = searchOffline("Cedar Grove", emptyList(), emptyList(), emptyList())
        performOnlinePlaceLookup("Cedar Grove", offline, onlineLookups = true) {
            error("Typing alone must never contact the place provider")
        }
        performOnlinePlaceLookup("Cedar Grove", offline, onlineLookups = true, submittedQuery = "Cedar") {
            error("A prior submission must not authorise edited text")
        }
        Unit
    }

    @Test fun visibilityUsesOnlyTheCurrentObservation() {
        val body = """{"current":{"temperature_2m":20,"wind_speed_10m":3,"wind_gusts_10m":4,"weather_code":0,"visibility":400},"hourly":{"time":["2026-06-01T00:00"],"visibility":[12000]}}"""
        val reading = requireNotNull(WeatherService().decode(body))
        assertEquals(400.0, reading.visibilityM!!, 0.0)
        assertEquals(UAVRisk.DANGER, UAVAssessment.risk(reading))
    }

    @Test fun weatherRequiresACompleteCurrentSampleAcrossQuarterHours() {
        val service = WeatherService()
        for (offset in listOf(0, 900, 1800, 2700)) {
            val now = 1_800_000_000L + offset
            val body = """{"current":{"time":$now,"temperature_2m":20,"wind_speed_10m":3,"wind_gusts_10m":4,"weather_code":0,"visibility":12000}}"""
            val sample = requireNotNull(service.decode(body))
            assertEquals(UAVRisk.SAFE, UAVAssessment.risk(sample, nowSeconds = now))
            assertEquals(UAVRisk.INSUFFICIENT, UAVAssessment.risk(sample, nowSeconds = now + 1801))
            assertEquals(UAVRisk.INSUFFICIENT, UAVAssessment.risk(sample, nowSeconds = now - 121))
            assertEquals(UAVRisk.INSUFFICIENT, UAVAssessment.risk(sample.copy(visibilityM = null), nowSeconds = now))
        }
    }

    @Test fun missingMetricsAndThunderstormsNeverGetGreen() {
        assertEquals(UAVRisk.INSUFFICIENT, UAVAssessment.risk(WeatherReading(null, null, null, null, null)))
        for (code in listOf(56, 67, 82, 95, 96, 97, 99)) {
            assertEquals(UAVRisk.DANGER, UAVAssessment.risk(WeatherReading(18.0, 2.0, 4.0, 10000.0, code)))
        }
    }
}
