package com.example.tacker.ui.home

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import com.example.tacker.*
import com.example.tacker.databinding.FragmentHomeBinding
import com.example.tacker.databinding.BottomSheetRouteBinding
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.mapbox.mapboxsdk.camera.CameraUpdateFactory
import com.mapbox.mapboxsdk.geometry.LatLng
import com.mapbox.mapboxsdk.location.LocationComponentActivationOptions
import com.mapbox.mapboxsdk.location.modes.CameraMode
import com.mapbox.mapboxsdk.location.modes.RenderMode
import com.mapbox.mapboxsdk.maps.MapboxMap
import com.mapbox.mapboxsdk.maps.Style
import com.mapbox.mapboxsdk.style.layers.PropertyFactory
import com.mapbox.mapboxsdk.style.sources.GeoJsonSource
import java.util.ArrayDeque
import android.graphics.RectF
import android.util.Log
import android.annotation.SuppressLint
import androidx.navigation.fragment.findNavController


class HomeFragment : Fragment() {

    companion object {
        const val MBTILES_NAME = "dhaka2.mbtiles"

        private const val POI_SOURCE_ID = "custom-pois-source"
        private const val POI_LAYER_ID = "custom-pois-layer"
        private const val TAG = "HomeFragment"
    }

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    private var map: MapboxMap? = null
    private lateinit var loader: MbtilesStyleLoader
    private val fusedClient by lazy { LocationServices.getFusedLocationProviderClient(requireContext()) }
    private val speedWindow = ArrayDeque<Float>()
    private var pendingPoi: LatLng? = null
    private var mapViewBundle: Bundle? = null

    private val speedCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            val accuracy = if (loc.hasAccuracy()) loc.accuracy else Float.MAX_VALUE
            if (accuracy > 50f) return // ignore noisy fixes

            val rawSpeedMps = if (loc.hasSpeed()) loc.speed else 0f
            val filteredSpeedMps = if (rawSpeedMps < 0.5f) 0f else rawSpeedMps // clamp tiny drift
            val speedKmh = filteredSpeedMps * 3.6f
            smoothAndRenderSpeed(speedKmh)
        }
    }

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted: Boolean ->
            if (isGranted) {
                map?.style?.let {
                    enableLocationComponent(it)
                    applyLocationPref(it)
                }
                startSpeedUpdates()
            } else {
                val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
                prefs.edit().putBoolean(MapLayerUtils.PREF_SHOW_LOCATION, false).apply()
                map?.style?.let { applyLocationPref(it) }
                val isViewer = RoleManager.getRole(requireContext()) == RoleManager.ROLE_VIEWER
                // For viewers, silently disable location; no toasts
                if (!isViewer) {
                    Toast.makeText(requireContext(), "Location permission not granted", Toast.LENGTH_LONG).show()
                }
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        mapViewBundle = savedInstanceState?.getBundle("map_view_state")
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.mapView.onCreate(mapViewBundle)

        arguments?.let { args ->
            if (args.containsKey("poi_lat") && args.containsKey("poi_lon")) {
                pendingPoi = LatLng(args.getDouble("poi_lat"), args.getDouble("poi_lon"))
            }
        }
        findNavController().previousBackStackEntry?.savedStateHandle?.getLiveData<Bundle>("poi_center")
            ?.observe(viewLifecycleOwner) { bundle ->
                val lat = bundle.getDouble("lat")
                val lon = bundle.getDouble("lon")
                pendingPoi = LatLng(lat, lon)
                centerToPendingPoi()
            }
        findNavController().currentBackStackEntry?.savedStateHandle?.getLiveData<Bundle>("poi_center")
            ?.observe(viewLifecycleOwner) { bundle ->
                val lat = bundle.getDouble("lat")
                val lon = bundle.getDouble("lon")
                pendingPoi = LatLng(lat, lon)
                centerToPendingPoi()
            }

        binding.mapView.getMapAsync { mapboxMap ->

            map = mapboxMap

            // MAP CLICK LISTENER (routes only)
            mapboxMap.addOnMapClickListener { latLng ->
                handleMapClick(latLng)
            }
            // Long press for POIs
            mapboxMap.addOnMapLongClickListener { latLng ->
                showPlaceInfoDialog(latLng.latitude, latLng.longitude)
                true
            }

            // Style loader with style callback
            loader = MbtilesStyleLoader(
                context = requireContext(),
                map = mapboxMap,
                zoomSwitch = binding.lockZoomSwitch,
                debugSwitch = binding.debugModeSwitch,
                onStyleLoaded = { style ->
                    initPoiLayer(style)
                    enableLocationComponent(style)
                    applyLocationPref(style)
                }
            )

            loader.loadFromAssets(MBTILES_NAME)

            setupUiControls()
            centerToPendingPoi()
        }
    }

    private fun enableLocationComponent(style: Style) {
        val hasPerm = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val isViewer = RoleManager.getRole(requireContext()) == RoleManager.ROLE_VIEWER
        if (!hasPerm && isViewer) {
            val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
            prefs.edit().putBoolean(MapLayerUtils.PREF_SHOW_LOCATION, false).apply()
            Toast.makeText(requireContext(), "Location is off. Enable it in App Info > Permissions to show your dot.", Toast.LENGTH_LONG).show()
            return
        }

        if (hasPerm) {
            val locationComponent = map?.locationComponent ?: return
            val locationComponentActivationOptions = LocationComponentActivationOptions
                .builder(requireContext(), style)
                .build()

            locationComponent.activateLocationComponent(locationComponentActivationOptions)
            val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
            val showLocation = prefs.getBoolean(MapLayerUtils.PREF_SHOW_LOCATION, true)
            locationComponent.isLocationComponentEnabled = showLocation
            // Avoid auto-centering to unknown GPS; user can tap locate to follow
            locationComponent.cameraMode = CameraMode.NONE
            locationComponent.renderMode = RenderMode.COMPASS
        } else {
            requestPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    // --------------------- ROUTE & POI TAP HANDLER ----------------------
    private fun handleMapClick(latLng: LatLng): Boolean {
        val m = map ?: return false
        val style = m.style ?: return false
        val screenPoint = m.projection.toScreenLocation(latLng)
        val tolerance = 32f
        val box = RectF(
            screenPoint.x - tolerance,
            screenPoint.y - tolerance,
            screenPoint.x + tolerance,
            screenPoint.y + tolerance
        )

        // 1) Check route tap
        val routeLayers = style.layers
            .map { it.id }
            .filter { it.startsWith("route-layer-") }
            .toTypedArray()

        if (routeLayers.isNotEmpty()) {
            val features = m.queryRenderedFeatures(box, *routeLayers)
            if (features.isNotEmpty()) {
                val f = features[0]

                val name = if (f.hasProperty("route_name"))
                    f.getStringProperty("route_name") else "Route"

                val meters = if (f.hasProperty("distance_m"))
                    f.getNumberProperty("distance_m").toDouble() else 0.0

                showRouteBottomSheet(name, meters)
                return true
            }
        }
        return true
    }

    // ---------------------- POI DIALOGS ------------------------
    private fun showPlaceInfoDialog(lat: Double, lon: Double) {
        androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle("Place info")
            .setMessage("Lat: %.6f\nLon: %.6f".format(lat, lon))
            .setNegativeButton("Close", null)
            .setPositiveButton("Add favourite") { _, _ ->
                showAddFavouriteDialog(lat, lon)
            }
            .show()
    }

    private fun showAddFavouriteDialog(lat: Double, lon: Double) {
        val container = LayoutInflater.from(requireContext()).inflate(android.R.layout.simple_list_item_2, null)
        val nameInput = android.widget.EditText(requireContext()).apply { hint = "Name" }
        val descInput = android.widget.EditText(requireContext()).apply { hint = "Description" }
        val layout = android.widget.LinearLayout(requireContext()).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(24, 8, 24, 0)
            addView(nameInput)
            addView(descInput)
        }

        androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle("Add favourite")
            .setView(layout)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val name = nameInput.text.toString().ifBlank {
                    "Favourite (%.5f, %.5f)".format(lat, lon)
                }
                val desc = descInput.text.toString().ifBlank { null }

                val poi = Poi(
                    id = System.currentTimeMillis(),
                    name = name,
                    description = desc,
                    lat = lat,
                    lon = lon
                )

                PoiStore.add(requireContext(), poi)

                val s = map?.style ?: return@setPositiveButton
                refreshPoiSource(s)

                Toast.makeText(requireContext(), "Saved: $name", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    // -------------------------- POI LAYERS ------------------------------
    private fun initPoiLayer(style: Style) {
        // Ensure source
        val collection = PoiStore.toFeatureCollection(requireContext())
        val count = collection.features()?.size ?: 0
        Log.d(TAG, "POI init, count=$count features=${collection.features()?.map { it.properties()?.get("name") }}")
        if (style.getSource(POI_SOURCE_ID) == null) {
            style.addSource(GeoJsonSource(POI_SOURCE_ID, collection))
            Log.d(TAG, "POI source added")
        } else {
            style.getSourceAs<GeoJsonSource>(POI_SOURCE_ID)?.setGeoJson(collection)
            Log.d(TAG, "POI source updated")
        }

        // Ensure icon image (simple red circle for reliability)
        if (style.getImage("custom-poi-icon") == null) {
            val tintColor = android.graphics.Color.parseColor("#9E1212")
            val dr = ContextCompat.getDrawable(requireContext(), R.drawable.ic_poi_pin)
            val sizePx = (32 * resources.displayMetrics.density).toInt().coerceAtLeast(24)
            val bmp = if (dr != null) {
                dr.setTint(tintColor)
                android.graphics.Bitmap.createBitmap(sizePx, sizePx, android.graphics.Bitmap.Config.ARGB_8888).apply {
                    val c = android.graphics.Canvas(this)
                    dr.setBounds(0, 0, c.width, c.height)
                    dr.draw(c)
                }
            } else {
                android.graphics.Bitmap.createBitmap(sizePx, sizePx, android.graphics.Bitmap.Config.ARGB_8888).apply {
                    val c = android.graphics.Canvas(this)
                    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = tintColor
                        this.style = android.graphics.Paint.Style.FILL
                    }
                    c.drawCircle(sizePx / 2f, sizePx / 2f, sizePx / 2.4f, p)
                }
            }
            style.addImage("custom-poi-icon", bmp)
            Log.d(TAG, "POI icon added (vector tint success=${dr != null}) size=$sizePx")
        }

        // Remove existing layer to avoid stale props and re-add on top
        style.getLayer(POI_LAYER_ID)?.let { style.removeLayer(it) }
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val showPois = prefs.getBoolean(MapLayerUtils.PREF_SHOW_POIS, true)
        Log.d(TAG, "POI layer visibility pref=$showPois")

        style.addLayer(
            com.mapbox.mapboxsdk.style.layers.SymbolLayer(POI_LAYER_ID, POI_SOURCE_ID)
                .withProperties(
                    PropertyFactory.iconImage("custom-poi-icon"),
                    PropertyFactory.iconSize(1.0f),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                    PropertyFactory.iconAnchor("bottom"),
                    PropertyFactory.textField("{name}"),
                    PropertyFactory.textSize(12f),
                    PropertyFactory.textColor(android.graphics.Color.BLACK),
                    PropertyFactory.textFont(arrayOf("Arial Unicode Regular")),
                    PropertyFactory.textAllowOverlap(true),
                    PropertyFactory.textIgnorePlacement(true),
                    PropertyFactory.textOptional(true),
                    PropertyFactory.textAnchor("bottom"),
                    PropertyFactory.textOffset(arrayOf(0f, 0.6f)),
                    PropertyFactory.textHaloColor(android.graphics.Color.WHITE),
                    PropertyFactory.textHaloWidth(1.0f),
                    PropertyFactory.visibility(
                        if (showPois) com.mapbox.mapboxsdk.style.layers.Property.VISIBLE
                        else com.mapbox.mapboxsdk.style.layers.Property.NONE
                    )
                )
        )
        Log.d(TAG, "POI layer added")
    }

    private fun refreshPoiSource(style: Style) {
        val collection = PoiStore.toFeatureCollection(requireContext())
        val existing = style.getSourceAs<GeoJsonSource>(POI_SOURCE_ID)
        if (existing != null) {
            existing.setGeoJson(collection)
            Log.d(TAG, "POI source refreshed count=${collection.features()?.size ?: 0}")
        } else {
            style.addSource(GeoJsonSource(POI_SOURCE_ID, collection))
            initPoiLayer(style)
            Log.d(TAG, "POI source missing; re-init")
        }
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val showPois = prefs.getBoolean(MapLayerUtils.PREF_SHOW_POIS, true)
        Log.d(TAG, "POI refresh visibility=$showPois")
        style.getLayer(POI_LAYER_ID)?.setProperties(
            PropertyFactory.visibility(if (showPois) com.mapbox.mapboxsdk.style.layers.Property.VISIBLE else com.mapbox.mapboxsdk.style.layers.Property.NONE),
            PropertyFactory.textField("{name}"),
            PropertyFactory.textColor(android.graphics.Color.BLACK),
            PropertyFactory.textFont(arrayOf("Arial Unicode Regular")),
            PropertyFactory.textOptional(true)
        )
        Log.d(TAG, "POI layer visibility updated to $showPois")
    }

    // ---------------------- UI CONTROLS ------------------------
    private fun setupUiControls() {
        val m = map ?: return

        binding.btnZoomIn.setOnClickListener {
            m.animateCamera(CameraUpdateFactory.zoomIn())
        }

        binding.btnZoomOut.setOnClickListener {
            m.animateCamera(CameraUpdateFactory.zoomOut())
        }

        binding.btnLocate.setOnClickListener {
            val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
            val showLocationPref = prefs.getBoolean(MapLayerUtils.PREF_SHOW_LOCATION, true)
            
            // Check if "Show my dot" setting is off
            if (!showLocationPref) {
                Toast.makeText(requireContext(), "Location dot is disabled. Enable 'Show my position' in Settings > Map settings.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            
            // Check if device location is enabled
            val locationManager = requireContext().getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
            val isGpsEnabled = locationManager.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)
            val isNetworkEnabled = locationManager.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
            if (!isGpsEnabled && !isNetworkEnabled) {
                Toast.makeText(requireContext(), "Device location is off. Please enable GPS in your device settings.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            
            // Check app permission
            val hasPerm = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (!hasPerm) {
                Toast.makeText(requireContext(), "Location permission not granted. Enable it in App Info > Permissions.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            m.style?.let {
                enableLocationComponent(it)
                applyLocationPref(it)
            }
            val locationComponent = m.locationComponent
            try {
                locationComponent.cameraMode = CameraMode.TRACKING
            } catch (_: Exception) {
                Toast.makeText(requireContext(), "Location is not ready yet. Try again in a moment.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val last = locationComponent.lastKnownLocation
            if (last != null) {
                m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(last.latitude, last.longitude), 14.5))
            } else {
                m.animateCamera(CameraUpdateFactory.newLatLngZoom(DEFAULT_CENTER, 11.0))
            }
        }
    }

    // ---------------------- LIFECYCLE --------------------------
    override fun onStart() { super.onStart(); binding.mapView.onStart() }
    override fun onResume() {
        super.onResume()
        binding.mapView.onResume()

        val m = map ?: return
        val style = m.style ?: return
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val showPois = prefs.getBoolean(MapLayerUtils.PREF_SHOW_POIS, true)
        MapLayerUtils.applyPoiVisibility(style, showPois)
        refreshPoiSource(style)
        applyLocationPref(style)
        startSpeedUpdates()
        centerToPendingPoi()
    }
    override fun onPause() { binding.mapView.onPause(); stopSpeedUpdates(); super.onPause() }
    override fun onStop() { binding.mapView.onStop(); stopSpeedUpdates(); super.onStop() }
    override fun onLowMemory() { super.onLowMemory(); binding.mapView.onLowMemory() }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        _binding?.let {
            val mapState = Bundle()
            it.mapView.onSaveInstanceState(mapState)
            outState.putBundle("map_view_state", mapState)
        }
    }
    override fun onDestroyView() {
        binding.mapView.onDestroy()
        _binding = null
        super.onDestroyView()
    }

    @SuppressLint("MissingPermission")
    private fun startSpeedUpdates() {
        val hasPerm = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val isViewer = RoleManager.getRole(requireContext()) == RoleManager.ROLE_VIEWER
        if (!hasPerm && isViewer) {
            Toast.makeText(requireContext(), "Location is off. Enable it in App Info > Permissions to show your dot.", Toast.LENGTH_LONG).show()
            return
        }
        if (!hasPerm) return

        val request = LocationRequest.create().apply {
            interval = 1000L
            fastestInterval = 500L
            smallestDisplacement = 1f
            priority = LocationRequest.PRIORITY_HIGH_ACCURACY
        }

        try {
            fusedClient.requestLocationUpdates(request, speedCallback, Looper.getMainLooper())
        } catch (_: SecurityException) { }
    }

    private fun stopSpeedUpdates() {
        fusedClient.removeLocationUpdates(speedCallback)
        speedWindow.clear()
    }

    private fun smoothAndRenderSpeed(speedKmh: Float) {
        // Keep last 5 samples to smooth noise
        if (speedWindow.size >= 5) speedWindow.removeFirst()
        speedWindow.add(speedKmh)
        val avg = speedWindow.average().toFloat()
        binding.speedValue.text = "${"%.1f".format(avg)} km/h"
    }

    @SuppressLint("MissingPermission")
    private fun applyLocationPref(_style: Style) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        var showLocation = prefs.getBoolean(MapLayerUtils.PREF_SHOW_LOCATION, true)
        val hasPermission = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) {
            if (showLocation) {
                prefs.edit().putBoolean(MapLayerUtils.PREF_SHOW_LOCATION, false).apply()
            }
            binding.speedCard.visibility = View.GONE
            stopSpeedUpdates()
            map?.animateCamera(CameraUpdateFactory.newLatLngZoom(DEFAULT_CENTER, 11.0))
            return
        }
        
        // Check if device location is enabled when setting is on
        if (showLocation) {
            val locationManager = requireContext().getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
            val isGpsEnabled = locationManager.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)
            val isNetworkEnabled = locationManager.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
            if (!isGpsEnabled && !isNetworkEnabled) {
                Toast.makeText(requireContext(), "Device location is off. Enable GPS to show your position on the map.", Toast.LENGTH_LONG).show()
            }
        }

        val locationComponent = map?.locationComponent ?: return
        try {
            locationComponent.isLocationComponentEnabled = showLocation
        } catch (_: Exception) {
            Log.w(TAG, "Location component not initialized; skipping applyLocationPref")
            return
        }
        binding.speedCard.visibility = if (showLocation) View.VISIBLE else View.GONE
        if (!showLocation) {
            stopSpeedUpdates()
            map?.animateCamera(CameraUpdateFactory.newLatLngZoom(DEFAULT_CENTER, 11.0))
        } else {
            startSpeedUpdates()
        }
    }

    private fun centerToPendingPoi() {
        val target = pendingPoi ?: return
        val m = map ?: return
        m.animateCamera(CameraUpdateFactory.newLatLngZoom(target, 13.0))
        m.cameraPosition
        pendingPoi = null
    }
    private fun showRouteBottomSheet(name: String, meters: Double) {
        val dialog = BottomSheetDialog(requireContext())
        val bindingSheet = BottomSheetRouteBinding.inflate(layoutInflater)
        var meta = RouteRepository.findBestMatch(requireContext(), name)

        val km = meters / 1000.0
        if (meta == null) {
            meta = RouteRepository.findByDistance(requireContext(), km)
        }
        if (meta == null) {
            val all = RouteRepository.load(requireContext())
            if (all.size == 1) meta = all.first()
        }
        val displayName = meta?.name ?: name
        bindingSheet.routeName.text = displayName

        val distance = if (meta != null && meta.distanceKm > 0.0) meta.distanceKm else km
        bindingSheet.routeDistance.text = "${"%.2f".format(distance)} km"

        val busNames = meta?.busNames?.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "Unknown"
        bindingSheet.routeBus.text = busNames

        val times = meta?.busTimes?.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "N/A"
        bindingSheet.routeTimes.text = times
        
        bindingSheet.btnLive.setOnClickListener {
            dialog.dismiss()
            // Navigate to live buses fragment with route name
            val bundle = Bundle().apply {
                putString("route_name", displayName)
            }
            findNavController().navigate(R.id.nav_live_buses, bundle)
        }

        dialog.setContentView(bindingSheet.root)
        dialog.show()
    }
}
