package com.livetrack.gpx

import java.time.Instant
import java.util.Locale

object GpxBuilder {
    fun buildGpxXml(
        name: String,
        bib: String,
        createdAt: Long,
        distanceKm: Double,
        points: List<TrackPoint>
    ): String {
        val safeName = name.ifBlank { "Teilnehmer" }
        val displayName = if (bib.isNotBlank()) "[#$bib] $safeName" else safeName
        val escapedName = GeoUtils.escapeXml(displayName)
        val createdIso = Instant.ofEpochMilli(createdAt).toString()
        val distFormatted = String.format(Locale.US, "%.2f", distanceKm)

        val sb = StringBuilder(points.size * 160 + 600)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"LiveTrack GPX Android Standby App\"\n")
        sb.append("  xmlns=\"http://www.topografix.com/GPX/1/1\"\n")
        sb.append("  xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n")
        sb.append("  xsi:schemaLocation=\"http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd\">\n")
        sb.append("  <metadata>\n")
        sb.append("    <name>").append(escapedName).append("</name>\n")
        sb.append("    <desc>Live GPS Track (10-Sekunden Standby-Intervall) - Distanz: ").append(distFormatted).append(" km</desc>\n")
        sb.append("    <time>").append(createdIso).append("</time>\n")
        sb.append("  </metadata>\n")
        sb.append("  <trk>\n")
        sb.append("    <name>").append(escapedName).append("</name>\n")
        if (bib.isNotBlank()) {
            sb.append("    <number>").append(GeoUtils.escapeXml(bib)).append("</number>\n")
        }
        sb.append("    <trkseg>\n")

        for (pt in points) {
            val latStr = String.format(Locale.US, "%.6f", pt.lat)
            val lonStr = String.format(Locale.US, "%.6f", pt.lon)
            val timeIso = Instant.ofEpochMilli(pt.time).toString()

            sb.append("      <trkpt lat=\"").append(latStr).append("\" lon=\"").append(lonStr).append("\">\n")
            if (pt.ele != null && !pt.ele.isNaN()) {
                sb.append("        <ele>").append(String.format(Locale.US, "%.1f", pt.ele)).append("</ele>\n")
            }
            sb.append("        <time>").append(timeIso).append("</time>\n")
            if ((pt.speed != null && !pt.speed.isNaN()) || (pt.acc != null && !pt.acc.isNaN())) {
                sb.append("        <extensions>")
                if (pt.speed != null && !pt.speed.isNaN()) {
                    sb.append("<speed>").append(String.format(Locale.US, "%.2f", pt.speed)).append("</speed>")
                }
                if (pt.acc != null && !pt.acc.isNaN()) {
                    sb.append("<accuracy>").append(String.format(Locale.US, "%.1f", pt.acc)).append("</accuracy>")
                }
                sb.append("</extensions>\n")
            }
            sb.append("      </trkpt>\n")
        }

        sb.append("    </trkseg>\n")
        sb.append("  </trk>\n")
        sb.append("</gpx>\n")
        return sb.toString()
    }
}
