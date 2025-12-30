package com.example.tacker

import android.location.Location
import android.util.Log

/**
 * Unified location filter for both GPX saving and server upload.
 * Eliminates GPS noise, drift, and spikes.
 */
class LocationFilter(
    private val minAccuracyMeters: Float = 20f,
    private val minDisplacementMeters: Float = 10f,  // Increased from 5
    private val maxSpeedMps: Float = 35f, // ~126 km/h
    private val stationaryThresholdMeters: Float = 8f,  // Increased from 3
    private val stationaryTimeMs: Long = 5_000L, // 5 seconds stationary = stop recording (was 10)
    private val smoothingAlpha: Float = 0.3f
) {
    companion object {
        private const val TAG = "LocationFilter"
        private const val DRIFT_WINDOW_SIZE = 5  // Track last N points for drift detection
    }

    private var lastAcceptedLocation: Location? = null
    private var lastRawLocation: Location? = null
    private var stationarySince: Long = 0L
    private var isStationary: Boolean = false
    private var totalFilteredCount: Int = 0
    private var totalAcceptedCount: Int = 0
    
    // Drift detection: track recent points to detect circular wandering
    private val recentPoints = ArrayDeque<Location>(DRIFT_WINDOW_SIZE)
    private var driftCenter: Location? = null

    data class FilterResult(
        val location: Location?,
        val accepted: Boolean,
        val reason: String,
        val isStationary: Boolean
    )

    /**
     * Filter a raw GPS location. Returns null if rejected.
     */
    fun filter(raw: Location): FilterResult {
        totalFilteredCount++
        
        // Ensure timestamp
        val loc = Location(raw).apply {
            if (time == 0L) time = System.currentTimeMillis()
        }

        // 1. Accuracy filter
        if (loc.hasAccuracy() && loc.accuracy > minAccuracyMeters) {
            Log.d(TAG, "Rejected: poor accuracy ${loc.accuracy}m > ${minAccuracyMeters}m")
            return FilterResult(null, false, "poor_accuracy", isStationary)
        }

        val lastAccepted = lastAcceptedLocation
        val lastRaw = lastRawLocation
        lastRawLocation = loc

        // First point - always accept
        if (lastAccepted == null) {
            val smoothed = loc
            lastAcceptedLocation = smoothed
            stationarySince = loc.time
            totalAcceptedCount++
            Log.d(TAG, "Accepted: first point")
            return FilterResult(smoothed, true, "first_point", false)
        }

        val distance = lastAccepted.distanceTo(loc)
        val timeDiffMs = (loc.time - lastAccepted.time).coerceAtLeast(1L)
        val timeDiffSec = timeDiffMs / 1000f
        val speedMps = distance / timeDiffSec

        // 2. Speed spike filter (GPS jump detection)
        if (speedMps > maxSpeedMps) {
            Log.d(TAG, "Rejected: speed spike ${speedMps}m/s (${speedMps * 3.6f}km/h)")
            return FilterResult(null, false, "speed_spike", isStationary)
        }

        // 3. Stationary detection - using both distance and drift pattern
        val isDrifting = detectDrift(loc)
        
        if (distance < stationaryThresholdMeters || isDrifting) {
            if (!isStationary) {
                if (stationarySince == 0L) {
                    stationarySince = loc.time
                } else if (loc.time - stationarySince > stationaryTimeMs) {
                    isStationary = true
                    Log.d(TAG, "Now stationary - stopping recording")
                }
            }
            if (isStationary) {
                Log.d(TAG, "Rejected: stationary/drift (moved ${distance}m, drift=$isDrifting)")
                return FilterResult(null, false, "stationary", true)
            }
        } else {
            // Moved enough - reset stationary state
            if (isStationary) {
                Log.d(TAG, "Movement detected - resuming recording")
            }
            isStationary = false
            stationarySince = 0L
            driftCenter = null
            recentPoints.clear()
        }

        // 4. Minimum displacement filter
        if (distance < minDisplacementMeters) {
            Log.d(TAG, "Rejected: too close ${distance}m < ${minDisplacementMeters}m")
            return FilterResult(null, false, "too_close", isStationary)
        }

        // 5. Apply smoothing to reduce zig-zag
        val smoothed = Location(loc.provider ?: "gps").apply {
            latitude = lastAccepted.latitude + smoothingAlpha * (loc.latitude - lastAccepted.latitude)
            longitude = lastAccepted.longitude + smoothingAlpha * (loc.longitude - lastAccepted.longitude)
            altitude = if (loc.hasAltitude()) loc.altitude else lastAccepted.altitude
            accuracy = loc.accuracy
            bearing = if (loc.hasBearing()) loc.bearing else lastAccepted.bearing
            speed = if (loc.hasSpeed()) loc.speed else speedMps
            time = loc.time
            if (loc.extras != null) extras = loc.extras
        }

        lastAcceptedLocation = smoothed
        totalAcceptedCount++
        Log.d(TAG, "Accepted: distance=${distance}m, speed=${speedMps}m/s, total=$totalAcceptedCount/$totalFilteredCount")
        
        return FilterResult(smoothed, true, "accepted", false)
    }

    fun reset() {
        lastAcceptedLocation = null
        lastRawLocation = null
        stationarySince = 0L
        isStationary = false
        totalFilteredCount = 0
        totalAcceptedCount = 0
        recentPoints.clear()
        driftCenter = null
    }
    
    /**
     * Detect GPS drift pattern - device is stationary but GPS wanders in a circle.
     * Returns true if we detect circular wandering around a center point.
     */
    private fun detectDrift(loc: Location): Boolean {
        // Add to recent points window
        recentPoints.addLast(loc)
        if (recentPoints.size > DRIFT_WINDOW_SIZE) {
            recentPoints.removeFirst()
        }
        
        if (recentPoints.size < 3) return false
        
        // Calculate center of recent points
        var sumLat = 0.0
        var sumLon = 0.0
        for (pt in recentPoints) {
            sumLat += pt.latitude
            sumLon += pt.longitude
        }
        val centerLat = sumLat / recentPoints.size
        val centerLon = sumLon / recentPoints.size
        
        // Create center location
        val center = Location("drift").apply {
            latitude = centerLat
            longitude = centerLon
        }
        
        // Check if all recent points are within drift radius from center
        val driftRadius = stationaryThresholdMeters * 2  // e.g., 16m if threshold is 8m
        var allWithinRadius = true
        var maxDist = 0f
        
        for (pt in recentPoints) {
            val dist = center.distanceTo(pt)
            if (dist > driftRadius) {
                allWithinRadius = false
                break
            }
            maxDist = maxOf(maxDist, dist)
        }
        
        if (allWithinRadius && maxDist > 2f) {
            // All points within small circle = likely drift
            if (driftCenter == null) {
                driftCenter = center
            }
            Log.d(TAG, "Drift detected: ${recentPoints.size} points within ${maxDist}m radius")
            return true
        }
        
        return false
    }

    fun getLastAcceptedLocation(): Location? = lastAcceptedLocation
    fun isCurrentlyStationary(): Boolean = isStationary
    fun getStats(): String = "Accepted $totalAcceptedCount of $totalFilteredCount locations"
}
