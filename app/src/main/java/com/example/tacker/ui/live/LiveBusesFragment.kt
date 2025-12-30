package com.example.tacker.ui.live

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.tacker.DBUtils
import com.example.tacker.ErrorLog
import com.example.tacker.LiveBusLocation
import com.example.tacker.MbtilesStyleLoader
import com.example.tacker.R
import com.example.tacker.databinding.FragmentLiveBusesBinding
import com.mapbox.geojson.Feature
import com.mapbox.geojson.FeatureCollection
import com.mapbox.geojson.Point
import com.mapbox.mapboxsdk.camera.CameraUpdateFactory
import com.mapbox.mapboxsdk.geometry.LatLng
import com.mapbox.mapboxsdk.geometry.LatLngBounds
import com.mapbox.mapboxsdk.maps.MapboxMap
import com.mapbox.mapboxsdk.maps.Style
import com.mapbox.mapboxsdk.style.expressions.Expression
import com.mapbox.mapboxsdk.style.layers.CircleLayer
import com.mapbox.mapboxsdk.style.layers.PropertyFactory
import com.mapbox.mapboxsdk.style.layers.SymbolLayer
import com.mapbox.mapboxsdk.style.sources.GeoJsonSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class LiveBusesFragment : Fragment() {

    companion object {
        private const val TAG = "LiveBusesFragment"
        private const val MBTILES_NAME = "dhaka2.mbtiles"
        
        // Heatmap/trail source and layers
        private const val TRAIL_SOURCE_ID = "live-trail-source"
        private const val HEATMAP_LAYER_ID = "live-heatmap-layer"
        private const val TRAIL_CIRCLE_LAYER_ID = "live-trail-circle-layer"
        
        // Current position markers
        private const val BUS_SOURCE_ID = "live-buses-source"
        private const val BUS_LAYER_ID = "live-buses-layer"
        
        private const val REFRESH_INTERVAL_MS = 5_000L // 5 seconds for more real-time feel
    }

    private var _binding: FragmentLiveBusesBinding? = null
    private val binding get() = _binding!!

    private var map: MapboxMap? = null
    private lateinit var loader: MbtilesStyleLoader
    private var mapViewBundle: Bundle? = null

    private val liveBuses = mutableListOf<LiveBusLocation>()
    private val allTrailPoints = mutableListOf<LiveBusLocation>() // All points for heatmap
    private val routeNameCache = mutableMapOf<String, String>()
    private var adapter: LiveBusAdapter? = null
    private var filterRouteName: String? = null  // Route to focus on (from navigation arg)

    private val refreshHandler = Handler(Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            if (_binding != null) {
                fetchLiveBuses()
                refreshHandler.postDelayed(this, REFRESH_INTERVAL_MS)
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        mapViewBundle = savedInstanceState?.getBundle("map_view_state")
        _binding = FragmentLiveBusesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Get route filter from navigation argument
        filterRouteName = arguments?.getString("route_name")

        binding.liveMapView.onCreate(mapViewBundle)

        // Setup RecyclerView
        adapter = LiveBusAdapter(liveBuses) { bus ->
            centerOnBus(bus)
        }
        binding.liveBusList.layoutManager = LinearLayoutManager(requireContext())
        binding.liveBusList.adapter = adapter

        // Refresh button
        binding.btnRefresh.setOnClickListener {
            fetchLiveBuses()
        }

        // Initialize map
        binding.liveMapView.getMapAsync { mapboxMap ->
            map = mapboxMap

            loader = MbtilesStyleLoader(
                context = requireContext(),
                map = mapboxMap,
                zoomSwitch = null,
                debugSwitch = null,
                onStyleLoaded = { style ->
                    initLayers(style)
                    fetchLiveBuses()
                }
            )
            loader.loadFromAssets(MBTILES_NAME)
        }
    }

    private fun initLayers(style: Style) {
        // === TRAIL/HEATMAP SOURCE (all historical points) ===
        if (style.getSource(TRAIL_SOURCE_ID) == null) {
            style.addSource(GeoJsonSource(TRAIL_SOURCE_ID, FeatureCollection.fromFeatures(emptyList())))
        }

        // === HEATMAP LAYER - shows density of points ===
        if (style.getLayer(HEATMAP_LAYER_ID) == null) {
            style.addLayer(
                CircleLayer(HEATMAP_LAYER_ID, TRAIL_SOURCE_ID)
                    .withProperties(
                        // Circle radius based on zoom - smaller for less clutter
                        PropertyFactory.circleRadius(
                            Expression.interpolate(
                                Expression.linear(),
                                Expression.zoom(),
                                Expression.stop(8, 2f),
                                Expression.stop(12, 4f),
                                Expression.stop(16, 7f)
                            )
                        ),
                        // Color based on recency (property "age" 0-1)
                        PropertyFactory.circleColor(
                            Expression.interpolate(
                                Expression.linear(),
                                Expression.get("age"),
                                Expression.stop(0f, Color.parseColor("#FF5722")),  // Recent: orange-red
                                Expression.stop(0.5f, Color.parseColor("#FFC107")), // Mid: yellow
                                Expression.stop(1f, Color.parseColor("#4CAF50"))    // Old: green
                            )
                        ),
                        PropertyFactory.circleOpacity(
                            Expression.interpolate(
                                Expression.linear(),
                                Expression.get("age"),
                                Expression.stop(0f, 0.8f),
                                Expression.stop(1f, 0.3f)
                            )
                        ),
                        PropertyFactory.circleBlur(0.5f)
                    )
            )
        }

        // === CURRENT POSITION SOURCE ===
        if (style.getSource(BUS_SOURCE_ID) == null) {
            style.addSource(GeoJsonSource(BUS_SOURCE_ID, FeatureCollection.fromFeatures(emptyList())))
        }
        
        // Add bus marker icon
        if (style.getImage("bus-marker-icon") == null) {
            val drawable = androidx.core.content.ContextCompat.getDrawable(requireContext(), R.drawable.ic_bus_marker)
            if (drawable != null) {
                val sizePx = (40 * resources.displayMetrics.density).toInt()
                val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                drawable.setBounds(0, 0, sizePx, sizePx)
                drawable.draw(canvas)
                style.addImage("bus-marker-icon", bitmap)
            }
        }

        // === CURRENT POSITION LAYER - shows latest position per bus with bus icon ===
        if (style.getLayer(BUS_LAYER_ID) == null) {
            style.addLayer(
                SymbolLayer(BUS_LAYER_ID, BUS_SOURCE_ID)
                    .withProperties(
                        PropertyFactory.iconImage("bus-marker-icon"),
                        PropertyFactory.iconSize(0.8f),
                        PropertyFactory.iconAllowOverlap(true),
                        PropertyFactory.iconIgnorePlacement(true),
                        PropertyFactory.textField("{route_name}"),
                        PropertyFactory.textSize(11f),
                        PropertyFactory.textColor(Color.BLACK),
                        PropertyFactory.textFont(arrayOf("Arial Unicode Regular")),
                        PropertyFactory.textOffset(arrayOf(0f, 2.0f)),
                        PropertyFactory.textAnchor("top"),
                        PropertyFactory.textAllowOverlap(true),
                        PropertyFactory.textHaloColor(Color.WHITE),
                        PropertyFactory.textHaloWidth(1.5f)
                    )
            )
        }
    }

    private fun fetchLiveBuses() {
        val b = _binding ?: return
        b.loadingIndicator.visibility = View.VISIBLE

        lifecycleScope.launch {
            try {
                // Fetch all points from last 10 minutes for the trail
                val allPoints = withContext(Dispatchers.IO) {
                    DBUtils.fetchAllLivePoints(withinMinutes = 10)
                }
                
                // Get latest position per session
                val latestBuses = withContext(Dispatchers.IO) {
                    DBUtils.fetchLiveBuses(withinMinutes = 5)
                }

                // Resolve route names
                for (bus in latestBuses) {
                    if (!routeNameCache.containsKey(bus.route_id)) {
                        val routeInfo = withContext(Dispatchers.IO) {
                            DBUtils.getRouteInfo(bus.route_id)
                        }
                        val name = routeInfo?.name ?: "Route ${bus.route_id.take(8)}"
                        routeNameCache[bus.route_id] = name
                    }
                }

                withContext(Dispatchers.Main) {
                    if (_binding != null) {
                        updateTrailPoints(allPoints)
                        updateBuses(latestBuses)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error fetching live buses", e)
                ErrorLog.logException(TAG, "Failed to fetch live buses", e)
                withContext(Dispatchers.Main) {
                    if (_binding != null && context != null) {
                        Toast.makeText(context, "Failed to fetch live buses", Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                withContext(Dispatchers.Main) {
                    _binding?.let {
                        it.loadingIndicator.visibility = View.GONE
                        updateLastUpdatedLabel()
                    }
                }
            }
        }
    }

    private fun updateTrailPoints(points: List<LiveBusLocation>) {
        allTrailPoints.clear()
        allTrailPoints.addAll(points)
        
        val style = map?.style ?: return
        val source = style.getSourceAs<GeoJsonSource>(TRAIL_SOURCE_ID) ?: return
        
        val now = System.currentTimeMillis()
        val maxAge = 10 * 60 * 1000L // 10 minutes in ms
        
        val features = points.mapNotNull { point ->
            try {
                val pointTime = parseTimestamp(point.ts)
                val age = ((now - pointTime).toFloat() / maxAge).coerceIn(0f, 1f)
                
                Feature.fromGeometry(Point.fromLngLat(point.lon, point.lat)).apply {
                    addNumberProperty("age", age)
                    addStringProperty("session_id", point.session_id)
                }
            } catch (e: Exception) {
                null
            }
        }
        
        source.setGeoJson(FeatureCollection.fromFeatures(features))
        Log.d(TAG, "Updated trail with ${features.size} points")
    }

    private fun updateBuses(buses: List<LiveBusLocation>) {
        liveBuses.clear()
        liveBuses.addAll(buses)
        adapter?.notifyDataSetChanged()

        val b = _binding ?: return
        b.busCountLabel.text = "Active buses: ${buses.size}"

        if (buses.isEmpty()) {
            b.liveEmpty.visibility = View.VISIBLE
            b.liveBusList.visibility = View.GONE
        } else {
            b.liveEmpty.visibility = View.GONE
            b.liveBusList.visibility = View.VISIBLE
        }

        updateMapMarkers(buses)
        
        // If we have a route filter, focus on buses for that route
        if (filterRouteName != null && buses.isNotEmpty()) {
            val matchingBuses = buses.filter { bus ->
                val routeName = bus.route_name ?: routeNameCache[bus.route_id]
                routeName?.contains(filterRouteName!!, ignoreCase = true) == true
            }
            if (matchingBuses.isNotEmpty()) {
                // Focus on the first matching bus
                centerOnBus(matchingBuses.first())
                filterRouteName = null  // Only auto-focus once
            }
        }
    }

    private fun updateMapMarkers(buses: List<LiveBusLocation>) {
        val style = map?.style ?: return
        val source = style.getSourceAs<GeoJsonSource>(BUS_SOURCE_ID) ?: return

        val features = buses.map { bus ->
            val routeName = bus.route_name ?: routeNameCache[bus.route_id] ?: "Bus"
            Feature.fromGeometry(Point.fromLngLat(bus.lon, bus.lat)).apply {
                addStringProperty("route_name", routeName)
                addStringProperty("session_id", bus.session_id)
            }
        }

        source.setGeoJson(FeatureCollection.fromFeatures(features))

        // Fit camera to show all buses (only on first load or if requested)
        if (buses.isNotEmpty() && allTrailPoints.size <= buses.size) {
            fitCameraToBuses(buses)
        }
    }
    
    private fun fitCameraToBuses(buses: List<LiveBusLocation>) {
        if (buses.isEmpty()) return
        
        if (buses.size == 1) {
            val bus = buses.first()
            map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(bus.lat, bus.lon), 14.0))
        } else {
            val boundsBuilder = LatLngBounds.Builder()
            buses.forEach { boundsBuilder.include(LatLng(it.lat, it.lon)) }
            try {
                map?.animateCamera(CameraUpdateFactory.newLatLngBounds(boundsBuilder.build(), 100))
            } catch (e: Exception) {
                Log.w(TAG, "Could not fit bounds", e)
            }
        }
    }

    private fun centerOnBus(bus: LiveBusLocation) {
        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(bus.lat, bus.lon), 16.0))
    }

    private fun updateLastUpdatedLabel() {
        val df = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        _binding?.lastUpdated?.text = "Last updated: ${df.format(Date())}"
    }
    
    private fun parseTimestamp(ts: String): Long {
        return try {
            // Try with milliseconds first
            val df = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US)
            df.timeZone = TimeZone.getTimeZone("UTC")
            df.parse(ts.replace("Z", "").replace("+00:00", ""))?.time ?: System.currentTimeMillis()
        } catch (e: Exception) {
            try {
                // Try without milliseconds
                val df2 = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
                df2.timeZone = TimeZone.getTimeZone("UTC")
                df2.parse(ts.replace("Z", "").replace("+00:00", ""))?.time ?: System.currentTimeMillis()
            } catch (e2: Exception) {
                System.currentTimeMillis()
            }
        }
    }

    // ==================== LIFECYCLE ====================

    override fun onStart() {
        super.onStart()
        _binding?.liveMapView?.onStart()
    }

    override fun onResume() {
        super.onResume()
        _binding?.liveMapView?.onResume()
        refreshHandler.post(refreshRunnable)
    }

    override fun onPause() {
        _binding?.liveMapView?.onPause()
        refreshHandler.removeCallbacks(refreshRunnable)
        super.onPause()
    }

    override fun onStop() {
        _binding?.liveMapView?.onStop()
        super.onStop()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        _binding?.liveMapView?.onLowMemory()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        _binding?.let {
            val mapState = Bundle()
            it.liveMapView.onSaveInstanceState(mapState)
            outState.putBundle("map_view_state", mapState)
        }
    }

    override fun onDestroyView() {
        refreshHandler.removeCallbacks(refreshRunnable)
        _binding?.liveMapView?.onDestroy()
        _binding = null
        super.onDestroyView()
    }

    // ==================== ADAPTER ====================

    inner class LiveBusAdapter(
        private val buses: List<LiveBusLocation>,
        private val onLocateClick: (LiveBusLocation) -> Unit
    ) : RecyclerView.Adapter<LiveBusAdapter.ViewHolder>() {

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val routeName: TextView = view.findViewById(R.id.routeName)
            val lastSeen: TextView = view.findViewById(R.id.lastSeen)
            val liveIndicator: View = view.findViewById(R.id.liveIndicator)
            val btnLocate: com.google.android.material.button.MaterialButton = view.findViewById(R.id.btnLocate)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_live_bus, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val bus = buses[position]
            val routeName = bus.route_name ?: routeNameCache[bus.route_id] ?: "Unknown Route"

            holder.routeName.text = routeName
            holder.lastSeen.text = "Last seen: ${formatTimeAgo(bus.ts)}"

            val isRecent = isRecentUpdate(bus.ts, 2)
            holder.liveIndicator.setBackgroundResource(
                if (isRecent) R.drawable.live_indicator_green else R.drawable.live_indicator_red
            )

            holder.btnLocate.setOnClickListener { onLocateClick(bus) }
            holder.itemView.setOnClickListener { onLocateClick(bus) }
        }

        override fun getItemCount(): Int = buses.size

        private fun formatTimeAgo(ts: String): String {
            return try {
                val time = parseTimestamp(ts)
                val diffMs = System.currentTimeMillis() - time
                val diffSec = diffMs / 1000
                val diffMin = diffSec / 60

                when {
                    diffMin < 1 -> "Just now"
                    diffMin < 60 -> "$diffMin min ago"
                    else -> "${diffMin / 60}h ${diffMin % 60}m ago"
                }
            } catch (e: Exception) {
                ts
            }
        }

        private fun isRecentUpdate(ts: String, withinMinutes: Int): Boolean {
            return try {
                val time = parseTimestamp(ts)
                val diffMs = System.currentTimeMillis() - time
                diffMs < withinMinutes * 60 * 1000L
            } catch (e: Exception) {
                false
            }
        }
    }
}
