package com.livetrack.gpx

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object ServerSyncManager {
    private val executor = Executors.newSingleThreadExecutor()

    fun normalizeServerUrl(raw: String): String {
        var s = raw.trim()
        if (s.isBlank()) return ""
        while (s.endsWith("/")) {
            s = s.dropLast(1)
        }
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            s = "https://$s"
        }
        return s
    }

    fun registerAsync(context: Context) {
        val appCtx = context.applicationContext
        executor.execute {
            ensureRegisteredSync(appCtx)
            syncPendingSync(appCtx)
        }
    }

    fun syncPendingAsync(context: Context) {
        val appCtx = context.applicationContext
        executor.execute {
            syncPendingSync(appCtx)
        }
    }

    fun updateStatusAsync(context: Context, status: String) {
        val appCtx = context.applicationContext
        executor.execute {
            val cfg = TrackStore.getConfig(appCtx)
            if (cfg.serverUrl.isBlank() || cfg.trackerId.isBlank() || cfg.trackerToken.isBlank()) return@execute
            val body = JSONObject().apply {
                put("token", cfg.trackerToken)
                put("status", status)
            }
            httpRequest("${cfg.serverUrl}/api/trackers/${cfg.trackerId}/status", "POST", body.toString())
        }
    }

    fun resetRemoteAsync(context: Context) {
        val appCtx = context.applicationContext
        executor.execute {
            val cfg = TrackStore.getConfig(appCtx)
            if (cfg.serverUrl.isBlank() || cfg.trackerId.isBlank() || cfg.trackerToken.isBlank()) return@execute
            val body = JSONObject().apply {
                put("token", cfg.trackerToken)
            }
            httpRequest("${cfg.serverUrl}/api/trackers/${cfg.trackerId}/reset", "POST", body.toString())
        }
    }

    fun fetchRemoteTrackersSync(context: Context): String {
        val cfg = TrackStore.getConfig(context.applicationContext)
        if (cfg.serverUrl.isBlank()) return "[]"
        val res = httpRequest("${cfg.serverUrl}/api/trackers", "GET", null, timeoutMs = 12000)
        if (res.code in 200..299 && res.body.isNotBlank()) {
            try {
                val obj = JSONObject(res.body)
                val arr = obj.optJSONArray("trackers")
                if (arr != null) return arr.toString()
            } catch (_: Exception) {
            }
        }
        return "[]"
    }

    private fun ensureRegisteredSync(appCtx: Context): Boolean {
        val cfg = TrackStore.getConfig(appCtx)
        if (cfg.serverUrl.isBlank()) {
            TrackStore.syncStatus = "Lokal auf Smartphone (keine Server-URL)"
            return false
        }
        if (cfg.name.isBlank()) {
            TrackStore.syncStatus = "Bitte Namen eingeben fuer Website-Sync"
            return false
        }

        val payload = JSONObject().apply {
            if (cfg.trackerId.isNotBlank() && cfg.trackerToken.isNotBlank()) {
                put("id", cfg.trackerId)
                put("token", cfg.trackerToken)
            }
            put("name", cfg.name)
            put("bib", cfg.bib)
            put("color", cfg.color)
        }

        val res = httpRequest("${cfg.serverUrl}/api/trackers", "POST", payload.toString())
        if (res.code in 200..299) {
            try {
                val json = JSONObject(res.body)
                val trackerObj = json.getJSONObject("tracker")
                val id = trackerObj.getString("id")
                val token = json.getString("token")
                TrackStore.setRemoteCredentials(appCtx, id, token)
                TrackStore.syncStatus = "Mit Website verbunden"
                return true
            } catch (_: Exception) {
                TrackStore.syncStatus = "Ungueltige Server-Antwort"
                return false
            }
        } else {
            TrackStore.syncStatus = if (res.code == -1) {
                "Server weckt auf / Funkloch-Puffer aktiv"
            } else {
                "Server-Fehler (HTTP ${res.code})"
            }
            return false
        }
    }

    private fun syncPendingSync(appCtx: Context) {
        var cfg = TrackStore.getConfig(appCtx)
        if (cfg.serverUrl.isBlank()) {
            TrackStore.syncStatus = "Lokal gespeichert (Offline-GPX)"
            return
        }

        if (cfg.trackerId.isBlank() || cfg.trackerToken.isBlank()) {
            if (!ensureRegisteredSync(appCtx)) return
            cfg = TrackStore.getConfig(appCtx)
        }

        val pending = TrackStore.getPendingPoints(appCtx)
        if (pending.isEmpty()) {
            TrackStore.syncStatus = "LIVE mit Website synchronisiert"
            return
        }

        val batch = pending.take(200)
        val ptsArray = JSONArray()
        val uploadedTimes = HashSet<Long>()
        for (pt in batch) {
            ptsArray.put(pt.toJson())
            uploadedTimes.add(pt.time)
        }

        val payload = JSONObject().apply {
            put("token", cfg.trackerToken)
            put("points", ptsArray)
        }

        val res = httpRequest(
            "${cfg.serverUrl}/api/trackers/${cfg.trackerId}/points",
            "POST",
            payload.toString()
        )

        when {
            res.code in 200..299 -> {
                TrackStore.markPointsSynced(appCtx, uploadedTimes)
                val remaining = TrackStore.getPendingPoints(appCtx).size
                TrackStore.syncStatus = if (remaining == 0) {
                    "LIVE auf Website synchronisiert"
                } else {
                    "Synchronisiere Restpuffer ($remaining Pkt.)..."
                }
                if (remaining > 0) {
                    syncPendingSync(appCtx)
                }
            }
            res.code == 404 || res.code == 403 -> {
                // Render Free-Tier Neustart erkannt: Automatisch neu anmelden & gesamten Track wiederherstellen
                TrackStore.clearRemoteCredentials(appCtx)
                TrackStore.enqueueAllPointsForResync(appCtx)
                if (ensureRegisteredSync(appCtx)) {
                    syncPendingSync(appCtx)
                }
            }
            else -> {
                TrackStore.syncStatus = "Funkloch-Puffer (${pending.size} Pkt. lokal gesichert)"
            }
        }
    }

    private data class HttpResult(val code: Int, val body: String)

    private fun httpRequest(
        urlStr: String,
        method: String,
        jsonBody: String?,
        timeoutMs: Int = 25000
    ): HttpResult {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlStr)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("Accept", "application/json")
                if (jsonBody != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }

            if (jsonBody != null) {
                val bytes = jsonBody.toByteArray(Charsets.UTF_8)
                conn.outputStream.use { out ->
                    out.write(bytes)
                    out.flush()
                }
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else {
                ""
            }
            HttpResult(code, responseText)
        } catch (_: Exception) {
            HttpResult(-1, "")
        } finally {
            conn?.disconnect()
        }
    }
}
