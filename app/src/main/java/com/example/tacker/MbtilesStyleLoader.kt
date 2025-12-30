package com.example.tacker

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import android.net.Uri
import androidx.appcompat.widget.SwitchCompat
import androidx.preference.PreferenceManager
import com.mapbox.android.gestures.StandardScaleGestureDetector
import com.mapbox.mapboxsdk.camera.CameraUpdateFactory
import com.mapbox.mapboxsdk.geometry.LatLng
import com.mapbox.mapboxsdk.geometry.LatLngBounds
import com.mapbox.mapboxsdk.maps.MapboxMap
import com.mapbox.mapboxsdk.maps.Style
import java.io.File

class MbtilesStyleLoader(
    private val context: Context,
    private val map: MapboxMap,
    private val zoomSwitch: SwitchCompat?,
    private val debugSwitch: SwitchCompat?,
    private val onStyleLoaded: ((Style) -> Unit)? = null   // NEW CALLBACK
) {

    var bounds: LatLngBounds = DEFAULT_BOUNDS
        private set

    var minZoomLevel: Double = 0.0
        private set

    fun loadFromAssets(assetName: String) {
        val mbtilesFile = getFileFromAssets(context, assetName)
        loadFromFile(mbtilesFile)
    }

    fun loadFromFile(mbtilesFile: File) {

        // Copy bright.json from assets
        val styleJsonInputStream = context.assets.open("bright.json")
        val styleFile = File(context.filesDir.absolutePath, "bright.json")
        copyStreamToFile(styleJsonInputStream, styleFile)

        // Read metadata from MBTiles
        bounds = resolveBounds(mbtilesFile)
        minZoomLevel = resolveMinZoom(mbtilesFile).toDouble()

        // Replace placeholder in bright.json
        val newFileStr = styleFile.inputStream()
            .readToString()
            .replace("___FILE_URI___", "mbtiles:///${mbtilesFile.absolutePath}")

        styleFile.writeText(newFileStr)

        // Apply style
        map.setStyle(Style.Builder().fromUri(Uri.fromFile(styleFile).toString())) { style ->

            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            val showPois = prefs.getBoolean(MapLayerUtils.PREF_SHOW_POIS, true)
            val debugPref = prefs.getBoolean(MapLayerUtils.PREF_DEBUG_MODE, false)
            val zoomLockPref = prefs.getBoolean(MapLayerUtils.PREF_ZOOM_LOCK, true)

            // POIs visibility
            MapLayerUtils.applyPoiVisibility(style, showPois)

            // Switch states (only if switches are provided)
            debugSwitch?.isChecked = debugPref
            zoomSwitch?.isChecked = zoomLockPref

            // Debug bounding box
            debugSwitch?.setOnCheckedChangeListener { _, isChecked ->
                prefs.edit().putBoolean(MapLayerUtils.PREF_DEBUG_MODE, isChecked).apply()
                map.isDebugActive = isChecked
                if (isChecked) {
                    showBoundsArea(style, bounds, Color.RED, "source-id-1", "layer-id-1", 0.25f)
                } else {
                    style.removeLayer("layer-id-1")
                    style.removeSource("source-id-1")
                }
            }

            if (debugSwitch?.isChecked == true) {
                map.isDebugActive = true
                showBoundsArea(style, bounds, Color.RED, "source-id-1", "layer-id-1", 0.25f)
            }

            // GPX Overlays
            try {
                val routes = GpxUtils.loadRoutesFromAssets(context, "routes")
                GpxUtils.addRoutesToStyle(style, routes)
            } catch (e: Exception) {
                android.util.Log.e("MbtilesStyleLoader", "Error loading GPX routes", e)
            }

            // Apply zoom/bounds/lock
            setupZoomBehavior(prefs)

            // 🔥 CALLBACK TO HOMEFRAGMENT AFTER STYLE IS READY
            onStyleLoaded?.invoke(style)
        }
    }

    private fun setupZoomBehavior(prefs: SharedPreferences) {
        map.animateCamera(
            CameraUpdateFactory.newLatLngBounds(bounds, 0),
            object : MapboxMap.CancelableCallback {
                override fun onCancel() {}
                override fun onFinish() {
                    if (minZoomLevel == 0.0) {
                        minZoomLevel = map.cameraPosition.zoom
                    }

                    val zoomLockEnabled = zoomSwitch?.isChecked ?: prefs.getBoolean(MapLayerUtils.PREF_ZOOM_LOCK, true)
                    
                    if (zoomLockEnabled) {
                        map.setMinZoomPreference(minZoomLevel)
                        map.limitViewToBounds(bounds)
                    } else {
                        map.setMinZoomPreference(0.0)
                    }

                    zoomSwitch?.setOnCheckedChangeListener { _, isChecked ->
                        prefs.edit().putBoolean(MapLayerUtils.PREF_ZOOM_LOCK, isChecked).apply()

                        if (isChecked) {
                            if (minZoomLevel == 0.0) {
                                minZoomLevel = map.cameraPosition.zoom
                            }
                            map.setMinZoomPreference(minZoomLevel)
                            map.limitViewToBounds(bounds)
                        } else {
                            map.setMinZoomPreference(0.0)
                        }
                    }

                    map.addOnScaleListener(object : MapboxMap.OnScaleListener {
                        override fun onScaleBegin(detector: StandardScaleGestureDetector) {}
                        override fun onScale(detector: StandardScaleGestureDetector) {
                            val locked = zoomSwitch?.isChecked ?: prefs.getBoolean(MapLayerUtils.PREF_ZOOM_LOCK, true)
                            if (locked) map.limitViewToBounds(bounds)
                        }
                        override fun onScaleEnd(detector: StandardScaleGestureDetector) {}
                    })

                    map.addOnCameraIdleListener {
                        val locked = zoomSwitch?.isChecked ?: prefs.getBoolean(MapLayerUtils.PREF_ZOOM_LOCK, true)
                        if (locked) map.limitViewToBounds(bounds)
                    }
                }
            }
        )
    }

    private fun resolveBounds(file: File): LatLngBounds {
        return try {
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.query(
                    "metadata",
                    arrayOf("name", "value"),
                    "name=?",
                    arrayOf("bounds"),
                    null, null, null
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        val boundsStr = cursor.getString(1).split(",")
                        if (boundsStr.size == 4) {
                            return LatLngBounds.Builder()
                                .include(LatLng(boundsStr[1].toDouble(), boundsStr[0].toDouble()))
                                .include(LatLng(boundsStr[3].toDouble(), boundsStr[2].toDouble()))
                                .build()
                        }
                    }
                    DEFAULT_BOUNDS
                }
            }
        } catch (e: Exception) {
            DEFAULT_BOUNDS
        }
    }

    private fun resolveMinZoom(file: File): Int {
        return try {
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.query(
                    "metadata",
                    arrayOf("name", "value"),
                    "name=?",
                    arrayOf("minzoom"),
                    null, null, null
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getString(1).toIntOrNull()?.let { return it }
                    }
                    0
                }
            }
        } catch (e: Exception) {
            0
        }
    }
}
