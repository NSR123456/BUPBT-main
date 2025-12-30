package com.example.tacker

import android.os.Bundle
import android.content.Intent
import android.view.Menu
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.navigation.NavigationView
import androidx.navigation.findNavController
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.navigateUp
import androidx.navigation.ui.setupActionBarWithNavController
import androidx.navigation.ui.setupWithNavController
import androidx.drawerlayout.widget.DrawerLayout
import androidx.appcompat.app.AppCompatActivity
import com.example.tacker.databinding.ActivityMainBinding
import com.example.tacker.auth.AuthManager
import android.widget.TextView
import android.view.View
import com.mapbox.mapboxsdk.Mapbox
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.example.tacker.DBUtils
import kotlinx.serialization.Serializable
import kotlinx.coroutines.launch

import com.example.tacker.auth.AuthActivity

@Serializable
data class Instrument(
    val id: Int,
    val name: String,
)

class MainActivity : AppCompatActivity() {

    private lateinit var appBarConfiguration: AppBarConfiguration
    private lateinit var binding: ActivityMainBinding
    private lateinit var headerNameView: TextView
    private lateinit var headerEmailView: TextView
    private lateinit var headerRoleView: TextView
    private lateinit var headerRoot: View
    private lateinit var navView: NavigationView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Set status bar color programmatically
        window.statusBarColor = ContextCompat.getColor(this, R.color.primary_dark)

        //  Initialize MapLibre/Mapbox BEFORE inflating any layout with MapView
        Mapbox.getInstance(this)   // ← ✔ use ONE-ARG version

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // No toolbar/actionbar; OSMAnd-style UI

        val drawerLayout: DrawerLayout = binding.drawerLayout
        navView = binding.navView
        val navController = findNavController(R.id.nav_host_fragment_content_main)

        // Populate header with user info
        val header = navView.getHeaderView(0)
        headerNameView = header.findViewById(R.id.navUserName)
        headerEmailView = header.findViewById(R.id.navUserEmail)
        headerRoleView = header.findViewById(R.id.navUserRole)
        headerRoot = header.findViewById(R.id.headerRoot)

        // Hide tracking menu for viewers & paint header
        val role = RoleManager.getRole(this)
        updateRoleUi(role)
        applyHeaderFromPrefs(role)
        refreshProfile(role)

        appBarConfiguration = AppBarConfiguration(
            setOf(
                R.id.nav_home,
                R.id.nav_tracking,
                R.id.nav_tracking_history,
                R.id.nav_live_buses,
                R.id.nav_pois,
                R.id.nav_settings
            ),
            drawerLayout
        )
        navView.setupWithNavController(navController)
        binding.appBarMain.btnOpenDrawer.setOnClickListener {
            drawerLayout.open()
        }

        navView.setNavigationItemSelectedListener { item ->
            if (!handleDrawerItem(item.itemId)) {
                item.isChecked = true
                navController.navigate(item.itemId)
            }
            drawerLayout.close()
            true
        }

        // Sign out button at bottom of drawer
        binding.btnSignOut.setOnClickListener {
            drawerLayout.close()
            performLogout()
        }

        handleIntentForTracking(intent)
    }

    override fun onResume() {
        super.onResume()
        if (AuthManager.getToken(this) == null) {
            startActivity(Intent(this, com.example.tacker.auth.AuthActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            })
            finish()
            return
        }
        val role = RoleManager.getRole(this)
        updateRoleUi(role)
        applyHeaderFromPrefs(role)
        refreshProfile(role)
        handleIntentForTracking(intent)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean = false

    override fun onSupportNavigateUp(): Boolean {
        val navController = findNavController(R.id.nav_host_fragment_content_main)
        return navController.navigateUp(appBarConfiguration) || super.onSupportNavigateUp()
    }

    fun handleDrawerItem(itemId: Int): Boolean {
        // Currently no special menu items need custom handling
        return false
    }

    private fun performLogout() {
        AuthManager.clear(this)
        RoleManager.clearRole(this)
        // clear cached user info but keep onboarding flag
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        val seenOnboarding = prefs.getBoolean(OnboardingActivity.PREF_ONBOARDING_DONE, false)
        val roleSetupDone = RoleManager.hasCompletedRoleSetup(this)
        prefs.edit().clear().apply()
        if (seenOnboarding) {
            prefs.edit()
                .putBoolean(OnboardingActivity.PREF_ONBOARDING_DONE, true)
                .apply()
        }
        if (roleSetupDone) {
            RoleManager.markRoleSetupDone(this)
        }
        startActivity(Intent(this, AuthActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        finish()
    }

    private fun applyHeaderFromPrefs(role: String?) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        val emailPref = prefs.getString("user_email", "") ?: ""
        val namePref = prefs.getString("user_name", null)
        val displayName = namePref?.takeIf { it.isNotBlank() }
            ?: emailPref.substringBefore('@').ifBlank { "User" }
        headerNameView.text = displayName
        headerEmailView.text = emailPref
        headerRoleView.text = role ?: "viewer"
        // Keep role badge white on green/darker background
        headerRoleView.setTextColor(android.graphics.Color.WHITE)
        
        // Set header background color based on role: red for volunteer, green for viewer
        val isVolunteer = role == RoleManager.ROLE_DRIVER
        val headerColor = if (isVolunteer) {
            ContextCompat.getColor(this, R.color.error) // Red for volunteer
        } else {
            ContextCompat.getColor(this, R.color.primary) // Green for viewer
        }
        headerRoot.setBackgroundColor(headerColor)
    }

    private fun refreshProfile(role: String?) {
        lifecycleScope.launch {
            val profile = runCatching { DBUtils.fetchProfile() }.onFailure {
                android.util.Log.w("MainActivity", "Profile fetch failed", it)
            }.getOrNull()

            if (profile != null) {
                if (profile.role.isNotBlank()) {
                    RoleManager.setRole(this@MainActivity, profile.role)
                    RoleManager.markRoleSetupDone(this@MainActivity)
                    updateRoleUi(profile.role)
                }
                PreferenceManager.getDefaultSharedPreferences(this@MainActivity).edit().apply {
                    putString("user_email", profile.email)
                    putString("user_name", profile.full_name)
                    putString("user_student_id", profile.student_id)
                    apply()
                }
                val displayName = profile.full_name.takeIf { it.isNotBlank() }
                    ?: profile.email.substringBefore('@').ifBlank { "User" }
                headerNameView.text = displayName
                headerEmailView.text = profile.email
            } else {
                val currentRole = RoleManager.getRole(this@MainActivity) ?: role
                applyHeaderFromPrefs(currentRole)
                updateRoleUi(currentRole)
            }
        }
    }

    private fun updateRoleUi(role: String?) {
        val isViewer = role == RoleManager.ROLE_VIEWER
        navView.menu.findItem(R.id.nav_tracking)?.isEnabled = !isViewer
        navView.menu.findItem(R.id.nav_tracking_history)?.isEnabled = !isViewer
        navView.menu.findItem(R.id.nav_map_settings)?.isEnabled = !isViewer
        applyHeaderFromPrefs(role)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent?.let { handleIntentForTracking(it) }
    }

    private fun handleIntentForTracking(intent: Intent?) {
        if (intent?.getBooleanExtra(TrackingService.EXTRA_OPEN_TRACKING, false) == true) {
            findNavController(R.id.nav_host_fragment_content_main).navigate(R.id.nav_tracking)
        }
    }
}
