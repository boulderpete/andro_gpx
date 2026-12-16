package com.livetrack.gpx

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val uiHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private var pendingStartAfterPermission = false
    private var pendingExportXml: String? = null
    @Volatile private var latestRemoteTrackersJson: String = "[]"

    private val foregroundPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        val hasFine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (pendingStartAfterPermission) {
            pendingStartAfterPermission = false
            if (hasFine || hasCoarse) {
                startGpsServiceInternal()
            } else {
                TrackStore.lastError = "Bitte erlaube den Standortzugriff, damit das GPS-Tracking starten kann."
                Toast.makeText(
                    this,
                    "Standort-Berechtigung wird fuer GPS benoetigt.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        notifyWebViewTick()
    }

    private val backgroundPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            Toast.makeText(
                this,
                "Hintergrund-Standort ('Immer zulassen') aktiviert!",
                Toast.LENGTH_SHORT
            ).show()
        }
        notifyWebViewTick()
    }

    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/gpx+xml")
    ) { uri ->
        val xml = pendingExportXml
        pendingExportXml = null
        if (uri != null && xml != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(xml.toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(this, "GPX-Datei erfolgreich gespeichert!", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Fehler beim Speichern: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val uiTickRunnable = object : Runnable {
        override fun run() {
            notifyWebViewTick()
            uiHandler.postDelayed(this, 500L)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TrackStore.ensureInitialized(applicationContext)

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0B1120"))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = true
                cacheMode = WebSettings.LOAD_DEFAULT
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            }
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        }

        setContentView(webView)
        webView.loadUrl("file:///android_asset/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        uiHandler.removeCallbacks(uiTickRunnable)
        uiHandler.post(uiTickRunnable)
    }

    override fun onPause() {
        // Im Standby pausiert die WebView komplett (0% Akkuverbrauch fuer UI),
        // waehrend der GpsTrackingService im Hintergrund alle 10s weiter aufzeichnet!
        uiHandler.removeCallbacks(uiTickRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun notifyWebViewTick() {
        webView.evaluateJavascript("window.onNativeTick && window.onNativeTick();", null)
    }

    private fun requestPermissionsAndStart() {
        val hasFine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val needsNotif = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    this, Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED

        if (!hasFine || needsNotif) {
            pendingStartAfterPermission = true
            val perms = ArrayList<String>()
            perms.add(Manifest.permission.ACCESS_FINE_LOCATION)
            perms.add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            foregroundPermLauncher.launch(perms.toTypedArray())
        } else {
            startGpsServiceInternal()
        }
    }

    private fun startGpsServiceInternal() {
        val serviceIntent = Intent(this, GpsTrackingService::class.java).apply {
            action = GpsTrackingService.ACTION_START
        }
        ContextCompat.startForegroundService(this, serviceIntent)
        notifyWebViewTick()
    }

    private fun pauseGpsServiceInternal() {
        val serviceIntent = Intent(this, GpsTrackingService::class.java).apply {
            action = GpsTrackingService.ACTION_PAUSE
        }
        startService(serviceIntent)
        notifyWebViewTick()
    }

    inner class AndroidBridge {

        @JavascriptInterface
        fun getStateJson(): String {
            return TrackStore.toUiStateJson(applicationContext).toString()
        }

        @JavascriptInterface
        fun getGpxXml(): String {
            return TrackStore.buildFullGpxXml(applicationContext)
        }

        @JavascriptInterface
        fun getRemoteTrackersJson(): String {
            return latestRemoteTrackersJson
        }

        @JavascriptInterface
        fun refreshRemoteTrackers() {
            ioExecutor.execute {
                latestRemoteTrackersJson = ServerSyncManager.fetchRemoteTrackersSync(applicationContext)
                uiHandler.post {
                    webView.evaluateJavascript(
                        "window.onRemoteTrackersUpdated && window.onRemoteTrackersUpdated();",
                        null
                    )
                }
            }
        }

        @JavascriptInterface
        fun saveProfile(
            name: String,
            bib: String,
            color: String,
            serverUrl: String,
            simMode: Boolean
        ): String {
            TrackStore.saveProfile(applicationContext, name, bib, color, serverUrl, simMode)
            if (serverUrl.isNotBlank() && name.isNotBlank()) {
                ServerSyncManager.registerAsync(applicationContext)
            }
            return TrackStore.toUiStateJson(applicationContext).toString()
        }

        @JavascriptInterface
        fun startTracking(
            name: String,
            bib: String,
            color: String,
            serverUrl: String,
            simMode: Boolean
        ) {
            TrackStore.saveProfile(applicationContext, name, bib, color, serverUrl, simMode)
            uiHandler.post {
                requestPermissionsAndStart()
            }
        }

        @JavascriptInterface
        fun pauseTracking() {
            uiHandler.post {
                pauseGpsServiceInternal()
            }
        }

        @JavascriptInterface
        fun resetTrack() {
            TrackStore.resetTrack(applicationContext)
            ServerSyncManager.resetRemoteAsync(applicationContext)
            uiHandler.post {
                Toast.makeText(this@MainActivity, "Track & GPX zurueckgesetzt", Toast.LENGTH_SHORT).show()
                notifyWebViewTick()
            }
        }

        @JavascriptInterface
        @SuppressLint("BatteryLife")
        fun requestIgnoreBatteryOptimizations() {
            uiHandler.post {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    } catch (_: Exception) {
                    }
                }
            }
        }

        @JavascriptInterface
        fun requestBackgroundLocation() {
            uiHandler.post {
                val hasFine = ContextCompat.checkSelfPermission(
                    this@MainActivity, Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED

                if (!hasFine) {
                    foregroundPermLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    )
                    return@post
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    backgroundPermLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                }
            }
        }

        @JavascriptInterface
        fun saveGpxToDownloads() {
            uiHandler.post {
                val xml = TrackStore.buildFullGpxXml(applicationContext)
                val cfg = TrackStore.getConfig(applicationContext)
                val safeName = GeoUtils.sanitizeFileName(cfg.name.ifBlank { "LiveTrack" })
                val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                val fileName = "${safeName}_$stamp.gpx"

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    try {
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                            put(MediaStore.Downloads.MIME_TYPE, "application/gpx+xml")
                            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                            put(MediaStore.Downloads.IS_PENDING, 1)
                        }
                        val resolver = contentResolver
                        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        if (uri != null) {
                            resolver.openOutputStream(uri)?.use { out ->
                                out.write(xml.toByteArray(Charsets.UTF_8))
                            }
                            values.clear()
                            values.put(MediaStore.Downloads.IS_PENDING, 0)
                            resolver.update(uri, values, null, null)
                            Toast.makeText(
                                this@MainActivity,
                                "GPX gespeichert: Downloads/$fileName",
                                Toast.LENGTH_LONG
                            ).show()
                        } else {
                            pendingExportXml = xml
                            createDocumentLauncher.launch(fileName)
                        }
                    } catch (_: Exception) {
                        pendingExportXml = xml
                        createDocumentLauncher.launch(fileName)
                    }
                } else {
                    pendingExportXml = xml
                    createDocumentLauncher.launch(fileName)
                }
            }
        }

        @JavascriptInterface
        fun shareGpxFile() {
            uiHandler.post {
                try {
                    val gpxFile = TrackStore.getGpxFile(applicationContext)
                    val uri = FileProvider.getUriForFile(
                        this@MainActivity,
                        "${packageName}.fileprovider",
                        gpxFile
                    )
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/gpx+xml"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "LiveTrack GPX Datei (${gpxFile.name})")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(shareIntent, "GPX-Datei teilen"))
                } catch (e: Exception) {
                    Toast.makeText(
                        this@MainActivity,
                        "Teilen fehlgeschlagen: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        @JavascriptInterface
        fun openWebsiteInBrowser() {
            uiHandler.post {
                val url = TrackStore.getConfig(applicationContext).serverUrl
                if (url.isBlank()) {
                    Toast.makeText(
                        this@MainActivity,
                        "Bitte zuerst deine Render.com Website-URL eintragen.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@post
                }
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "Ungueltige URL: $url", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
