package com.example.tacker

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application class for Tacker.
 * Initializes app-wide utilities.
 */
class TackerApplication : Application() {
    
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    
    override fun onCreate() {
        super.onCreate()
        
        // Initialize error logging
        ErrorLog.init(this)
        
        // Initialize network monitoring
        NetworkUtils.init(this)
        
        // Restore Supabase session from cached refresh token
        appScope.launch {
            val restored = DBUtils.restoreSession(this@TackerApplication)
            if (restored) {
                android.util.Log.d("TackerApplication", "Supabase session restored")
            } else {
                android.util.Log.d("TackerApplication", "No session to restore")
            }
        }
    }
    
    override fun onTerminate() {
        super.onTerminate()
        NetworkUtils.cleanup()
    }
}
