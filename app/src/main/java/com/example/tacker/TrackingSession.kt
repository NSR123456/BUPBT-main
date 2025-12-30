package com.example.tacker

import android.location.Location
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

object TrackingSession {
    private val points = CopyOnWriteArrayList<Location>()
    @Volatile var startTime: Long = 0L
    @Volatile var routeName: String = ""
    @Volatile var sessionId: String = ""
    
    // Upload statistics
    val uploadedCount = AtomicInteger(0)
    val pendingCount = AtomicInteger(0)
    val failedCount = AtomicInteger(0)
    val lastUploadTime = AtomicLong(0L)
    @Volatile var isUploading: Boolean = false
    @Volatile var uploadEnabled: Boolean = false  // True if not custom tracking

    fun reset(route: String) {
        points.clear()
        startTime = System.currentTimeMillis()
        routeName = route
        sessionId = UUID.randomUUID().toString()
        
        // Reset upload stats
        uploadedCount.set(0)
        pendingCount.set(0)
        failedCount.set(0)
        lastUploadTime.set(0L)
        isUploading = false
        uploadEnabled = false
    }

    fun add(loc: Location) {
        points.add(loc)
    }

    fun snapshot(): List<Location> = points.toList()

    fun clear() {
        points.clear()
        startTime = 0L
        routeName = ""
        sessionId = ""
        
        // Clear upload stats
        uploadedCount.set(0)
        pendingCount.set(0)
        failedCount.set(0)
        lastUploadTime.set(0L)
        isUploading = false
        uploadEnabled = false
    }
    
    // Helper methods for upload stats
    fun recordUploadSuccess() {
        uploadedCount.incrementAndGet()
        lastUploadTime.set(System.currentTimeMillis())
    }
    
    fun recordUploadFailure() {
        failedCount.incrementAndGet()
    }
    
    fun setPendingCount(count: Int) {
        pendingCount.set(count)
    }
}
