package com.example.tacker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.mapbox.mapboxsdk.style.sources.GeoJsonSource
import com.mapbox.geojson.FeatureCollection
import com.mapbox.geojson.LineString
import com.mapbox.geojson.Point
import com.mapbox.geojson.Feature



import com.mapbox.mapboxsdk.maps.Style
import org.xmlpull.v1.XmlPullParserFactory

object GpxUtils {

    data class GpxRoute(
        val name: String,
        val coordinates: List<Point>
    )

    private fun computeDistanceMeters(coords: List<Point>): Double {
        var dist = 0.0
        for (i in 1 until coords.size) {
            val p1 = coords[i - 1]
            val p2 = coords[i]
            dist += haversine(p1.latitude(), p1.longitude(), p2.latitude(), p2.longitude())
        }
        return dist
    }

    private fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val R = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
            Math.sin(dLon / 2) * Math.sin(dLon / 2)
        val c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
        return R * c
    }

    fun loadRoutesFromAssets(context: Context, folderName: String): List<GpxRoute> {
        val list = mutableListOf<GpxRoute>()
        val assetManager = context.assets

        val files = assetManager.list(folderName) ?: return emptyList()

        for (fileName in files) {
            if (!fileName.endsWith(".gpx")) continue

            val input = assetManager.open("$folderName/$fileName")
            val route = parseGpx(input.readBytes(), fileName)
            if (route != null) {
                val meta = RouteRepository.findByFile(context, "$folderName/$fileName")
                    ?: RouteRepository.findByFile(context, fileName)
                val displayName = meta?.name ?: route.name
                list.add(route.copy(name = displayName))
            }
        }

        return list
    }

    private fun parseGpx(bytes: ByteArray, defaultName: String): GpxRoute? {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(bytes.inputStream(), null)

        var insideTrk = false
        var insideTrkseg = false
        var name: String? = null
        val coords = mutableListOf<Point>()

        while (parser.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {

                org.xmlpull.v1.XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "name" -> name = parser.nextText()
                        "trk" -> insideTrk = true
                        "trkseg" -> if (insideTrk) insideTrkseg = true

                        "trkpt" -> if (insideTrkseg) {
                            val lat = parser.getAttributeValue(null, "lat")?.toDoubleOrNull()
                            val lon = parser.getAttributeValue(null, "lon")?.toDoubleOrNull()
                            if (lat != null && lon != null) {
                                coords.add(Point.fromLngLat(lon, lat))
                            }
                        }
                    }
                }

                org.xmlpull.v1.XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "trk" -> insideTrk = false
                        "trkseg" -> insideTrkseg = false
                    }
                }
            }
            parser.next()
        }

        if (coords.isEmpty()) return null

        return GpxRoute(name ?: defaultName, coords)
    }

    /** Adds routes + start markers + end markers */
    fun addRoutesToStyle(style: Style, routes: List<GpxRoute>) {
        RouteColorUtils.reset()

        routes.forEachIndexed { index, route ->

            val color = RouteColorUtils.nextColor()

            // ---- Line Layer ----
            val sourceId = "route-src-$index"
            val layerId = "route-layer-$index"

            val lineString = LineString.fromLngLats(route.coordinates)
            val distanceM = computeDistanceMeters(route.coordinates)

            val feature = Feature.fromGeometry(lineString).also {
                it.addStringProperty("route_name", route.name)
                it.addNumberProperty("distance_m", distanceM)
            }

            style.addSource(GeoJsonSource(sourceId, FeatureCollection.fromFeatures(listOf(feature))))

            style.addLayer(
                com.mapbox.mapboxsdk.style.layers.LineLayer(layerId, sourceId).withProperties(
                    com.mapbox.mapboxsdk.style.layers.PropertyFactory.lineColor(color),
                    com.mapbox.mapboxsdk.style.layers.PropertyFactory.lineWidth(4.0f)
                )
            )

            // ---- Start + End Markers ----
            addMarker(style, route.coordinates.first(), "start-$index", Color.GREEN)
            addMarker(style, route.coordinates.last(), "end-$index", Color.RED)
        }
    }

    /** Simple circle marker bitmap */
    private fun bitmapCircle(color: Int): Bitmap {
        val size = 32
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
        }

        canvas.drawCircle(size / 2f, size / 2f, size / 2.3f, paint)
        return bmp
    }

    private fun addMarker(style: Style, point: Point, id: String, color: Int) {
        val bmp = bitmapCircle(color)
        val iconId = "icon-$id"

        style.addImage(iconId, bmp)

        val srcId = "src-$id"
        val layerId = "layer-$id"

        style.addSource(
            GeoJsonSource(srcId, Feature.fromGeometry(point))
        )

        style.addLayer(
            com.mapbox.mapboxsdk.style.layers.SymbolLayer(layerId, srcId).withProperties(
                com.mapbox.mapboxsdk.style.layers.PropertyFactory.iconImage(iconId),
                com.mapbox.mapboxsdk.style.layers.PropertyFactory.iconAllowOverlap(true)
            )
        )
    }
}
