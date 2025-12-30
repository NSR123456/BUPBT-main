package com.example.tacker.ui.tracking

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.example.tacker.GpxUtils
import com.example.tacker.NetworkUtils
import com.example.tacker.R
import com.example.tacker.TrackStorage
import com.example.tacker.TrackingService
import com.example.tacker.TrackingSession
import com.example.tacker.RoleManager
import com.example.tacker.databinding.FragmentTrackingBinding
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * TrackingFragment - UI for starting/stopping tracking
 * 
 * This fragment:
 * - Shows real-time location info to the user
 * - Starts/stops TrackingService (the SINGLE SOURCE OF TRUTH)
 * - Reads from TrackingSession for display (does NOT maintain its own point list)
 * - Uses a lightweight location callback for UI updates only
 * 
 * TrackingService handles:
 * - All location filtering and noise elimination
 * - Adding points to TrackingSession
 * - Uploading to Supabase for drivers
 */
class TrackingFragment : Fragment() {

    private var _binding: FragmentTrackingBinding? = null
    private val binding get() = _binding!!

    private val fusedClient by lazy { LocationServices.getFusedLocationProviderClient(requireContext()) }
    private val locationManager by lazy { requireContext().getSystemService(Context.LOCATION_SERVICE) as LocationManager }
    private var isTracking = false
    private var lastSavedGpx: File? = null
    private var selectedRouteName: String? = null
    private var routes: List<GpxUtils.GpxRoute> = emptyList()
    private var lastDisplayLocation: Location? = null
    private var locationUpdatesActive = false
    private var gpsLocked = false
    private var pendingStartAfterNotif = false
    
    // Satellite tracking via GnssStatus
    private var satelliteCount = -1
    private var usedSatelliteCount = -1
    private var gnssStatusCallback: GnssStatus.Callback? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            if (isTracking) {
                updateFromSession()
                updateUploadStats()
                uiHandler.postDelayed(this, 1000L)
            }
        }
    }

    /**
     * Lightweight location callback for UI updates only.
     * Does NOT add points to any list - TrackingService handles that.
     */
    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            // Guard against callback after view is destroyed
            if (_binding == null) return
            
            result.lastLocation?.let { loc ->
                val adjusted = Location(loc).apply { if (time == 0L) time = System.currentTimeMillis() }
                lastDisplayLocation = adjusted
                
                // Update GPS lock status
                val ctx = context ?: return
                val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
                val minAccuracy = prefs.getString(KEY_MIN_ACCURACY, "25")?.toFloatOrNull() ?: 25f
                
                if (!gpsLocked && adjusted.hasAccuracy() && adjusted.accuracy <= minAccuracy) {
                    gpsLocked = true
                    _binding?.gpsLockText?.text = "GPS lock: locked (${adjusted.accuracy.toInt()} m)"
                    if (!isTracking) _binding?.startButton?.isEnabled = true
                }
                
                // Update stats display with current location
                updateLocationDisplay(adjusted)
            }
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
            if (granted) {
                if (RoleManager.isDriver(requireContext())) {
                    // drivers need background too
                    requestBackground()
                } else {
                    startLocationUpdates()
                }
            } else {
                Toast.makeText(requireContext(), "Location permission required to track", Toast.LENGTH_LONG).show()
            }
        }

    private val notifLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted || android.os.Build.VERSION.SDK_INT < 33) {
                startTrackingService()
                onServiceStarted()
            } else {
                pendingStartAfterNotif = false
                Toast.makeText(requireContext(), "Notification permission denied; tracking may stop", Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentTrackingBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.startButton.setOnClickListener { startTracking() }
        binding.stopButton.setOnClickListener { stopTracking(save = true) }
        binding.openLastGpxButton.setOnClickListener { openLastGpx() }

        setupRouteSpinner()
        updateStatusTexts()

        if (hasLocationPermission()) {
            binding.startButton.isEnabled = false
            binding.gpsLockText.text = "GPS lock: searching…"
            startLocationUpdates()
        } else {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }

        // If location services are off, prompt user to enable
        if (!isLocationEnabled()) {
            Toast.makeText(requireContext(), "Enable location to track", Toast.LENGTH_LONG).show()
            val intent = Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            startActivity(intent)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        if (!isTracking) {
            stopLocationUpdates()
        }
        uiHandler.removeCallbacks(ticker)
        _binding = null
    }

    // ----------------- Tracking lifecycle -----------------
    private fun startTracking() {
        if (isTracking) return
        if (!hasLocationPermission()) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
            return
        }
        if (RoleManager.isDriver(requireContext()) && !hasBackgroundPermission()) {
            requestBackground()
            return
        }
        if (!gpsLocked || lastDisplayLocation == null) {
            Toast.makeText(requireContext(), "Waiting for GPS lock...", Toast.LENGTH_SHORT).show()
            startLocationUpdates()
            return
        }
        
        // Check network for non-custom tracking (drivers on named routes)
        val isCustomRoute = selectedRouteName == null || selectedRouteName == getString(R.string.tracking_route_custom)
        if (!isCustomRoute && RoleManager.isDriver(requireContext())) {
            if (!NetworkUtils.isNetworkAvailable()) {
                androidx.appcompat.app.AlertDialog.Builder(requireContext())
                    .setTitle("No Internet Connection")
                    .setMessage("An internet connection is required for live location sharing on named routes.\n\nYou can still use 'Custom tracking' to record your route locally without uploading.")
                    .setPositiveButton("Open Settings") { _, _ ->
                        startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    }
                    .setNeutralButton("Use Custom Tracking") { _, _ ->
                        // Select custom tracking option
                        binding.routeSpinner.setSelection(routes.size)  // Last item is custom
                        Toast.makeText(requireContext(), "Switched to Custom tracking", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
                return
            }
        }
        
        // For drivers tracking named routes, check battery optimization
        if (RoleManager.isDriver(requireContext()) && selectedRouteName != null) {
            checkBatteryOptimization()
        }
        
        pendingStartAfterNotif = true
        requestNotificationAndStartService()
    }
    
    private fun checkBatteryOptimization() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = requireContext().getSystemService(Context.POWER_SERVICE) as PowerManager
            val packageName = requireContext().packageName
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                // Show dialog to ask user to disable battery optimization
                androidx.appcompat.app.AlertDialog.Builder(requireContext())
                    .setTitle("Background Tracking")
                    .setMessage("For reliable live location uploads when screen is off, please disable battery optimization for this app.\n\nThis ensures your location is shared even when the phone is locked.")
                    .setPositiveButton("Open Settings") { _, _ ->
                        try {
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:$packageName")
                            }
                            startActivity(intent)
                        } catch (e: Exception) {
                            // Fallback to general battery settings
                            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }
                    }
                    .setNegativeButton("Skip") { _, _ -> }
                    .show()
            }
        }
    }

    private fun beginTracking() {
        if (isTracking) return
        isTracking = true
        lastSavedGpx = null
        
        updateStatusTexts()
        binding.startButton.isEnabled = false
        binding.startButton.alpha = 0.5f
        binding.stopButton.isEnabled = true
        binding.stopButton.alpha = 1.0f
        binding.openLastGpxButton.isEnabled = false
        binding.openLastGpxButton.alpha = 0.5f
        
        // Show upload stats card only for drivers on named routes
        val isNamedRoute = selectedRouteName != null && selectedRouteName != getString(R.string.tracking_route_custom)
        binding.uploadStatsCard.visibility = if (isNamedRoute && RoleManager.isDriver(requireContext())) View.VISIBLE else View.GONE

        // Start UI update ticker
        uiHandler.post(ticker)
    }

    private fun stopTracking(save: Boolean) {
        if (!isTracking) return
        isTracking = false
        uiHandler.removeCallbacks(ticker)
        binding.startButton.isEnabled = true
        binding.startButton.alpha = 1.0f
        binding.stopButton.isEnabled = false
        binding.stopButton.alpha = 0.5f
        
        // Stop the service
        requireContext().stopService(Intent(requireContext(), TrackingService::class.java))

        // Get points from TrackingSession (the single source of truth)
        val pointsToSave = TrackingSession.snapshot()
        
        if (save && pointsToSave.isNotEmpty()) {
            val baseName = selectedRouteName ?: getString(R.string.tracking_route_custom)
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            val name = "$baseName $stamp"
            val summary = TrackStorage.saveTrack(requireContext(), name, pointsToSave)
            lastSavedGpx = File(summary.gpxPath)
            binding.openLastGpxButton.isEnabled = true
            binding.openLastGpxButton.alpha = 1.0f
            binding.filePathText.text = summary.gpxPath
            binding.summaryDistanceText.text = formatDistance(summary.distanceMeters)
            Toast.makeText(
                requireContext(),
                "Saved ${summary.name.ifBlank { "Track" }} (${formatDistance(summary.distanceMeters)}) - ${pointsToSave.size} points",
                Toast.LENGTH_LONG
            ).show()
        } else if (pointsToSave.isEmpty()) {
            Toast.makeText(requireContext(), "No points recorded", Toast.LENGTH_SHORT).show()
        }

        TrackingSession.clear()
        updateStatusTexts()
        resetInfoPlaceholders()
        
        // Hide upload stats card
        binding.uploadStatsCard.visibility = View.GONE
    }

    /**
     * Update UI from TrackingSession data
     */
    private fun updateFromSession() {
        val b = _binding ?: return
        val snapshot = TrackingSession.snapshot()
        val startTime = TrackingSession.startTime
        
        // Calculate elapsed time from session
        val elapsedMs = if (startTime > 0L) {
            System.currentTimeMillis() - startTime
        } else 0L
        
        val minutes = TimeUnit.MILLISECONDS.toMinutes(elapsedMs)
        val seconds = TimeUnit.MILLISECONDS.toSeconds(elapsedMs) % 60
        b.elapsedText.text = getString(R.string.tracking_elapsed_value, minutes, seconds)
        
        // Calculate distance from session points
        val distance = calculateDistance(snapshot)
        b.distanceText.text = getString(R.string.tracking_distance_value, formatDistance(distance))
        b.pointsText.text = getString(R.string.tracking_points_value, snapshot.size)
        b.summaryDistanceText.text = formatDistance(distance)
        b.travelledText.text = "Travelled: ${formatDistance(distance)}"
        b.durationText.text = "Duration: ${minutes}m ${seconds}s"
    }
    
    /**
     * Update location-specific display (called from location callback)
     */
    private fun updateLocationDisplay(loc: Location) {
        val b = _binding ?: return
        
        b.latLonText.text = "Latitude: ${loc.latitude}\nLongitude: ${loc.longitude}"
        b.altitudeText.text =
            "Altitude: ${if (loc.hasAltitude()) "%.1f m".format(loc.altitude) else "--"}"
        b.speedText.text =
            "Speed: ${if (loc.hasSpeed()) "%.2f m/s (%.1f km/h)".format(loc.speed, loc.speed * 3.6) else "--"}"
        b.directionText.text =
            "Direction: ${if (loc.hasBearing()) "%.0f°".format(loc.bearing) else "--"}"
        // Use GNSS status callback for satellite count (more reliable than location extras)
        b.satellitesText.text = when {
            usedSatelliteCount < 0 || satelliteCount < 0 -> "Satellites: --"
            usedSatelliteCount == 0 -> "Satellites: 0 / $satelliteCount (acquiring...)"
            else -> "Satellites: $usedSatelliteCount / $satelliteCount ✓"
        }
        b.accuracyText.text =
            "Accuracy: ${if (loc.hasAccuracy()) "%.1f m".format(loc.accuracy) else "--"}"
        
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        b.timestampText.text = "Timestamp: ${fmt.format(Date(loc.time))}"

        val ctx = context ?: return
        val minAcc = PreferenceManager.getDefaultSharedPreferences(ctx)
            .getString(KEY_MIN_ACCURACY, "25")?.toFloatOrNull() ?: 25f
        val lock = loc.hasAccuracy() && loc.accuracy <= minAcc
        b.gpsLockText.text = "GPS lock: ${if (lock) "locked (${loc.accuracy.toInt()} m)" else "searching…"}"
    }
    
    /**
     * Update database upload statistics display
     */
    private fun updateUploadStats() {
        val b = _binding ?: return
        
        // Only update if card is visible
        if (b.uploadStatsCard.visibility != View.VISIBLE) return
        
        val uploaded = TrackingSession.uploadedCount.get()
        val pending = TrackingSession.pendingCount.get()
        val failed = TrackingSession.failedCount.get()
        val lastUpload = TrackingSession.lastUploadTime.get()
        val isUploading = TrackingSession.isUploading
        
        b.uploadedCountText.text = uploaded.toString()
        b.pendingCountText.text = pending.toString()
        b.failedCountText.text = failed.toString()
        
        // Last upload time
        if (lastUpload > 0) {
            val secondsAgo = (System.currentTimeMillis() - lastUpload) / 1000
            b.lastUploadText.text = when {
                secondsAgo < 5 -> "Last upload: Just now"
                secondsAgo < 60 -> "Last upload: ${secondsAgo}s ago"
                else -> "Last upload: ${secondsAgo / 60}m ${secondsAgo % 60}s ago"
            }
        } else {
            b.lastUploadText.text = "Last upload: --"
        }
        
        // Network status
        val networkConnected = NetworkUtils.isNetworkAvailable()
        val connType = NetworkUtils.getConnectionType()
        b.networkStatusText.text = if (networkConnected) {
            "Network: Connected ($connType)"
        } else {
            "Network: Disconnected"
        }
        
        // Update indicator color based on status
        val indicatorColor = when {
            isUploading -> R.drawable.live_indicator_green  // Actively uploading
            pending > 0 && !networkConnected -> R.drawable.live_indicator_red  // Pending but no network
            pending > 0 -> R.drawable.live_indicator_green  // Pending, will upload soon
            failed > 0 -> R.drawable.live_indicator_red  // Has failures
            else -> R.drawable.live_indicator_green  // All good
        }
        b.uploadIndicator.setBackgroundResource(indicatorColor)
    }

    private fun hasLocationPermission(): Boolean {
        val ctx = requireContext()
        val fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)
        return fine == PackageManager.PERMISSION_GRANTED || coarse == PackageManager.PERMISSION_GRANTED
    }

    private fun hasBackgroundPermission(): Boolean {
        val ctx = requireContext()
        return ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun isLocationEnabled(): Boolean {
        val lm = requireContext().getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
        return lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) ||
            lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
    }

    // ----------------- UI helpers -----------------
    private fun updateStatusTexts() {
        binding.statusText.text =
            if (isTracking) "Tracking (GPX ${TrackStorage.GPX_VERSION})" else getString(R.string.tracking_status_idle)
    }

    private fun resetInfoPlaceholders() {
        val b = _binding ?: return
        b.latLonText.text = getString(R.string.tracking_latlon_placeholder)
        b.altitudeText.text = getString(R.string.tracking_alt_placeholder)
        b.speedText.text = getString(R.string.tracking_speed_placeholder)
        b.directionText.text = getString(R.string.tracking_direction_placeholder)
        b.satellitesText.text = getString(R.string.tracking_sat_placeholder)
        b.accuracyText.text = getString(R.string.tracking_accuracy_placeholder)
        b.travelledText.text = getString(R.string.tracking_travelled_placeholder)
        b.durationText.text = getString(R.string.tracking_duration_placeholder)
        b.timestampText.text = getString(R.string.tracking_timestamp_placeholder)
        b.gpsLockText.text = getString(R.string.tracking_gps_lock_placeholder)
        b.elapsedText.text = getString(R.string.tracking_elapsed_placeholder)
        b.distanceText.text = getString(R.string.tracking_distance_placeholder)
        b.pointsText.text = getString(R.string.tracking_points_placeholder)
    }

    private fun calculateDistance(points: List<Location>): Float {
        var dist = 0f
        for (i in 1 until points.size) {
            dist += points[i - 1].distanceTo(points[i])
        }
        return dist
    }

    private fun formatDistance(meters: Float): String {
        return if (meters >= 1000f) {
            "%.2f km".format(meters / 1000f)
        } else {
            "%.0f m".format(meters)
        }
    }

    private fun openLastGpx() {
        val file = lastSavedGpx ?: return
        if (!file.exists()) {
            Toast.makeText(requireContext(), "No GPX file available", Toast.LENGTH_SHORT).show()
            return
        }

        val uri: Uri = FileProvider.getUriForFile(
            requireContext(),
            "${requireContext().packageName}.fileprovider",
            file
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/gpx+xml")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(requireContext(), "No app to open GPX; file at ${file.absolutePath}", Toast.LENGTH_LONG).show()
        }
    }

    private fun setupRouteSpinner() {
        routes = GpxUtils.loadRoutesFromAssets(requireContext(), "routes")
        val names = routes.map { it.name } + getString(R.string.tracking_route_custom)
        val adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, names).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.routeSpinner.adapter = adapter
        binding.routeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedRouteName = names.getOrNull(position)?.takeIf { it != getString(R.string.tracking_route_custom) }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {
                selectedRouteName = null
            }
        }

        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val intervalSec = prefs.getString(KEY_INTERVAL, "3") ?: "3"
        binding.frequencyText.text = "$intervalSec seconds"
        binding.loggingToText.text = "GPX ${TrackStorage.GPX_VERSION}"
        binding.filePathText.text = getString(R.string.tracking_file_placeholder)
    }

    companion object {
        const val KEY_INTERVAL = "pref_track_interval_seconds"
        const val KEY_MIN_DISTANCE = "pref_track_min_distance"
        const val KEY_MIN_ACCURACY = "pref_track_min_accuracy"
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        if (!hasLocationPermission()) return
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val intervalMs = (prefs.getString(KEY_INTERVAL, "3")?.toLongOrNull() ?: 3L) * 1000L

        // Lightweight request for UI updates - actual tracking is done by service
        val request = LocationRequest.create().apply {
            interval = intervalMs
            fastestInterval = intervalMs / 2
            smallestDisplacement = 2f  // UI updates with small displacement
            priority = LocationRequest.PRIORITY_HIGH_ACCURACY
        }
        fusedClient.removeLocationUpdates(locationCallback)
        fusedClient.requestLocationUpdates(
            request,
            locationCallback,
            Looper.getMainLooper()
        )
        locationUpdatesActive = true
        
        // Start GNSS status updates for satellite count
        startGnssStatusUpdates()
    }

    @SuppressLint("MissingPermission")
    private fun startGnssStatusUpdates() {
        if (!hasLocationPermission()) return
        
        // Unregister any existing callback first
        stopGnssStatusUpdates()
        
        gnssStatusCallback = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                var total = 0
                var used = 0
                for (i in 0 until status.satelliteCount) {
                    total++
                    if (status.usedInFix(i)) used++
                }
                satelliteCount = total
                usedSatelliteCount = used
                
                // Update UI on main thread
                uiHandler.post {
                    _binding?.satellitesText?.text = "Satellites: $used / $total"
                }
            }
        }
        
        try {
            locationManager.registerGnssStatusCallback(gnssStatusCallback!!, uiHandler)
        } catch (e: Exception) {
            // Fallback for devices that don't support GNSS status
            satelliteCount = -1
            usedSatelliteCount = -1
        }
    }
    
    private fun stopGnssStatusUpdates() {
        gnssStatusCallback?.let {
            try {
                locationManager.unregisterGnssStatusCallback(it)
            } catch (e: Exception) {
                // Ignore
            }
        }
        gnssStatusCallback = null
    }

    private fun stopLocationUpdates() {
        fusedClient.removeLocationUpdates(locationCallback)
        stopGnssStatusUpdates()
        locationUpdatesActive = false
    }

    private fun requestBackground() {
        if (hasBackgroundPermission()) {
            startLocationUpdates()
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2001)
        } else {
            startLocationUpdates()
        }
    }

    private fun requestNotificationAndStartService() {
        val ctx = requireContext()
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        startTrackingService()
        onServiceStarted()
    }

    private fun startTrackingService() {
        val ctx = requireContext()
        ContextCompat.startForegroundService(
            ctx,
            Intent(ctx, TrackingService::class.java).apply {
                putExtra("route_name", selectedRouteName ?: getString(R.string.tracking_route_custom))
            }
        )
    }

    private fun onServiceStarted() {
        pendingStartAfterNotif = false
        beginTracking()
    }

    override fun onResume() {
        super.onResume()
        syncWithTrackingService()
    }

    private fun syncWithTrackingService() {
        val snapshot = TrackingSession.snapshot()
        if (snapshot.isNotEmpty() && TrackingSession.startTime > 0) {
            lastDisplayLocation = snapshot.lastOrNull()
            isTracking = true
            binding.startButton.isEnabled = false
            binding.startButton.alpha = 0.5f
            binding.stopButton.isEnabled = true
            binding.stopButton.alpha = 1.0f
            binding.openLastGpxButton.isEnabled = false
            binding.openLastGpxButton.alpha = 0.5f
            binding.gpsLockText.text = "GPS lock: locked"
            
            // Show upload stats if upload is enabled for this session
            binding.uploadStatsCard.visibility = if (TrackingSession.uploadEnabled) View.VISIBLE else View.GONE
            
            updateStatusTexts()
            updateFromSession()
            updateUploadStats()
            uiHandler.removeCallbacks(ticker)
            uiHandler.post(ticker)
        }
    }
}
