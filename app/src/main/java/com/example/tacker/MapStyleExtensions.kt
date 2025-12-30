package com.example.tacker

import com.mapbox.geojson.Point
import com.mapbox.geojson.Polygon
import com.mapbox.mapboxsdk.geometry.LatLng
import com.mapbox.mapboxsdk.geometry.LatLngBounds
import com.mapbox.mapboxsdk.maps.MapboxMap
import com.mapbox.mapboxsdk.maps.Style
import com.mapbox.mapboxsdk.style.layers.FillLayer
import com.mapbox.mapboxsdk.style.layers.PropertyFactory.fillColor
import com.mapbox.mapboxsdk.style.layers.PropertyFactory.fillOpacity
import com.mapbox.mapboxsdk.style.sources.GeoJsonSource

/**
 * Draw a semi‑transparent polygon over the given bounds.
 * Used for debug bbox visualization.
 */
fun showBoundsArea(
    loadedMapStyle: Style,
    bounds: LatLngBounds,
    color: Int,
    sourceId: String,
    layerId: String,
    opacity: Float
) {
    val outerPoints = mutableListOf<Point>()

    outerPoints.add(Point.fromLngLat(bounds.northWest.longitude, bounds.northWest.latitude))
    outerPoints.add(Point.fromLngLat(bounds.northEast.longitude, bounds.northEast.latitude))
    outerPoints.add(Point.fromLngLat(bounds.southEast.longitude, bounds.southEast.latitude))
    outerPoints.add(Point.fromLngLat(bounds.southWest.longitude, bounds.southWest.latitude))
    outerPoints.add(Point.fromLngLat(bounds.northWest.longitude, bounds.northWest.latitude))

    loadedMapStyle.removeLayer(layerId)
    loadedMapStyle.removeSource(sourceId)

    loadedMapStyle.addSource(
        GeoJsonSource(
            sourceId,
            Polygon.fromLngLats(mutableListOf(outerPoints.toMutableList()))
        )
    )
    loadedMapStyle.addLayer(
        FillLayer(layerId, sourceId).withProperties(
            fillColor(color),
            fillOpacity(opacity)
        )
    )
}

/**
 * Extension to restrict panning to a given LatLngBounds.
 * (Same logic as in your original MainActivity example.)
 */
fun MapboxMap.limitViewToBounds(bounds: LatLngBounds) {
    val newBoundsHeight =
        bounds.latitudeSpan - projection.visibleRegion.latLngBounds.latitudeSpan
    val newBoundsWidth =
        bounds.longitudeSpan - projection.visibleRegion.latLngBounds.longitudeSpan

    val leftTopLatLng = LatLng(
        bounds.latNorth - (bounds.latitudeSpan - newBoundsHeight) / 2,
        bounds.lonEast - (bounds.longitudeSpan - newBoundsWidth) / 2 - newBoundsWidth,
    )

    val rightBottomLatLng = LatLng(
        bounds.latNorth - (bounds.latitudeSpan - newBoundsHeight) / 2 - newBoundsHeight,
        bounds.lonEast - (bounds.longitudeSpan - newBoundsWidth) / 2,
    )

    val newBounds = LatLngBounds.Builder()
        .include(leftTopLatLng)
        .include(rightBottomLatLng)
        .build()

    setLatLngBoundsForCameraTarget(newBounds)

    // If you want to visualize the limited box, you can call showBoundsArea()
    // with a gray color and different source/layer ids.
}
