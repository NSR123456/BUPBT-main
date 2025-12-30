package com.example.tacker

import android.content.Context
import androidx.preference.PreferenceManager
import com.mapbox.geojson.Feature
import com.mapbox.geojson.FeatureCollection
import com.mapbox.geojson.Point
import org.json.JSONArray
import org.json.JSONObject

object PoiStore {

    private const val PREF_KEY_POIS = "custom_pois"

    /** Load all POIs from SharedPreferences */
    fun getAll(context: Context): MutableList<Poi> {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val json = prefs.getString(PREF_KEY_POIS, null) ?: return mutableListOf()

        val arr = JSONArray(json)
        val list = mutableListOf<Poi>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list.add(
                Poi(
                    id = o.getLong("id"),
                    name = o.getString("name"),
                    description = if (o.has("description")) o.getString("description") else null,
                    lat = o.getDouble("lat"),
                    lon = o.getDouble("lon")
                )
            )
        }
        return list
    }

    /** Save full list back to prefs */
    private fun saveAll(context: Context, pois: List<Poi>) {
        val arr = JSONArray()
        pois.forEach { poi ->
            val o = JSONObject()
            o.put("id", poi.id)
            o.put("name", poi.name)
            o.put("description", poi.description ?: "")
            o.put("lat", poi.lat)
            o.put("lon", poi.lon)
            arr.put(o)
        }

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putString(PREF_KEY_POIS, arr.toString()).apply()
    }

    /** Add one POI and persist */
    fun add(context: Context, poi: Poi) {
        val list = getAll(context)
        list.add(poi)
        saveAll(context, list)
    }

    /** Remove a POI by id */
    fun remove(context: Context, id: Long) {
        val list = getAll(context).filterNot { it.id == id }
        saveAll(context, list)
    }

    /** Convert all POIs to a FeatureCollection for MapLibre */
    fun toFeatureCollection(context: Context): FeatureCollection {
        val pois = getAll(context)
        val features = pois.map { poi ->
            Feature.fromGeometry(
                Point.fromLngLat(poi.lon, poi.lat)
            ).apply {
                addStringProperty("name", poi.name)
                addStringProperty("description", poi.description ?: "")
            }
        }
        return FeatureCollection.fromFeatures(features)
    }
}
