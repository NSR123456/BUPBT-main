package com.example.tacker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.location.Location
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.TaskStackBuilder
import androidx.preference.PreferenceManager
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Foreground service for GPS tracking.
 * 
 * This is the SINGLE SOURCE OF TRUTH for all location updates.
 * - Uses LocationFilter for noise elimination and stationary detection
 * - Reads configuration from SharedPreferences (tracking settings)
 * - Adds filtered points to TrackingSession (for GPX saving)
 * - Uploads to Supabase only for named routes (not custom tracking)
 * - TrackingFragment reads from TrackingSession (no duplicate tracking)
 * - Uses a dedicated background thread for uploads to survive Doze mode
 */
class TrackingService : Service() {

    companion object {
        const val CHANNEL_ID = "tracking_channel_01"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.example.tacker.action.STOP_TRACKING"
        const val EXTRA_OPEN_TRACKING = "open_tracking"
        const val CUSTOM_ROUTE_NAME = "Custom tracking"
        private const val TAG = "TrackingService"
        
        // Preference keys (matching settings_tracking.xml)
        private const val KEY_INTERVAL = "pref_track_interval_seconds"
        private const val KEY_MIN_ACCURACY = "pref_track_min_accuracy"
        private const val KEY_MIN_DISTANCE = "pref_track_min_distance"
        private const val KEY_MAX_SPEED = "pref_track_max_speed"
        private const val KEY_SKIP_STATIONARY = "pref_track_skip_stationary"
        private const val KEY_STATIONARY_THRESHOLD = "pref_track_stationary_threshold"
        private const val KEY_UPLOAD_INTERVAL = "pref_track_upload_interval"
        private const val KEY_UPLOAD_MIN_DISTANCE = "pref_track_upload_min_distance"
        
        private const val UPLOAD_RETRY_INTERVAL_MS = 10_000L  // Retry pending uploads every 10 seconds
        private const val HEARTBEAT_INTERVAL_MS = 2 * 60 * 1000L  // Force upload every 2 minutes
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var currentRouteId: String? = null
    private var isDriver: Boolean = false
    private var isCustomTracking: Boolean = false
    
    // Separate filters for local (GPX) and server uploads
    private lateinit var localFilter: LocationFilter
    private lateinit var uploadFilter: LocationFilter
    
    // Upload tracking
    private var lastUploadedLocation: Location? = null
    @Volatile private var lastUploadTime: Long = 0L  // Time of last SUCCESSFUL upload
    @Volatile private var lastQueuedTime: Long = 0L  // Time of last queue (to prevent duplicate queuing)
    private var uploadIntervalMs: Long = 5000L
    private var uploadMinDistance: Float = 10f
    @Volatile private var lastKnownLocation: Location? = null  // For heartbeat uploads
    private val heartbeatLock = Any()  // Prevent duplicate heartbeat uploads
    
    // Pending upload queue for background resilience
    private val pendingUploads = ConcurrentLinkedQueue<PendingUpload>()
    private var uploadHandlerThread: HandlerThread? = null
    private var uploadHandler: Handler? = null
    
    data class PendingUpload(
        val lat: Double,
        val lon: Double,
        val timestamp: Long,
        var retryCount: Int = 0
    )
    
    // Wake lock for background operation
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    
    // Notification update handler
    private val notifHandler = Handler(Looper.getMainLooper())
    private val notifTicker = object : Runnable {
        override fun run() {
            val snapshot = TrackingSession.snapshot()
            if (snapshot.isNotEmpty()) {
                updateNotification(snapshot.last())
            }
            notifHandler.postDelayed(this, 1000L)
        }
    }
    
    // Upload processor - uses coroutines for proper async handling
    private val uploadProcessor = object : Runnable {
        override fun run() {
            // Only process pending uploads here - heartbeat is handled by heartbeatTicker
            serviceScope.launch {
                processPendingUploadsAsync()
            }
            uploadHandler?.postDelayed(this, UPLOAD_RETRY_INTERVAL_MS)
        }
    }
    
    // Heartbeat timer - forces upload every 2 minutes even when stationary
    // This is the ONLY place that should trigger heartbeat checks
    private val heartbeatHandler = Handler(Looper.getMainLooper())
    private val heartbeatTicker = object : Runnable {
        override fun run() {
            checkHeartbeatUpload()
            heartbeatHandler.postDelayed(this, 30_000L)  // Check every 30 seconds
        }
    }
    
    // Session refresh timer - proactively refresh auth token every 30 minutes
    private val sessionRefreshHandler = Handler(Looper.getMainLooper())
    private val sessionRefreshTicker = object : Runnable {
        override fun run() {
            refreshSessionProactively()
            sessionRefreshHandler.postDelayed(this, 30 * 60 * 1000L)  // Every 30 minutes
        }
    }
    
    private fun refreshSessionProactively() {
        if (!shouldAttemptUpload()) return
        
        serviceScope.launch {
            try {
                val refreshed = DBUtils.refreshCurrentSession(this@TrackingService)
                if (refreshed) {
                    Log.d(TAG, "Proactive session refresh successful")
                } else {
                    Log.w(TAG, "Proactive session refresh failed - will retry on next upload")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Proactive session refresh error: ${e.message}")
            }
        }
    }

    private val fusedClient by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            val copy = Location(loc).apply { if (time == 0L) time = System.currentTimeMillis() }
            
            // Process location through the unified filter
            processLocation(copy)
        }
    }
    
    /**
     * Central location processing - SINGLE SOURCE OF TRUTH
     */
    private fun processLocation(rawLocation: Location) {
        // Always store the last known location for heartbeat uploads
        lastKnownLocation = rawLocation
        
        // Filter for local GPX recording
        val gpxResult = localFilter.filter(rawLocation)
        
        if (gpxResult.accepted && gpxResult.location != null) {
            // Add to session only if it passes filtering
            TrackingSession.add(gpxResult.location)
            Log.d(TAG, "GPX point added: ${gpxResult.location.latitude}, ${gpxResult.location.longitude}")
        } else if (gpxResult.isStationary) {
            Log.d(TAG, "Stationary - skipping GPX point")
        }
        
        // Handle server upload separately (drivers on named routes only)
        if (shouldAttemptUpload()) {
            val uploadResult = uploadFilter.filter(rawLocation)
            if (uploadResult.accepted && uploadResult.location != null && canUploadNow(uploadResult.location)) {
                performUpload(uploadResult.location)
            }
        }
    }
    
    /**
     * Check if we need a heartbeat upload (every 2 minutes when stationary)
     * Called from both main thread and upload thread for reliability
     */
    private fun checkHeartbeatUpload() {
        synchronized(heartbeatLock) {
            if (!shouldAttemptUpload()) return
            
            val loc = lastKnownLocation ?: return
            
            val now = System.currentTimeMillis()
            
            // Use lastQueuedTime to prevent duplicate queuing within short period
            // Use lastUploadTime for the actual 2-minute heartbeat interval
            val timeSinceLastQueue = now - lastQueuedTime
            val timeSinceLastUpload = now - lastUploadTime
            val timeSinceStart = now - TrackingSession.startTime
            
            // Prevent queuing too frequently (at least 30 seconds between queues)
            if (lastQueuedTime > 0 && timeSinceLastQueue < 30_000L) {
                return  // Already queued recently, skip
            }
            
            // Force upload if: never uploaded OR 2+ minutes since last upload
            val shouldUpload = (lastUploadTime == 0L && TrackingSession.startTime > 0 && timeSinceStart > 10_000L) || 
                              (lastUploadTime > 0 && timeSinceLastUpload >= HEARTBEAT_INTERVAL_MS)
            
            if (shouldUpload) {
                Log.d(TAG, "Heartbeat UPLOADING - lastUpload: ${if (lastUploadTime == 0L) "never" else "${timeSinceLastUpload / 1000}s ago"}")
                performUpload(loc)
            }
        }
    }
    
    private fun shouldAttemptUpload(): Boolean {
        // Don't upload custom tracking
        if (isCustomTracking) return false
        // Must be a driver with valid route
        if (!isDriver || currentRouteId == null) return false
        return true
    }
    
    private fun canUploadNow(loc: Location): Boolean {
        val now = System.currentTimeMillis()
        val timeSinceLastUpload = now - lastUploadTime
        val timeSinceLastQueue = now - lastQueuedTime
        
        // Prevent queuing too frequently (at least 5 seconds between queues for movement-based uploads)
        if (lastQueuedTime > 0 && timeSinceLastQueue < 5000L) {
            return false
        }
        
        // First upload - allow immediately if we have a good fix
        if (lastUploadTime == 0L && lastQueuedTime == 0L) {
            Log.d(TAG, "First upload - accepting immediately")
            return true
        }
        
        // Don't check heartbeat here - that's handled by checkHeartbeatUpload()
        // This function is for movement-based uploads only
        
        // Rate limit by time since last successful upload
        if (timeSinceLastUpload < uploadIntervalMs) return false
        
        // Check displacement from last upload
        val lastLoc = lastUploadedLocation
        if (lastLoc != null) {
            val distance = lastLoc.distanceTo(loc)
            if (distance < uploadMinDistance) return false
        }
        
        // Check if stationary (use upload filter's detection)
        if (uploadFilter.isCurrentlyStationary()) {
            Log.d(TAG, "Stationary - skipping upload")
            return false
        }
        
        return true
    }
    
    private fun performUpload(loc: Location) {
        val rId = currentRouteId ?: return
        
        // Update queued time to prevent duplicate queuing
        lastQueuedTime = System.currentTimeMillis()
        
        // Only update location for displacement check, NOT the time
        // lastUploadTime is only set when upload actually succeeds
        lastUploadedLocation = loc
        
        // Limit queue size to prevent memory issues (keep last 50)
        while (pendingUploads.size >= 50) {
            pendingUploads.poll()  // Remove oldest
        }
        
        // Add to pending queue - will be processed by background thread
        pendingUploads.offer(PendingUpload(loc.latitude, loc.longitude, lastQueuedTime))
        TrackingSession.setPendingCount(pendingUploads.size)
        Log.d(TAG, "Queued location for upload: ${loc.latitude}, ${loc.longitude}, queue size: ${pendingUploads.size}")
    }
    
    /**
     * Process pending uploads using coroutines (proper async handling).
     * This runs periodically to ensure uploads happen even in Doze mode.
     */
    private suspend fun processPendingUploadsAsync() {
        if (isCustomTracking || currentRouteId == null) return
        
        val rId = currentRouteId ?: return
        val sId = TrackingSession.sessionId
        
        // Check network before processing
        if (!NetworkUtils.isNetworkAvailable()) {
            Log.w(TAG, "No network - deferring ${pendingUploads.size} uploads")
            return  // Don't dequeue, will retry when network is back
        }
        
        // First, check if SDK has a valid session
        var session = DBUtils.client.auth.currentSessionOrNull()
        
        if (session == null) {
            Log.w(TAG, "No SDK session - attempting to refresh...")
            val refreshed = DBUtils.refreshCurrentSession(this@TrackingService)
            if (refreshed) {
                session = DBUtils.client.auth.currentSessionOrNull()
                Log.d(TAG, "After refresh, session: ${session?.user?.id}, accessToken: ${session?.accessToken?.take(20)}...")
            } else {
                val restored = DBUtils.restoreSession(this@TrackingService)
                if (restored) {
                    session = DBUtils.client.auth.currentSessionOrNull()
                    Log.d(TAG, "After restore, session: ${session?.user?.id}")
                }
            }
        }
        
        // Get user ID from session or cache
        val uid = session?.user?.id ?: DBUtils.getCachedUserId(this@TrackingService)
        
        if (uid == null || session == null) {
            val pendingCount = pendingUploads.size
            Log.w(TAG, "No valid session - keeping $pendingCount items in queue (session=${session != null}, uid=$uid)")
            if (pendingCount >= 10) {
                ErrorLog.log(TAG, "Auth issue", "$pendingCount locations pending - session will restore when app opens")
            }
            return
        }
        
        val toProcess = mutableListOf<PendingUpload>()
        while (pendingUploads.isNotEmpty() && toProcess.size < 10) {
            pendingUploads.poll()?.let { toProcess.add(it) }
        }
        
        if (toProcess.isEmpty()) return
        
        Log.d(TAG, "Processing ${toProcess.size} pending uploads...")
        
        val userId = uid
        for (upload in toProcess) {
            try {
                TrackingSession.isUploading = true
                DBUtils.insertLiveLocation(
                    userId = userId,
                    routeId = rId,
                    sessionId = sId,
                    lat = upload.lat,
                    lon = upload.lon,
                    timestamp = upload.timestamp
                )
                // Only update lastUploadTime when upload actually succeeds
                lastUploadTime = System.currentTimeMillis()
                TrackingSession.recordUploadSuccess()
                TrackingSession.isUploading = false
                Log.d(TAG, "Uploaded: ${upload.lat}, ${upload.lon}")
            } catch (e: Exception) {
                TrackingSession.isUploading = false
                val errorMsg = e.message ?: ""
                Log.e(TAG, "Upload failed: $errorMsg")
                
                // Check if it's an auth error
                val isAuthError = errorMsg.contains("401") || 
                                 errorMsg.contains("JWT") ||
                                 errorMsg.contains("token") ||
                                 errorMsg.contains("auth", ignoreCase = true) ||
                                 errorMsg.contains("unauthorized", ignoreCase = true)
                
                if (isAuthError) {
                    Log.w(TAG, "Auth error detected - refreshing session...")
                    // Try to refresh session immediately (suspend function)
                    val refreshed = DBUtils.refreshCurrentSession(this@TrackingService)
                    if (!refreshed) {
                        DBUtils.restoreSession(this@TrackingService)
                    }
                }
                
                // Only log to error log if not auth error (to avoid spam)
                if (!isAuthError) {
                    ErrorLog.logException(TAG, "Upload failed", e)
                }
                
                // Re-queue if under retry limit
                if (upload.retryCount < 5) {
                    upload.retryCount++
                    pendingUploads.offer(upload)
                    Log.d(TAG, "Re-queued for retry ${upload.retryCount}")
                } else {
                    TrackingSession.recordUploadFailure()
                    ErrorLog.log(TAG, "Upload permanently failed", 
                        "Gave up after ${upload.retryCount} retries at ${upload.lat}, ${upload.lon}")
                }
            }
        }
        TrackingSession.setPendingCount(pendingUploads.size)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Mark session as ended in Supabase (only if not custom tracking)
            val sId = TrackingSession.sessionId
            if (sId.isNotEmpty() && !isCustomTracking && currentRouteId != null) {
                serviceScope.launch {
                    DBUtils.endLiveSession(sId)
                }
            }
            stopSelf()
            TrackingSession.clear()
            return START_NOT_STICKY
        }
        
        val routeName = intent?.getStringExtra("route_name") ?: "Tracking"
        
        // Check if this is custom tracking (should not be uploaded to DB)
        isCustomTracking = routeName == CUSTOM_ROUTE_NAME || 
                           routeName == "Custom tracking" || 
                           routeName == "Tracking"
        
        // Load settings from preferences
        loadSettings()
        
        TrackingSession.reset(routeName)
        TrackingSession.uploadEnabled = !isCustomTracking && RoleManager.isDriver(this)
        isDriver = RoleManager.isDriver(this)
        lastUploadedLocation = null
        lastUploadTime = 0L
        lastKnownLocation = null

        // Only fetch route ID for named routes
        if (!isCustomTracking && isDriver) {
            serviceScope.launch {
                // Ensure session is restored before trying to upload
                if (!DBUtils.isAuthenticated()) {
                    Log.d(TAG, "Restoring Supabase session...")
                    val restored = DBUtils.restoreSession(this@TrackingService)
                    if (!restored) {
                        Log.e(TAG, "Failed to restore session - uploads will fail!")
                        ErrorLog.log(TAG, "Session not restored", "User may need to re-login")
                    }
                }
                
                currentRouteId = DBUtils.getRouteId(routeName)
                if (currentRouteId == null) {
                    Log.w(TAG, "Route '$routeName' not found in database - treating as custom")
                    isCustomTracking = true
                    TrackingSession.uploadEnabled = false
                } else {
                    Log.d(TAG, "Tracking route '$routeName' with ID: $currentRouteId")
                    // Start heartbeat timer AFTER we have route ID
                    heartbeatHandler.post {
                        heartbeatHandler.postDelayed(heartbeatTicker, 30_000L)
                        Log.d(TAG, "Heartbeat timer started")
                    }
                    // Start session refresh timer to keep auth alive
                    sessionRefreshHandler.post {
                        sessionRefreshHandler.postDelayed(sessionRefreshTicker, 30 * 60 * 1000L)
                        Log.d(TAG, "Session refresh timer started")
                    }
                }
            }
        } else {
            currentRouteId = null
            Log.d(TAG, "Custom tracking - not uploading to database")
        }

        // Acquire wake lock for reliable background operation
        acquireWakeLock()
        
        // Start dedicated upload thread
        startUploadThread()
        
        startForeground(NOTIF_ID, buildNotification(routeName, "Starting..."))
        requestUpdates()
        
        // Start notification ticker for elapsed time updates
        notifHandler.postDelayed(notifTicker, 1000L)
        
        // Note: Heartbeat timer is started AFTER route ID is fetched (in the coroutine above)
        
        return START_STICKY
    }
    
    private fun startUploadThread() {
        if (uploadHandlerThread == null) {
            uploadHandlerThread = HandlerThread("UploadThread").apply {
                start()
            }
            uploadHandler = Handler(uploadHandlerThread!!.looper)
            uploadHandler?.post(uploadProcessor)
            Log.d(TAG, "Upload thread started")
        }
    }
    
    private fun stopUploadThread() {
        uploadHandler?.removeCallbacks(uploadProcessor)
        uploadHandlerThread?.quitSafely()
        uploadHandlerThread = null
        uploadHandler = null
        Log.d(TAG, "Upload thread stopped")
    }
    
    private fun loadSettings() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        
        // Local filter settings (for GPX recording)
        // Increased defaults to handle GPS drift better
        val minAccuracy = prefs.getString(KEY_MIN_ACCURACY, "20")?.toFloatOrNull() ?: 20f
        val minDistance = prefs.getString(KEY_MIN_DISTANCE, "10")?.toFloatOrNull() ?: 10f  // Was 5, now 10
        val maxSpeed = prefs.getString(KEY_MAX_SPEED, "35")?.toFloatOrNull() ?: 35f
        val skipStationary = prefs.getBoolean(KEY_SKIP_STATIONARY, true)
        val stationaryThreshold = prefs.getString(KEY_STATIONARY_THRESHOLD, "8")?.toFloatOrNull() ?: 8f  // Was 3, now 8
        
        localFilter = LocationFilter(
            minAccuracyMeters = minAccuracy,
            minDisplacementMeters = minDistance,
            maxSpeedMps = maxSpeed,
            stationaryThresholdMeters = stationaryThreshold,
            stationaryTimeMs = if (skipStationary) 30_000L else Long.MAX_VALUE
        )
        
        // Upload filter settings (for server - usually more lenient on rate, stricter on quality)
        uploadIntervalMs = (prefs.getString(KEY_UPLOAD_INTERVAL, "5")?.toLongOrNull() ?: 5L) * 1000L
        uploadMinDistance = prefs.getString(KEY_UPLOAD_MIN_DISTANCE, "10")?.toFloatOrNull() ?: 10f
        
        uploadFilter = LocationFilter(
            minAccuracyMeters = minAccuracy,  // Same accuracy requirement
            minDisplacementMeters = uploadMinDistance,
            maxSpeedMps = maxSpeed,
            stationaryThresholdMeters = stationaryThreshold,
            stationaryTimeMs = if (skipStationary) 30_000L else Long.MAX_VALUE
        )
        
        Log.d(TAG, "Settings loaded: accuracy=$minAccuracy, dist=$minDistance, speed=$maxSpeed, " +
                   "stationary=$skipStationary (${stationaryThreshold}m), " +
                   "upload=${uploadIntervalMs}ms/${uploadMinDistance}m")
    }

    private fun requestUpdates() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        val intervalSec = prefs.getString(KEY_INTERVAL, "3")?.toLongOrNull() ?: 3L
        val intervalMs = intervalSec * 1000L
        
        val request = LocationRequest.create().apply {
            interval = intervalMs
            fastestInterval = intervalMs
            smallestDisplacement = 0f  // We handle displacement in our filter
            priority = LocationRequest.PRIORITY_HIGH_ACCURACY
        }
        try {
            fusedClient.requestLocationUpdates(request, callback, mainLooper)
            Log.d(TAG, "Location updates started with ${intervalSec}s interval")
        } catch (e: SecurityException) {
            Log.e(TAG, "No location permission")
            ErrorLog.logException(TAG, "Location permission denied", e)
            stopSelf()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start location updates", e)
            ErrorLog.logException(TAG, "Location updates failed", e)
            stopSelf()
        }
    }
    
    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "Tacker::TrackingWakeLock"
            ).apply {
                acquire(10 * 60 * 60 * 1000L)  // 10 hours max
            }
            Log.d(TAG, "Wake lock acquired")
        }
        
        // Also acquire WiFi lock for background network operations
        if (wifiLock == null && !isCustomTracking) {
            try {
                val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                wifiLock = wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Tacker::TrackingWifiLock").apply {
                    acquire()
                }
                Log.d(TAG, "WiFi lock acquired")
            } catch (e: Exception) {
                Log.w(TAG, "Could not acquire WiFi lock", e)
            }
        }
    }
    
    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) {
                it.release()
                Log.d(TAG, "Wake lock released")
            }
        }
        wakeLock = null
        
        wifiLock?.let {
            if (it.isHeld) {
                it.release()
                Log.d(TAG, "WiFi lock released")
            }
        }
        wifiLock = null
    }

    private fun updateNotification(loc: Location) {
        val snapshot = TrackingSession.snapshot()
        val distance = computeDistance(snapshot)
        
        // Use TrackingSession.startTime for elapsed calculation
        val startTime = TrackingSession.startTime
        val elapsedSec = if (startTime > 0L) {
            (System.currentTimeMillis() - startTime) / 1000
        } else {
            0L
        }
        
        val mins = elapsedSec / 60
        val secs = elapsedSec % 60
        
        val title = TrackingSession.routeName.ifBlank { "Tracking" }
        
        // Simple status: is everything working for uploads?
        val uploadStatus = if (!isCustomTracking) {
            val hasNet = NetworkUtils.isNetworkAvailable()
            val pending = pendingUploads.size
            val uploaded = TrackingSession.uploadedCount.get()
            val failed = TrackingSession.failedCount.get()
            val isStationary = localFilter.isCurrentlyStationary()
            TrackingSession.setPendingCount(pending)
            
            when {
                !hasNet -> "⚠ No internet"
                failed > 0 && pending > 0 -> "⚠ Upload issues ($pending pending)"
                pending > 5 -> "⚠ Upload delayed ($pending pending)"
                isStationary && uploaded > 0 -> "✓ Stopped ($uploaded uploaded)"
                isStationary -> "✓ Stopped, waiting to move"
                uploaded > 0 -> "✓ Live ($uploaded uploaded)"
                else -> "✓ Ready to upload"
            }
        } else {
            "Local only"
        }
        
        val text = "${"%.2f km".format(distance / 1000)} • ${mins}m ${secs}s • $uploadStatus"
        
        val notif = buildNotification(title, text)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, notif)
    }

    private fun buildNotification(title: String, text: String): Notification {
        createChannel()
        val stopIntent = Intent(this, TrackingService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            2012,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val tapIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TRACKING, true)
        }
        val tapPending: PendingIntent = TaskStackBuilder.create(this).run {
            addNextIntentWithParentStack(tapIntent)
            getPendingIntent(2013, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)!!
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_poi_pin)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(tapPending)
            .setWhen(TrackingSession.startTime)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)  // Show on lock screen
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)  // Silent priority
            .setSilent(true)  // No sound on updates
            .setOnlyAlertOnce(true)  // Only alert on first show
            .addAction(
                NotificationCompat.Action.Builder(
                    0,
                    "Stop tracking",
                    stopPending
                ).build()
            )
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "GPS Tracking",
                    NotificationManager.IMPORTANCE_LOW  // Silent - no sound or vibration
                ).apply {
                    description = "Shows tracking status and progress"
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                    enableLights(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC  // Show on lock screen
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun computeDistance(points: List<Location>): Double {
        var d = 0.0
        for (i in 1 until points.size) {
            d += points[i - 1].distanceTo(points[i]).toDouble()
        }
        return d
    }

    override fun onDestroy() {
        notifHandler.removeCallbacks(notifTicker)
        heartbeatHandler.removeCallbacks(heartbeatTicker)
        sessionRefreshHandler.removeCallbacks(sessionRefreshTicker)
        
        // Process any remaining uploads before stopping (use runBlocking here since we're shutting down)
        if (pendingUploads.isNotEmpty()) {
            Log.d(TAG, "Processing ${pendingUploads.size} remaining uploads before shutdown...")
            runBlocking {
                processPendingUploadsAsync()
            }
        }
        
        stopUploadThread()
        
        // Mark session as ended when service is destroyed (only for named routes)
        val sId = TrackingSession.sessionId
        if (sId.isNotEmpty() && !isCustomTracking && currentRouteId != null) {
            serviceScope.launch {
                try {
                    DBUtils.endLiveSession(sId)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to end session", e)
                    ErrorLog.logException(TAG, "Failed to end live session", e)
                }
            }
        }
        
        releaseWakeLock()
        serviceScope.cancel()
        fusedClient.removeLocationUpdates(callback)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
