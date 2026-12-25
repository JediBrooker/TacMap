package com.tacmap.map

import com.tacmap.localization.Messages

import com.tacmap.localization.DisplayFormat

import com.tacmap.localization.L10n

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import com.tacmap.ui.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay
import java.util.Date
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.tacmap.mgrs.MgrsFormatter
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Weather + UAV flight-safety widget. Fetches current conditions from
 *  Open-Meteo and shows green/amber/red drone safety assessment. */
@Composable
fun WeatherDialog(
    lat: Double,
    lng: Double,
    onlineLookupsEnabled: Boolean,
    onDismiss: () -> Unit,
) {
    var reading by remember { mutableStateOf<WeatherReading?>(null) }
    var loading by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    val service = remember { WeatherService() }

    LaunchedEffect(lat, lng, attempt, onlineLookupsEnabled) {
        loading = true
        reading = if (onlineLookupsEnabled) service.reading(lat, lng) else null
        loading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(L10n.text("Done")) } },
        title = { Text(L10n.text("Weather & UAV Safety")) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Which point these conditions are for, as on iOS.
                Text(
                    MgrsFormatter.format(lat, lng),
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = Color.Gray
                )
                when {
                    loading -> Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(L10n.text("Fetching conditions…"))
                    }
                    reading == null -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            Messages.weatherFetchFailed()
                        )
                        TextButton(onClick = { attempt++ }) { Text(L10n.text("Retry")) }
                    }
                    else -> {
                        val r = reading!!
                        val risk by produceState(UAVAssessment.risk(r), r) {
                            while (true) {
                                value = UAVAssessment.risk(r)
                                delay(30_000)
                            }
                        }
                        RiskBanner(risk)
                        r.observedAtSeconds?.let { timestamp ->
                            Text(Messages.weatherModelTime(DisplayFormat.dateTime(Date(timestamp * 1000))), fontSize = 12.sp)
                        }
                        if (risk == UAVRisk.INSUFFICIENT) {
                            TextButton(onClick = { attempt++ }) { Text(L10n.text("Retry")) }
                        }
                        Metric(L10n.text("Wind"), r.windSpeedMs, "m/s")
                        Metric(L10n.text("Gusts"), r.windGustsMs, "m/s")
                        Metric(L10n.text("Visibility"), r.visibilityM?.let { it / 1000 }, "km")
                        Metric(L10n.text("Temp"), r.temperatureC, "°C")
                        Text(
                            L10n.text("Source: Open-Meteo. UAV thresholds are defaults for small drones — advisory only, not a clearance."),
                            fontSize = 11.sp,
                            color = Color.Gray
                        )
                    }
                }
                HorizontalDivider()
                SunMoonSection(lat, lng)
            }
        }
    )
}

@Composable
private fun RiskBanner(risk: UAVRisk) {
    val color = when (risk) {
        UAVRisk.INSUFFICIENT -> Color(0xFF555B63)
        UAVRisk.SAFE -> Color(0xFF2E7D32)
        UAVRisk.CAUTION -> Color(0xFFEF6C00)
        UAVRisk.DANGER -> Color(0xFFC62828)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(color, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Text(risk.label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    }
}

@Composable
private fun Metric(name: String, value: Double?, unit: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(name, color = Color.Gray)
        Text(
            value?.let { DisplayFormat.number(it, 1) + " " + unit } ?: "—",
            fontWeight = FontWeight.SemiBold
        )
    }
}
