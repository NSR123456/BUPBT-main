package com.example.tacker

import android.content.Context
import android.location.Location
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.Date

/**
 * Persists recorded GPS tracks as GPX 1.1 files and keeps a tiny JSON index
 * for the history screen.
 */
object TrackStorage {

    private const val INDEX_FILE = "tracks_index.json"
    const val GPX_VERSION = "1.1" // matches GPSLogger default (Topografix 1.1)

    data class TrackSummary(
        val id: Long,
        val name: String,
        val startTime: Long,
        val endTime: Long,
        val distanceMeters: Float,
        val pointsCount: Int,
        val gpxPath: String
    )

    fun saveTrack(context: Context, name: String, points: List<Location>): TrackSummary {
        require(points.isNotEmpty()) { "Cannot save an empty track" }

        val normalized = mutableListOf<Location>()
        var lastTime = 0L
        points.forEach { loc ->
            val copy = Location(loc)
            if (copy.time == 0L) {
                lastTime = if (lastTime == 0L) System.currentTimeMillis() else lastTime + 1000L
                copy.time = lastTime
            } else {
                lastTime = copy.time
            }
            normalized.add(copy)
        }

        val trackDir = ensureTrackDir(context)
        val now = System.currentTimeMillis()
        val safeName = sanitizeName(if (name.isBlank()) "Track" else name)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
        val gpxFile = File(trackDir, "${safeName}_$stamp.gpx")

        val gpxBody = buildGpx(normalized, safeName)
        gpxFile.writeText(gpxBody)

        val summary = TrackSummary(
            id = now,
            name = "$safeName $stamp",
            startTime = normalized.first().time,
            endTime = normalized.last().time,
            distanceMeters = calculateDistance(normalized),
            pointsCount = normalized.size,
            gpxPath = gpxFile.absolutePath
        )

        val updated = readIndex(trackDir).toMutableList().apply { add(0, summary) }
        writeIndex(trackDir, updated)
        return summary
    }

    fun listTracks(context: Context): List<TrackSummary> =
        readIndex(ensureTrackDir(context))

    // -------------------- Helpers ----------------------
    private fun ensureTrackDir(context: Context): File =
        File(context.filesDir, "tracks").apply { mkdirs() }

    private fun calculateDistance(points: List<Location>): Float {
        var dist = 0f
        for (i in 1 until points.size) {
            dist += points[i - 1].distanceTo(points[i])
        }
        return dist
    }

    private fun buildGpx(points: List<Location>, name: String): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        val builder = StringBuilder()
        builder.append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        builder.append("""<gpx version="$GPX_VERSION" creator="Tacker" xmlns="http://www.topografix.com/GPX/1/1">""")
            .append('\n')
        builder.append("<trk>\n")
        builder.append("<name>").append(name).append("</name>\n")
        builder.append("<trkseg>\n")

        points.forEach { loc ->
            builder.append(
                """<trkpt lat="${loc.latitude}" lon="${loc.longitude}">"""
            )
            builder.append("<time>").append(fmt.format(loc.time)).append("</time>")
            builder.append("</trkpt>\n")
        }

        builder.append("</trkseg>\n</trk>\n</gpx>")
        return builder.toString()
    }

    private fun readIndex(trackDir: File): List<TrackSummary> {
        val idxFile = File(trackDir, INDEX_FILE)
        if (!idxFile.exists()) return emptyList()

        val json = idxFile.readText()
        val arr = JSONArray(json)
        val result = mutableListOf<TrackSummary>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            result.add(
                TrackSummary(
                    id = obj.getLong("id"),
                    name = obj.getString("name"),
                    startTime = obj.getLong("startTime"),
                    endTime = obj.getLong("endTime"),
                    distanceMeters = obj.getDouble("distanceMeters").toFloat(),
                    pointsCount = obj.optInt("pointsCount", 0),
                    gpxPath = obj.getString("gpxPath")
                )
            )
        }
        return result
    }

    private fun writeIndex(trackDir: File, tracks: List<TrackSummary>) {
        val arr = JSONArray()
        tracks.forEach { t ->
            arr.put(
                JSONObject().apply {
                    put("id", t.id)
                    put("name", t.name)
                    put("startTime", t.startTime)
                    put("endTime", t.endTime)
                    put("distanceMeters", t.distanceMeters.toDouble())
                    put("pointsCount", t.pointsCount)
                    put("gpxPath", t.gpxPath)
                }
            )
        }
        File(trackDir, INDEX_FILE).writeText(arr.toString())
    }

    private fun sanitizeName(input: String): String =
        input.replace("[^A-Za-z0-9_\\-]".toRegex(), "_").ifBlank { "Track" }

    fun deleteTrack(context: Context, id: Long) {
        val dir = ensureTrackDir(context)
        val current = readIndex(dir)
        val summary = current.find { it.id == id }
        val list = current.filterNot { it.id == id }
        writeIndex(dir, list)
        // also delete GPX file if it exists
        summary?.let {
            val f = File(it.gpxPath)
            if (f.exists()) f.delete()
        }
    }
}
