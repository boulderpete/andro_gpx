package com.livetrack.gpx

import org.json.JSONObject
import java.text.Normalizer
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class TrackPoint(
    val lat: Double,
    val lon: Double,
    val ele: Double?,
    val acc: Double?,
    val speed: Double?,
    val time: Long
) {
    fun toJson(): JSONObject {
        val obj = JSONObject()
        obj.put("lat", lat)
        obj.put("lon", lon)
        if (ele != null && !ele.isNaN()) obj.put("ele", ele) else obj.put("ele", JSONObject.NULL)
        if (acc != null && !acc.isNaN()) obj.put("acc", acc) else obj.put("acc", JSONObject.NULL)
        if (speed != null && !speed.isNaN()) obj.put("speed", speed) else obj.put("speed", JSONObject.NULL)
        obj.put("time", time)
        return obj
    }

    companion object {
        fun fromJson(obj: JSONObject): TrackPoint? {
            if (!obj.has("lat") || !obj.has("lon")) return null
            val lat = obj.optDouble("lat", Double.NaN)
            val lon = obj.optDouble("lon", Double.NaN)
            if (lat.isNaN() || lon.isNaN()) return null
            val ele = if (obj.isNull("ele")) null else obj.optDouble("ele", Double.NaN).takeIf { !it.isNaN() }
            val acc = if (obj.isNull("acc")) null else obj.optDouble("acc", Double.NaN).takeIf { !it.isNaN() }
            val speed = if (obj.isNull("speed")) null else obj.optDouble("speed", Double.NaN).takeIf { !it.isNaN() }
            val time = obj.optLong("time", System.currentTimeMillis())
            return TrackPoint(lat, lon, ele, acc, speed, time)
        }
    }
}

data class UserConfig(
    val name: String,
    val bib: String,
    val color: String,
    val serverUrl: String,
    val trackerId: String,
    val trackerToken: String,
    val simMode: Boolean
)

object GeoUtils {
    fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2.0) * sin(dLat / 2.0) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
                sin(dLon / 2.0) * sin(dLon / 2.0)
        return r * 2.0 * atan2(sqrt(a), sqrt(1.0 - a))
    }

    fun sanitizeFileName(raw: String): String {
        val normalized = Normalizer.normalize(raw.ifBlank { "Track" }, Normalizer.Form.NFD)
            .replace(Regex("[\\p{InCombiningDiacriticalMarks}]"), "")
            .replace(Regex("[^a-zA-Z0-9_-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_')
        return normalized.take(36).ifBlank { "Track" }
    }

    fun escapeXml(raw: String): String {
        return raw
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }
}
