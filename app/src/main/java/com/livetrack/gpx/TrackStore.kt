package com.livetrack.gpx

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

object TrackStore {
    private const val PREFS_NAME = "livetrack_gpx_prefs"
    private const val STATE_FILENAME = "track_state.json"
    private const val MAX_POINTS = 25000

    private var initialized = false

    private var name: String = ""
    private var bib: String = ""
    private var color: String = "#ff5a1f"
    private var serverUrl: String = ""
    private var trackerId: String = ""
    private var trackerToken: String = ""
    private var simMode: Boolean = false

    private var createdAt: Long = System.currentTimeMillis()
    private var updatedAt: Long = System.currentTimeMillis()
    private var distanceKm: Double = 0.0
    private var elevationGainM: Double = 0.0
    private var currentSpeedKmh: Double = 0.0

    private val points = ArrayList<TrackPoint>()
    private val pendingPoints = ArrayList<TrackPoint>()

    @Volatile var isRecording: Boolean = false
    @Volatile var nextRecordInMs: Long = 10000L
    @Volatile var gpsStatus: String = "GPS bereit"
    @Volatile var syncStatus: String = "Lokal gespeichert"
    @Volatile var lastError: String = ""

    @Synchronized
    fun ensureInitialized(context: Context) {
        if (initialized) return
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        name = prefs.getString("name", "") ?: ""
        bib = prefs.getString("bib", "") ?: ""
        color = prefs.getString("color", "#ff5a1f") ?: "#ff5a1f"
        serverUrl = prefs.getString("serverUrl", "") ?: ""
        trackerId = prefs.getString("trackerId", "") ?: ""
        trackerToken = prefs.getString("trackerToken", "") ?: ""
        simMode = prefs.getBoolean("simMode", false)

        syncStatus = if (serverUrl.isBlank()) {
            "Lokal auf Smartphone (keine Server-URL)"
        } else {
            "Bereit fuer Live-Sync"
        }

        val stateFile = File(appCtx.filesDir, STATE_FILENAME)
        if (stateFile.exists()) {
            try {
                val raw = stateFile.readText(Charsets.UTF_8)
                val obj = JSONObject(raw)
                createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                distanceKm = obj.optDouble("distanceKm", 0.0)
                elevationGainM = obj.optDouble("elevationGainM", 0.0)
                currentSpeedKmh = obj.optDouble("currentSpeedKmh", 0.0)

                points.clear()
                val ptsArr = obj.optJSONArray("points")
                if (ptsArr != null) {
                    for (i in 0 until ptsArr.length()) {
                        val ptObj = ptsArr.optJSONObject(i) ?: continue
                        TrackPoint.fromJson(ptObj)?.let { points.add(it) }
                    }
                }

                pendingPoints.clear()
                val pendArr = obj.optJSONArray("pendingPoints")
                if (pendArr != null) {
                    for (i in 0 until pendArr.length()) {
                        val ptObj = pendArr.optJSONObject(i) ?: continue
                        TrackPoint.fromJson(ptObj)?.let { pendingPoints.add(it) }
                    }
                }
            } catch (_: Exception) {
            }
        }

        writeGpxFileLocked(appCtx)
        initialized = true
    }

    @Synchronized
    fun getConfig(context: Context): UserConfig {
        ensureInitialized(context)
        return UserConfig(
            name = name,
            bib = bib,
            color = color,
            serverUrl = serverUrl,
            trackerId = trackerId,
            trackerToken = trackerToken,
            simMode = simMode
        )
    }

    @Synchronized
    fun saveProfile(
        context: Context,
        newName: String,
        newBib: String,
        newColor: String,
        newServerUrl: String,
        newSimMode: Boolean
    ) {
        ensureInitialized(context)
        val cleanUrl = ServerSyncManager.normalizeServerUrl(newServerUrl)
        val urlChanged = cleanUrl != serverUrl

        name = newName.trim().take(40)
        bib = newBib.trim().take(8)
        color = if (Regex("^#[0-9a-fA-F]{6}$").matches(newColor.trim())) newColor.trim() else "#ff5a1f"
        serverUrl = cleanUrl
        simMode = newSimMode

        if (urlChanged) {
            trackerId = ""
            trackerToken = ""
            pendingPoints.clear()
            pendingPoints.addAll(points)
        }

        syncStatus = if (serverUrl.isBlank()) {
            "Lokal auf Smartphone (keine Server-URL)"
        } else if (pendingPoints.isNotEmpty()) {
            "Warte auf Sync (${pendingPoints.size} Pkt.)"
        } else {
            "Server konfiguriert"
        }

        persistPrefsLocked(context.applicationContext)
        persistStateLocked(context.applicationContext)
        writeGpxFileLocked(context.applicationContext)
    }

    @Synchronized
    fun setRemoteCredentials(context: Context, id: String, token: String) {
        ensureInitialized(context)
        trackerId = id
        trackerToken = token
        persistPrefsLocked(context.applicationContext)
    }

    @Synchronized
    fun clearRemoteCredentials(context: Context) {
        ensureInitialized(context)
        trackerId = ""
        trackerToken = ""
        persistPrefsLocked(context.applicationContext)
    }

    @Synchronized
    fun appendPoint(context: Context, rawPt: TrackPoint): Boolean {
        ensureInitialized(context)
        val lastPt = points.lastOrNull()
        if (lastPt != null && abs(rawPt.time - lastPt.time) < 500L) {
            return false
        }

        var speedMs = rawPt.speed
        var speedKmh = 0.0

        if (speedMs != null && !speedMs.isNaN() && speedMs >= 0.0) {
            speedKmh = speedMs * 3.6
        } else if (lastPt != null) {
            val distKm = GeoUtils.haversineKm(lastPt.lat, lastPt.lon, rawPt.lat, rawPt.lon)
            val dtHours = ((rawPt.time - lastPt.time).coerceAtLeast(500L)) / 3600000.0
            val calc = distKm / dtHours
            if (calc < 250.0) {
                speedKmh = calc
                speedMs = calc / 3.6
            }
        }

        if (lastPt != null) {
            val segKm = GeoUtils.haversineKm(lastPt.lat, lastPt.lon, rawPt.lat, rawPt.lon)
            if (segKm < 5.0) {
                distanceKm += segKm
            }
            if (rawPt.ele != null && lastPt.ele != null && rawPt.ele > lastPt.ele) {
                val gain = rawPt.ele - lastPt.ele
                if (gain < 150.0) {
                    elevationGainM += gain
                }
            }
        } else {
            createdAt = rawPt.time
        }

        val cleanPt = TrackPoint(
            lat = String.format(Locale.US, "%.6f", rawPt.lat).toDouble(),
            lon = String.format(Locale.US, "%.6f", rawPt.lon).toDouble(),
            ele = rawPt.ele?.let { (it * 10.0).roundToInt() / 10.0 },
            acc = rawPt.acc?.let { (it * 10.0).roundToInt() / 10.0 },
            speed = speedMs?.let { (it * 100.0).roundToInt() / 100.0 },
            time = rawPt.time
        )

        points.add(cleanPt)
        if (points.size > MAX_POINTS) {
            points.removeAt(0)
        }

        pendingPoints.add(cleanPt)
        if (pendingPoints.size > MAX_POINTS) {
            pendingPoints.removeAt(0)
        }

        currentSpeedKmh = (speedKmh * 10.0).roundToInt() / 10.0
        updatedAt = System.currentTimeMillis()

        val appCtx = context.applicationContext
        persistStateLocked(appCtx)
        writeGpxFileLocked(appCtx)
        return true
    }

    @Synchronized
    fun getPendingPoints(context: Context): List<TrackPoint> {
        ensureInitialized(context)
        return ArrayList(pendingPoints)
    }

    @Synchronized
    fun markPointsSynced(context: Context, uploadedTimes: Set<Long>) {
        ensureInitialized(context)
        if (uploadedTimes.isEmpty()) return
        pendingPoints.removeAll { uploadedTimes.contains(it.time) }
        persistStateLocked(context.applicationContext)
    }

    @Synchronized
    fun enqueueAllPointsForResync(context: Context) {
        ensureInitialized(context)
        pendingPoints.clear()
        pendingPoints.addAll(points)
        persistStateLocked(context.applicationContext)
    }

    @Synchronized
    fun resetTrack(context: Context) {
        ensureInitialized(context)
        points.clear()
        pendingPoints.clear()
        distanceKm = 0.0
        elevationGainM = 0.0
        currentSpeedKmh = 0.0
        createdAt = System.currentTimeMillis()
        updatedAt = createdAt
        lastError = ""

        val appCtx = context.applicationContext
        persistStateLocked(appCtx)
        writeGpxFileLocked(appCtx)
    }

    @Synchronized
    fun getStatsSummary(context: Context): Triple<Double, Double, Int> {
        ensureInitialized(context)
        return Triple(distanceKm, currentSpeedKmh, points.size)
    }

    @Synchronized
    fun buildFullGpxXml(context: Context): String {
        ensureInitialized(context)
        return GpxBuilder.buildGpxXml(
            name = name.ifBlank { "Teilnehmer" },
            bib = bib,
            createdAt = createdAt,
            distanceKm = distanceKm,
            points = points
        )
    }

    @Synchronized
    fun getGpxFile(context: Context): File {
        ensureInitialized(context)
        return writeGpxFileLocked(context.applicationContext)
    }

    @Synchronized
    fun getGpxFileName(): String {
        val safe = GeoUtils.sanitizeFileName(name.ifBlank { "LiveTrack" })
        return "${safe}_LiveTrack.gpx"
    }

    @Synchronized
    fun toUiStateJson(context: Context): JSONObject {
        ensureInitialized(context)
        val appCtx = context.applicationContext
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryIgnored = pm.isIgnoringBatteryOptimizations(appCtx.packageName)

        val hasFine = ContextCompat.checkSelfPermission(
            appCtx, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val hasBg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(
                appCtx, Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val hasNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appCtx, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val root = JSONObject()
        root.put("isRecording", isRecording)
        root.put("nextRecordInMs", nextRecordInMs)
        root.put("gpsStatus", gpsStatus)
        root.put("syncStatus", syncStatus)
        root.put("lastError", lastError)

        val perms = JSONObject()
        perms.put("batteryOptimizationIgnored", batteryIgnored)
        perms.put("fineLocation", hasFine)
        perms.put("backgroundLocation", hasBg)
        perms.put("notifications", hasNotif)
        perms.put("needsBgPermissionOption", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        root.put("permissions", perms)

        val cfg = JSONObject()
        cfg.put("name", name)
        cfg.put("bib", bib)
        cfg.put("color", color)
        cfg.put("serverUrl", serverUrl)
        cfg.put("trackerId", trackerId)
        cfg.put("simMode", simMode)
        root.put("config", cfg)

        val stats = JSONObject()
        stats.put("distanceKm", distanceKm)
        stats.put("elevationGainM", elevationGainM)
        stats.put("currentSpeedKmh", currentSpeedKmh)
        stats.put("pointCount", points.size)
        stats.put("pendingCount", pendingPoints.size)
        stats.put("gpxFileName", getGpxFileName())
        val lastPt = points.lastOrNull()
        if (lastPt?.ele != null) {
            stats.put("currentEleM", lastPt.ele)
        } else {
            stats.put("currentEleM", JSONObject.NULL)
        }
        root.put("stats", stats)

        val ptsArr = JSONArray()
        val startIdx = (points.size - 2500).coerceAtLeast(0)
        for (i in startIdx until points.size) {
            ptsArr.put(points[i].toJson())
        }
        root.put("points", ptsArr)

        return root
    }

    private fun persistPrefsLocked(appCtx: Context) {
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("name", name)
            .putString("bib", bib)
            .putString("color", color)
            .putString("serverUrl", serverUrl)
            .putString("trackerId", trackerId)
            .putString("trackerToken", trackerToken)
            .putBoolean("simMode", simMode)
            .apply()
    }

    private fun persistStateLocked(appCtx: Context) {
        try {
            val obj = JSONObject()
            obj.put("createdAt", createdAt)
            obj.put("updatedAt", updatedAt)
            obj.put("distanceKm", distanceKm)
            obj.put("elevationGainM", elevationGainM)
            obj.put("currentSpeedKmh", currentSpeedKmh)

            val ptsArr = JSONArray()
            for (p in points) ptsArr.put(p.toJson())
            obj.put("points", ptsArr)

            val pendArr = JSONArray()
            for (p in pendingPoints) pendArr.put(p.toJson())
            obj.put("pendingPoints", pendArr)

            val tmpFile = File(appCtx.filesDir, "$STATE_FILENAME.tmp")
            val finalFile = File(appCtx.filesDir, STATE_FILENAME)
            tmpFile.writeText(obj.toString(), Charsets.UTF_8)
            if (!tmpFile.renameTo(finalFile)) {
                finalFile.writeText(obj.toString(), Charsets.UTF_8)
                tmpFile.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun writeGpxFileLocked(appCtx: Context): File {
        val gpxDir = File(appCtx.filesDir, "gpx")
        if (!gpxDir.exists()) gpxDir.mkdirs()
        val file = File(gpxDir, getGpxFileName())
        try {
            val xml = GpxBuilder.buildGpxXml(
                name = name.ifBlank { "Teilnehmer" },
                bib = bib,
                createdAt = createdAt,
                distanceKm = distanceKm,
                points = points
            )
            file.writeText(xml, Charsets.UTF_8)
        } catch (_: Exception) {
        }
        return file
    }
}
