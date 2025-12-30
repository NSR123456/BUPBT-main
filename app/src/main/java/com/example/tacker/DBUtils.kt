package com.example.tacker

import android.content.Context
import android.util.Log
import androidx.preference.PreferenceManager
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.user.UserSession
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.ktor.client.engine.android.Android
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object DBUtils {

    private const val PREF_REFRESH = "supabase_refresh_token"
    private const val PREF_ACCESS = "supabase_access_token"
    private const val PREF_USER_ID = "supabase_user_id"
    private const val TAG = "DBUtils"
    
    // In-memory cache of user ID for background service use
    @Volatile
    private var cachedUserId: String? = null

    val client = createSupabaseClient(
        supabaseUrl = "https://wjmxfztlffkcjaltbehm.supabase.co",
        supabaseKey = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6IndqbXhmenRsZmZrY2phbHRiZWhtIiwicm9sZSI6ImFub24iLCJpYXQiOjE3NjQwODUyMzQsImV4cCI6MjA3OTY2MTIzNH0.WqiNtpgRcS8I_J4_ePTDgLFdDTK2VlVaTAgwBN_Zak0"
    ) {
        httpEngine = Android.create()
        install(Auth) {
            alwaysAutoRefresh = true
            // Let SDK handle session storage - this ensures the access token is used for API calls
            autoLoadFromStorage = true
            autoSaveToStorage = true
        }
        install(Postgrest)
    }

    suspend fun pingSupabase(): Boolean {
        return runCatching {
            client.from("user_profile").select {
                limit(1)
            }
            true
        }.getOrElse { false }
    }

    suspend fun signUp(email: String, password: String): UserSession? {
        client.auth.signUpWith(Email) {
            this.email = email
            this.password = password
        }
        return client.auth.currentSessionOrNull()
    }

    suspend fun signIn(email: String, password: String): UserSession? {
        client.auth.signInWith(Email) {
            this.email = email
            this.password = password
        }
        return client.auth.currentSessionOrNull() ?: error("Supabase returned no session")
    }

    suspend fun signOut(context: Context? = null) {
        client.auth.signOut()
        cachedUserId = null
        context?.let {
            cacheUserId(it, null)
            cacheRefreshToken(it, null)
        }
    }

    suspend fun insertProfile(userId: String, name: String, studentId: String, email: String, role: String) {
        client.from("user_profile").insert(
            UserProfileInsert(
                id = userId,
                full_name = name,
                student_id = studentId,
                email = email,
                role = role
            )
        )
    }

    fun cacheRefreshToken(context: Context, refreshToken: String?) {
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putString(PREF_REFRESH, refreshToken ?: "")
            .apply()
    }

    fun getCachedRefreshToken(context: Context): String? =
        PreferenceManager.getDefaultSharedPreferences(context).getString(PREF_REFRESH, null)?.ifBlank { null }
    
    /**
     * Cache user ID for background service use.
     * This is needed because currentSessionOrNull() may return null even after successful refresh.
     */
    fun cacheUserId(context: Context, userId: String?) {
        cachedUserId = userId
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putString(PREF_USER_ID, userId ?: "")
            .apply()
    }
    
    /**
     * Get cached user ID (from memory or SharedPreferences).
     * Falls back to currentSessionOrNull() if available.
     */
    fun getCachedUserId(context: Context): String? {
        // Try memory cache first
        cachedUserId?.let { return it }
        
        // Then try SDK
        client.auth.currentSessionOrNull()?.user?.id?.let { 
            cachedUserId = it
            return it 
        }
        
        // Finally try SharedPreferences
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getString(PREF_USER_ID, null)?.ifBlank { null }
            ?.also { cachedUserId = it }
    }

    /**
     * Restore the Supabase session from cached refresh token.
     * Call this on app startup to ensure the user is authenticated.
     */
    suspend fun restoreSession(context: Context): Boolean = withContext(Dispatchers.IO) {
        val refreshToken = getCachedRefreshToken(context)
        if (refreshToken.isNullOrBlank()) {
            Log.d(TAG, "No cached refresh token")
            return@withContext false
        }
        
        Log.d(TAG, "Attempting session restore with token: ${refreshToken.take(12)}...")
        
        // Retry up to 3 times with delay
        repeat(3) { attempt ->
            try {
                // refreshSession returns the new session - we MUST use this return value
                // because with autoLoadFromStorage=false, the SDK may not store it automatically
                val session = client.auth.refreshSession(refreshToken)
                
                if (session != null) {
                    // CRITICAL: Import the session so the SDK uses this access token for API calls
                    // Without this, the SDK continues using the anon key
                    client.auth.importSession(session)
                    
                    // Cache both refresh token AND user ID
                    cacheRefreshToken(context, session.refreshToken)
                    cacheUserId(context, session.user?.id)
                    Log.d(TAG, "Session restored and imported for user: ${session.user?.id} (attempt ${attempt + 1})")
                    return@withContext true
                } else {
                    Log.w(TAG, "refreshSession returned null (attempt ${attempt + 1})")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Session restore error (attempt ${attempt + 1}): ${e.javaClass.simpleName}: ${e.message}")
            }
            
            // Wait before retry
            if (attempt < 2) {
                kotlinx.coroutines.delay(1000L * (attempt + 1))
            }
        }
        
        false
    }
    
    /**
     * Force refresh the current session token.
     * Use this when token might be expired.
     */
    suspend fun refreshCurrentSession(context: Context): Boolean = withContext(Dispatchers.IO) {
        // First try using current session's refresh token
        val currentSession = client.auth.currentSessionOrNull()
        val refreshToken = currentSession?.refreshToken ?: getCachedRefreshToken(context)
        
        if (refreshToken.isNullOrBlank()) {
            Log.w(TAG, "No refresh token available")
            return@withContext false
        }
        
        // Retry up to 2 times
        repeat(2) { attempt ->
            try {
                val session = client.auth.refreshSession(refreshToken)
                if (session != null) {
                    // CRITICAL: Import the session so the SDK uses this access token for API calls
                    // Without this, the SDK continues using the anon key
                    client.auth.importSession(session)
                    
                    // Cache both refresh token AND user ID
                    cacheRefreshToken(context, session.refreshToken)
                    cacheUserId(context, session.user?.id)
                    Log.d(TAG, "Session refreshed and imported for user: ${session.user?.id} (attempt ${attempt + 1})")
                    return@withContext true
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error refreshing session (attempt ${attempt + 1}): ${e.message}")
            }
            
            if (attempt < 1) {
                kotlinx.coroutines.delay(500L)
            }
        }
        
        false
    }
    
    /**
     * Check if user is authenticated (has active session).
     */
    fun isAuthenticated(): Boolean {
        return client.auth.currentSessionOrNull() != null
    }
    
    /**
     * Get current user ID or null.
     */
    fun getCurrentUserId(): String? {
        return client.auth.currentSessionOrNull()?.user?.id
    }

    suspend fun fetchProfile(): UserProfileInsert? {
        val uid = client.auth.currentSessionOrNull()?.user?.id ?: return null
        val result = client.from("user_profile").select {
            filter { eq("id", uid) }
            limit(1)
        }

        return runCatching {
            val root = Json.parseToJsonElement(result.data)
            val obj = root.jsonArray.firstOrNull()?.jsonObject ?: return null
            fun readString(vararg keys: String): String? =
                keys.firstNotNullOfOrNull { k -> obj[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } }

            val fullName = readString("full_name", "fullName", "name") ?: ""
            val studentId = readString("student_id", "studentId") ?: ""
            val email = readString("email") ?: ""
            val role = readString("role") ?: ""

            UserProfileInsert(
                id = readString("id") ?: uid,
                full_name = fullName,
                student_id = studentId,
                email = email,
                role = role
            )
        }.getOrElse {
            // Fall back to previous serializer path in case of shape changes
            runCatching {
                val list: List<UserProfileInsert> = Json.decodeFromString(
                    ListSerializer(UserProfileInsert.serializer()),
                    result.data
                )
                list.firstOrNull()
            }.getOrNull()
        }
    }

    suspend fun getRouteId(name: String): String? {
        // Try exact match first
        val id = runCatching {
            val result = client.from("routes").select(columns = Columns.list("id")) {
                filter { eq("name", name) }
                limit(1)
            }
            val root = Json.parseToJsonElement(result.data)
            root.jsonArray.firstOrNull()?.jsonObject?.get("id")?.jsonPrimitive?.content
        }.getOrNull()

        if (id != null) return id

        // Try case-insensitive match
        return runCatching {
            val result = client.from("routes").select(columns = Columns.list("id")) {
                filter { ilike("name", name) }
                limit(1)
            }
            val root = Json.parseToJsonElement(result.data)
            root.jsonArray.firstOrNull()?.jsonObject?.get("id")?.jsonPrimitive?.content
        }.onFailure {
            Log.e(TAG, "Failed to find route id for $name", it)
        }.getOrNull()
    }

    suspend fun insertLiveLocation(
        userId: String,
        routeId: String,
        sessionId: String,
        lat: Double,
        lon: Double,
        timestamp: Long = System.currentTimeMillis(),  // Use actual location time, not insert time
        status: String = "live"
    ) {
        runCatching {
            // Use SimpleDateFormat instead of java.time for API < 26 support
            val df = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            df.timeZone = TimeZone.getTimeZone("UTC")
            val ts = df.format(Date(timestamp))

            client.from("live_locations").insert(
                LiveLocationInsert(userId, routeId, sessionId, lat, lon, ts, status)
            )
        }.onFailure {
            Log.e(TAG, "Error pushing location: ${it.message}", it)
            throw it  // Re-throw so TrackingService can handle it
        }
    }

    /**
     * Fetch all live bus locations from the last N minutes.
     * Returns the latest location per session (unique bus).
     * Only includes sessions that have been updated recently (within 2 minutes).
     */
    suspend fun fetchLiveBuses(withinMinutes: Int = 5): List<LiveBusLocation> {
        return runCatching {
            val df = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            df.timeZone = TimeZone.getTimeZone("UTC")
            val cutoff = Date(System.currentTimeMillis() - withinMinutes * 60 * 1000L)
            val cutoffStr = df.format(cutoff)

            // Fetch recent live locations
            val result = client.from("live_locations").select {
                filter {
                    eq("status", "live")
                    gte("ts", cutoffStr)
                }
            }

            val root = Json.parseToJsonElement(result.data)
            val locations = root.jsonArray.mapNotNull { elem ->
                val obj = elem.jsonObject
                runCatching {
                    LiveBusLocation(
                        id = obj["id"]?.jsonPrimitive?.contentOrNull,
                        user_id = obj["user_id"]?.jsonPrimitive?.content ?: return@runCatching null,
                        route_id = obj["route_id"]?.jsonPrimitive?.content ?: return@runCatching null,
                        session_id = obj["session_id"]?.jsonPrimitive?.content ?: return@runCatching null,
                        lat = obj["lat"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: return@runCatching null,
                        lon = obj["lon"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: return@runCatching null,
                        ts = obj["ts"]?.jsonPrimitive?.content ?: return@runCatching null,
                        status = obj["status"]?.jsonPrimitive?.content ?: "live",
                        route_name = obj["route_name"]?.jsonPrimitive?.contentOrNull,
                        driver_name = obj["driver_name"]?.jsonPrimitive?.contentOrNull
                    )
                }.getOrNull()
            }

            // Group by session_id and keep only the latest location per session
            // Only include sessions with updates in the last 2 minutes (truly active)
            val recentCutoff = System.currentTimeMillis() - 2 * 60 * 1000L
            
            locations
                .groupBy { it.session_id }
                .mapValues { (_, locs) -> locs.maxByOrNull { it.ts } }
                .values
                .filterNotNull()
                .filter { bus ->
                    // Parse timestamp and check if it's recent
                    try {
                        val df = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
                        df.timeZone = TimeZone.getTimeZone("UTC")
                        val ts = bus.ts.replace("Z", "").replace("+00:00", "").substringBefore(".")
                        val time = df.parse(ts)?.time ?: 0L
                        time > recentCutoff
                    } catch (e: Exception) {
                        true // Include if can't parse
                    }
                }
        }.onFailure {
            Log.e(TAG, "Error fetching live buses: ${it.message}", it)
        }.getOrElse { emptyList() }
    }

    /**
     * Fetch ALL live location points from the last N minutes (for heatmap/trail display).
     * Returns all points, not just the latest per session.
     */
    suspend fun fetchAllLivePoints(withinMinutes: Int = 10): List<LiveBusLocation> {
        return runCatching {
            val df = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            df.timeZone = TimeZone.getTimeZone("UTC")
            val cutoff = Date(System.currentTimeMillis() - withinMinutes * 60 * 1000L)
            val cutoffStr = df.format(cutoff)

            val result = client.from("live_locations").select {
                filter {
                    eq("status", "live")
                    gte("ts", cutoffStr)
                }
            }

            val root = Json.parseToJsonElement(result.data)
            root.jsonArray.mapNotNull { elem ->
                val obj = elem.jsonObject
                runCatching {
                    LiveBusLocation(
                        id = obj["id"]?.jsonPrimitive?.contentOrNull,
                        user_id = obj["user_id"]?.jsonPrimitive?.content ?: return@runCatching null,
                        route_id = obj["route_id"]?.jsonPrimitive?.content ?: return@runCatching null,
                        session_id = obj["session_id"]?.jsonPrimitive?.content ?: return@runCatching null,
                        lat = obj["lat"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: return@runCatching null,
                        lon = obj["lon"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: return@runCatching null,
                        ts = obj["ts"]?.jsonPrimitive?.content ?: return@runCatching null,
                        status = obj["status"]?.jsonPrimitive?.content ?: "live",
                        route_name = obj["route_name"]?.jsonPrimitive?.contentOrNull,
                        driver_name = obj["driver_name"]?.jsonPrimitive?.contentOrNull
                    )
                }.getOrNull()
            }
        }.onFailure {
            Log.e(TAG, "Error fetching all live points: ${it.message}", it)
        }.getOrElse { emptyList() }
    }

    /**
     * Fetch route name by route_id from the routes table.
     */
    suspend fun getRouteName(routeId: String): String? {
        return runCatching {
            val result = client.from("routes").select(columns = Columns.list("name")) {
                filter { eq("id", routeId) }
                limit(1)
            }
            val root = Json.parseToJsonElement(result.data)
            root.jsonArray.firstOrNull()?.jsonObject?.get("name")?.jsonPrimitive?.content
        }.onFailure {
            Log.e(TAG, "Failed to get route name for $routeId", it)
        }.getOrNull()
    }

    /**
     * Mark a tracking session as offline (status = "offline").
     */
    suspend fun endLiveSession(sessionId: String) {
        runCatching {
            client.from("live_locations").update({
                set("status", "offline")
            }) {
                filter { eq("session_id", sessionId) }
            }
        }.onFailure {
            Log.e(TAG, "Error ending session: ${it.message}", it)
        }
    }

    /**
     * Fetch route info including route_no.
     */
    suspend fun getRouteInfo(routeId: String): RouteInfo? {
        return runCatching {
            val result = client.from("routes").select(columns = Columns.list("id", "name", "route_no")) {
                filter { eq("id", routeId) }
                limit(1)
            }
            val root = Json.parseToJsonElement(result.data)
            val obj = root.jsonArray.firstOrNull()?.jsonObject ?: return@runCatching null
            RouteInfo(
                id = obj["id"]?.jsonPrimitive?.content ?: routeId,
                name = obj["name"]?.jsonPrimitive?.content ?: "Unknown",
                routeNo = obj["route_no"]?.jsonPrimitive?.content?.toIntOrNull()
            )
        }.onFailure {
            Log.e(TAG, "Failed to get route info for $routeId", it)
        }.getOrNull()
    }
}

@Serializable
data class RouteInfo(
    val id: String,
    val name: String,
    val routeNo: Int? = null
)

@Serializable
data class UserProfileInsert(
    val id: String,
    val full_name: String,
    val student_id: String,
    val email: String,
    val role: String
)

@Serializable
data class LiveLocationInsert(
    val user_id: String,
    val route_id: String,
    val session_id: String,
    val lat: Double,
    val lon: Double,
    val ts: String,
    val status: String
)

@Serializable
data class LiveBusLocation(
    val id: String? = null,
    val user_id: String,
    val route_id: String,
    val session_id: String,
    val lat: Double,
    val lon: Double,
    val ts: String,
    val status: String,
    val route_name: String? = null,
    val driver_name: String? = null
)
