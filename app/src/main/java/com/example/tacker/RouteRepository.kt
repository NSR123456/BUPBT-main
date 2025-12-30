package com.example.tacker

import android.content.Context
import org.json.JSONArray
import java.io.BufferedReader

object RouteRepository {
    private var cache: List<RouteMeta>? = null

    fun load(context: Context): List<RouteMeta> {
        cache?.let { return it }
        return try {
            val json = context.assets.open("routes/metadata.json").bufferedReader().use(BufferedReader::readText)
            val arr = JSONArray(json)
            val list = mutableListOf<RouteMeta>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val busNames = when {
                    o.has("bus_names") -> {
                        val ja = o.getJSONArray("bus_names")
                        (0 until ja.length()).map { ja.getString(it) }.filter { it.isNotBlank() }
                    }
                    o.has("bus_name") -> listOf(o.getString("bus_name"))
                    else -> emptyList()
                }
                val aliases = if (o.has("aliases")) {
                    val ja = o.getJSONArray("aliases")
                    (0 until ja.length()).map { ja.getString(it) }.filter { it.isNotBlank() }
                } else emptyList()

                list.add(
                    RouteMeta(
                        name = o.getString("name"),
                        file = o.getString("file"),
                        distanceKm = o.optDouble("distance_km", 0.0),
                        busNames = if (busNames.isNotEmpty()) busNames else listOf("Bus"),
                        busTimes = o.optJSONArray("bus_times")?.let { ja ->
                            (0 until ja.length()).map { ja.getString(it) }
                        } ?: emptyList(),
                        aliases = aliases,
                        live = o.optBoolean("live", false)
                    )
                )
            }
            cache = list
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun findByName(context: Context, name: String): RouteMeta? =
        load(context).find { it.name.equals(name, ignoreCase = true) }

    fun findByFile(context: Context, fileName: String): RouteMeta? {
        val base = fileName.substringAfterLast('/')
        return load(context).firstOrNull { it.file.substringAfterLast('/') == base }
    }

    fun findBestMatch(context: Context, name: String): RouteMeta? {
        val routes = load(context)
        val normalized = normalize(name)

        routes.firstOrNull {
            normalize(it.name) == normalized ||
                it.aliases.any { alias -> normalize(alias) == normalized }
        }?.let { return it }

        routes.firstOrNull {
            normalize(it.name).contains(normalized) ||
                it.aliases.any { alias -> normalize(alias).contains(normalized) }
        }?.let { return it }

        return null
    }

    fun findByDistance(context: Context, km: Double, toleranceKm: Double = 1000.0): RouteMeta? {
        if (km <= 0.0) return null
        val routes = load(context).filter { it.distanceKm > 0.0 }
        if (routes.isEmpty()) return null
        val best = routes.minByOrNull { kotlin.math.abs(it.distanceKm - km) } ?: return null
        return if (kotlin.math.abs(best.distanceKm - km) <= toleranceKm) best else null
    }

    private fun normalize(value: String): String =
        value.lowercase().replace("\\s+".toRegex(), "").replace("[^a-z0-9]".toRegex(), "")
}
