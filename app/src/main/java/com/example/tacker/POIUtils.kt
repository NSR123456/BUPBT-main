package com.example.tacker

import android.content.Context
import android.content.SharedPreferences
import com.mapbox.geojson.Feature
import com.mapbox.geojson.FeatureCollection
import com.mapbox.geojson.Point

object POIUtils {
    private const val PREF_NAME = "custom_pois"
    private const val KEY_POIS = "pois_json"

    data class CustomPoi(
        val id: String,
        val name: String,
        val lat: Double,
        val lon: Double
    )

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun savePoi(context: Context, poi: CustomPoi) {
        val list = loadPois(context).toMutableList()
        list.add(poi)
        val fc = FeatureCollection.fromFeatures(
            list.map {
                Feature.fromGeometry(
                    Point.fromLngLat(it.lon, it.lat)
                ).apply {
                    addStringProperty("name", it.name)
                    addStringProperty("id", it.id)
                }
            }
        )
        prefs(context).edit().putString(KEY_POIS, fc.toJson()).apply()
    }

    fun loadPois(context: Context): List<CustomPoi> {
        val json = prefs(context).getString(KEY_POIS, null) ?: return emptyList()
        val fc = FeatureCollection.fromJson(json)
        return fc.features()?.map {
            CustomPoi(
                id = it.getStringProperty("id"),
                name = it.getStringProperty("name"),
                lat = (it.geometry() as Point).latitude(),
                lon = (it.geometry() as Point).longitude()
            )
        } ?: emptyList()
    }
}
