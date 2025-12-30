package com.example.tacker

import com.mapbox.mapboxsdk.geometry.LatLng
import com.mapbox.mapboxsdk.geometry.LatLngBounds

// Fallback center (you can adjust)
val DEFAULT_CENTER = LatLng(23.839321875320906, 90.35720721568804)

// Fallback bounds if metadata lookup fails
val DEFAULT_BOUNDS: LatLngBounds = LatLngBounds.Builder()
    .include(LatLng(DEFAULT_CENTER.latitude + 0.05, DEFAULT_CENTER.longitude - 0.05))
    .include(LatLng(DEFAULT_CENTER.latitude - 0.05, DEFAULT_CENTER.longitude + 0.05))
    .build()
