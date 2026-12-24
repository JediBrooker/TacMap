package com.tacmap.export

import com.tacmap.localization.L10n

import com.tacmap.models.TrackPoint
import java.math.BigDecimal
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * Serialises a recorded track to GPX 1.1, the universal GPS-exchange format
 * (Garmin, Strava, Gaia GPS, QGIS, Google Earth, etc). Sibling to
 * [GeoJsonExporter] - no proprietary lock-in.
 */
object GpxExporter {

    fun export(points: List<TrackPoint>, name: String = L10n.text("TacMap Track")): String {
        val iso = DateTimeFormatter.ISO_INSTANT
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"TacMap\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        sb.append("  <trk>\n")
        sb.append("    <name>").append(escape(name)).append("</name>\n")
        sb.append("    <trkseg>\n")
        for (p in points) {
            sb.append("      <trkpt lat=\"").append(decimal(p.latitude))
                .append("\" lon=\"").append(decimal(p.longitude)).append("\">\n")
            p.elevationMetres?.let { sb.append("        <ele>").append(decimal(it)).append("</ele>\n") }
            sb.append("        <time>").append(iso.format(Instant.ofEpochMilli(p.timeEpochMs))).append("</time>\n")
            sb.append("      </trkpt>\n")
        }
        sb.append("    </trkseg>\n")
        sb.append("  </trk>\n")
        sb.append("</gpx>\n")
        return sb.toString()
    }

    // xsd:decimal doesn't allow exponents. Avoid BigDecimal on the usual path.
    private fun decimal(value: Double): String {
        val text = value.toString()
        return if ('E' in text) BigDecimal(text).stripTrailingZeros().toPlainString() else text
    }

    private fun escape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
