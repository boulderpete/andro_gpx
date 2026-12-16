package com.livetrack.gpx

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class GpsTrackingService : Service() {

    companion object {
        const val ACTION_START = "com.livetrack.gpx.ACTION_START"
        const val ACTION_PAUSE = "com.livetrack.gpx.ACTION_PAUSE"

        private const val CHANNEL_ID = "livetrack_standby_gps_channel"
        private const val NOTIFICATION_ID = 4201
        private const val GPX_INTERVAL_MS = 10_000L
        private const val TICK_MS = 1_000L
    }

    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var locationManager: LocationManager? = null

    private var latestLocation: Location? = null
    private var lastGpsProviderFixElapsed: Long = 0L
    private var firstFixRecorded: Boolean = false
    private var nextRecordElapsedMs: Long = 0L

    // Simulator fields (works in Standby too for testing)
    private var simLat: Double = 50.1109
    private var simLon: Double = 8.6821
    private var simEle: Double = 215.0
    private var simHeading: Double = Random.nextDouble() * Math.PI * 2.0

    private val gpsLocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleIncomingLocation(location, isHardwareGps = true)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private val fallbackLocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            // Prefer hardware GPS satellite fix if one arrived within the last 15 seconds
            val sinceGps = SystemClock.elapsedRealtime() - lastGpsProviderFixElapsed
            if (lastGpsProviderFixElapsed == 0L || sinceGps > 15_000L) {
                handleIncomingLocation(location, isHardwareGps = false)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!TrackStore.isRecording) return

            ensureWakeLockHeld()

            val nowElapsed = SystemClock.elapsedRealtime()
            val remaining = (nextRecordElapsedMs - nowElapsed).coerceAtLeast(0L)
            TrackStore.nextRecordInMs = remaining

            if (nowElapsed >= nextRecordElapsedMs) {
                nextRecordElapsedMs = nowElapsed + GPX_INTERVAL_MS
                TrackStore.nextRecordInMs = GPX_INTERVAL_MS
                recordTenSecondPoint()
            }

            workerHandler?.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        TrackStore.ensureInitialized(applicationContext)
        createNotificationChannel()

        val thread = HandlerThread("LiveTrackStandbyGpsThread")
        thread.start()
        workerThread = thread
        workerHandler = Handler(thread.looper)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> {
                stopStandbyRecording()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                startStandbyRecording()
                return START_STICKY
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopStandbyRecording()
        workerThread?.quitSafely()
        workerThread = null
        workerHandler = null
        super.onDestroy()
    }

    private fun startStandbyRecording() {
        TrackStore.ensureInitialized(applicationContext)
        TrackStore.lastError = ""

        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (secEx: SecurityException) {
            TrackStore.isRecording = false
            TrackStore.lastError = "Standort-Berechtigung fehlt fuer den Standby-Dienst."
            stopSelf()
            return
        }

        if (TrackStore.isRecording) {
            return
        }

        TrackStore.isRecording = true
        firstFixRecorded = false
        ensureWakeLockHeld()

        val cfg = TrackStore.getConfig(applicationContext)
        ServerSyncManager.registerAsync(applicationContext)

        workerHandler?.post {
            workerHandler?.removeCallbacks(tickRunnable)
            if (cfg.simMode) {
                TrackStore.gpsStatus = "SIM-GPS aktiv (±4m • Standby)"
                stepAndRecordSimulatedPoint()
                nextRecordElapsedMs = SystemClock.elapsedRealtime() + GPX_INTERVAL_MS
            } else {
                registerHardwareGpsUpdates()
                nextRecordElapsedMs = SystemClock.elapsedRealtime() + GPX_INTERVAL_MS
            }
            TrackStore.nextRecordInMs = GPX_INTERVAL_MS
            workerHandler?.postDelayed(tickRunnable, TICK_MS)
        }
    }

    private fun stopStandbyRecording() {
        val wasRecording = TrackStore.isRecording
        TrackStore.isRecording = false
        TrackStore.nextRecordInMs = GPX_INTERVAL_MS
        TrackStore.gpsStatus = "Tracking pausiert"

        workerHandler?.removeCallbacksAndMessages(null)
        unregisterLocationUpdates()
        releaseWakeLock()

        if (wasRecording) {
            ServerSyncManager.updateStatusAsync(applicationContext, "paused")
        }

        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
    }

    private fun registerHardwareGpsUpdates() {
        val lm = locationManager ?: return
        val hasFine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasFine && !hasCoarse) {
            TrackStore.lastError = "Keine GPS-Berechtigung erteilt."
            return
        }

        unregisterLocationUpdates()
        val looper = workerThread?.looper ?: mainLooper
        var anyProviderEnabled = false

        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                anyProviderEnabled = true
                // Continuous 2s hardware polling prevents GNSS chip sleep in deep Android Standby
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    2000L,
                    0f,
                    gpsLocationListener,
                    looper
                )
            }
        } catch (_: Exception) {
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                if (lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) {
                    anyProviderEnabled = true
                    lm.requestLocationUpdates(
                        LocationManager.FUSED_PROVIDER,
                        2500L,
                        0f,
                        fallbackLocationListener,
                        looper
                    )
                }
            } catch (_: Exception) {
            }
        }

        try {
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                anyProviderEnabled = true
                lm.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    5000L,
                    0f,
                    fallbackLocationListener,
                    looper
                )
            }
        } catch (_: Exception) {
        }

        if (!anyProviderEnabled) {
            TrackStore.gpsStatus = "Bitte GPS am Smartphone einschalten!"
            TrackStore.lastError = "Standortdienste (GPS) sind auf dem Smartphone deaktiviert."
        } else {
            TrackStore.gpsStatus = "Suche GPS-Satelliten (Standby aktiv)..."
        }
    }

    private fun unregisterLocationUpdates() {
        try {
            locationManager?.removeUpdates(gpsLocationListener)
        } catch (_: Exception) {
        }
        try {
            locationManager?.removeUpdates(fallbackLocationListener)
        } catch (_: Exception) {
        }
    }

    private fun handleIncomingLocation(location: Location, isHardwareGps: Boolean) {
        if (!TrackStore.isRecording) return
        if (TrackStore.getConfig(applicationContext).simMode) return

        latestLocation = location
        if (isHardwareGps) {
            lastGpsProviderFixElapsed = SystemClock.elapsedRealtime()
        }

        val accText = if (location.hasAccuracy()) "±${location.accuracy.roundToInt()}m" else "aktiv"
        val srcText = if (isHardwareGps) "GPS" else "Netz-GPS"
        TrackStore.gpsStatus = "$srcText $accText (Standby)"
        TrackStore.lastError = ""

        if (!firstFixRecorded) {
            firstFixRecorded = true
            saveLocationAsGpxPoint(location)
            nextRecordElapsedMs = SystemClock.elapsedRealtime() + GPX_INTERVAL_MS
            TrackStore.nextRecordInMs = GPX_INTERVAL_MS
        }
    }

    private fun recordTenSecondPoint() {
        val cfg = TrackStore.getConfig(applicationContext)
        if (cfg.simMode) {
            TrackStore.gpsStatus = "SIM-GPS aktiv (±4m • Standby)"
            stepAndRecordSimulatedPoint()
            return
        }

        var loc = latestLocation
        if (loc == null) {
            loc = tryGetFreshLastKnownLocation()
            if (loc != null) {
                latestLocation = loc
            }
        }

        if (loc != null) {
            firstFixRecorded = true
            saveLocationAsGpxPoint(loc)
        }
    }

    private fun tryGetFreshLastKnownLocation(): Location? {
        val lm = locationManager ?: return null
        return try {
            val gpsLoc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            val netLoc = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            val candidate = when {
                gpsLoc != null && netLoc != null -> if (gpsLoc.time >= netLoc.time) gpsLoc else netLoc
                gpsLoc != null -> gpsLoc
                else -> netLoc
            }
            if (candidate != null && (System.currentTimeMillis() - candidate.time) < 45_000L) {
                candidate
            } else {
                null
            }
        } catch (_: SecurityException) {
            null
        }
    }

    private fun stepAndRecordSimulatedPoint() {
        simHeading += (Random.nextDouble() - 0.48) * 0.45
        val speedMs = 3.4 + Random.nextDouble() * 1.4
        val distM = speedMs * 10.0
        val dLat = (distM * cos(simHeading)) / 111320.0
        val dLon = (distM * sin(simHeading)) / (111320.0 * cos(Math.toRadians(simLat)))

        simLat += dLat
        simLon += dLon
        simEle = (simEle + (Random.nextDouble() - 0.46) * 4.5).coerceAtLeast(80.0)

        val pt = TrackPoint(
            lat = simLat,
            lon = simLon,
            ele = simEle,
            acc = 4.2,
            speed = speedMs,
            time = System.currentTimeMillis()
        )
        TrackStore.appendPoint(applicationContext, pt)
        ServerSyncManager.syncPendingAsync(applicationContext)
        refreshNotification()
    }

    private fun saveLocationAsGpxPoint(loc: Location) {
        val pt = TrackPoint(
            lat = loc.latitude,
            lon = loc.longitude,
            ele = if (loc.hasAltitude()) loc.altitude else null,
            acc = if (loc.hasAccuracy()) loc.accuracy.toDouble() else null,
            speed = if (loc.hasSpeed()) loc.speed.toDouble() else null,
            time = System.currentTimeMillis()
        )
        TrackStore.appendPoint(applicationContext, pt)
        ServerSyncManager.syncPendingAsync(applicationContext)
        refreshNotification()
    }

    private fun ensureWakeLockHeld() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "LiveTrackGPX::StandbyGpsWakeLock"
                ).apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld != true) {
                wakeLock?.acquire(24 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "LiveTrack GPX Standby-Aufzeichnung",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Haelt die 10-Sekunden GPS- und GPX-Aufzeichnung im Smartphone-Standby aktiv"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val (distKm, speedKmh, ptsCount) = TrackStore.getStatsSummary(applicationContext)
        val distStr = String.format(Locale.GERMANY, "%.2f km", distKm)
        val speedStr = String.format(Locale.GERMANY, "%.1f km/h", speedKmh)

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseIntent = Intent(this, GpsTrackingService::class.java).apply {
            action = ACTION_PAUSE
        }
        val pausePending = PendingIntent.getService(
            this,
            101,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val contentText = "$distStr • $speedStr • $ptsCount GPX-Pkt. (alle 10s)"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_gps_notification)
            .setContentTitle("LiveTrack GPX • Standby aktiv")
            .setContentText(contentText)
            .setSubText(TrackStore.gpsStatus)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                R.drawable.ic_gps_notification,
                "Pausieren",
                pausePending
            )
            .build()
    }

    private fun refreshNotification() {
        if (!TrackStore.isRecording) return
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildNotification())
        } catch (_: Exception) {
        }
    }
}
