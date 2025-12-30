package com.example.tacker

import com.mapbox.mapboxsdk.maps.Style
import com.mapbox.mapboxsdk.style.layers.Property
import com.mapbox.mapboxsdk.style.layers.PropertyFactory

object MapLayerUtils {

    // SharedPreferences key for "show POIs" setting
    const val PREF_SHOW_POIS = "pref_show_pois"
    const val PREF_DEBUG_MODE = "pref_debug_mode"
    const val PREF_ZOOM_LOCK = "pref_zoom_lock"
    const val PREF_SHOW_LOCATION = "pref_show_location"

    // Layer IDs for POIs in your bright.json style
    // (these are the same ones you used in changeLanguage)
    private val POI_LAYERS = listOf(
        "poi-level-3",
        "poi-level-2",
        "poi-level-1"
    )
    private val CUSTOM_POI_LAYER = "custom-pois-layer"

    fun applyPoiVisibility(style: Style, showPois: Boolean) {
        val visibility = if (showPois) Property.VISIBLE else Property.NONE
        POI_LAYERS.forEach { id ->
            style.getLayer(id)?.setProperties(
                PropertyFactory.visibility(visibility)
            )
        }
        style.getLayer(CUSTOM_POI_LAYER)?.setProperties(
            PropertyFactory.visibility(visibility)
        )
    }
}
