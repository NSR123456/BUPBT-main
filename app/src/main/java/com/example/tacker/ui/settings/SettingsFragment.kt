package com.example.tacker.ui.settings

import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.navigation.fragment.findNavController
import com.example.tacker.ErrorLog
import com.example.tacker.R
import com.example.tacker.RoleManager

class SettingsFragment : PreferenceFragmentCompat() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        // Root settings screen: just shows "Map settings"
        setPreferencesFromResource(R.xml.settings_root, rootKey)
        
        // Disable tracking settings for viewers
        updateTrackingSettingsVisibility()
    }
    
    override fun onResume() {
        super.onResume()
        // Update error log summary with error count
        updateErrorLogSummary()
        // Re-check role in case it changed
        updateTrackingSettingsVisibility()
    }
    
    private fun updateTrackingSettingsVisibility() {
        val trackingPref = findPreference<Preference>("pref_screen_tracking")
        val isViewer = RoleManager.getRole(requireContext()) == RoleManager.ROLE_VIEWER
        trackingPref?.isEnabled = !isViewer
        if (isViewer) {
            trackingPref?.summary = "Only available for volunteer drivers"
        } else {
            trackingPref?.summary = getString(R.string.tracking_settings_title)
        }
    }
    
    private fun updateErrorLogSummary() {
        val errorLogPref = findPreference<Preference>("pref_screen_error_log")
        val errorCount = ErrorLog.getErrorCount()
        errorLogPref?.summary = when {
            errorCount == 0 -> "No errors logged"
            errorCount == 1 -> "1 error logged - tap to view"
            else -> "$errorCount errors logged - tap to view"
        }
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        return when (preference.key) {
            "pref_screen_map" -> {
                // Navigate to the Map Settings screen fragment
                findNavController().navigate(R.id.action_nav_settings_to_nav_map_settings)
                true
            }
            "pref_screen_tracking" -> {
                findNavController().navigate(R.id.action_nav_settings_to_nav_tracking_settings)
                true
            }
            "pref_screen_error_log" -> {
                findNavController().navigate(R.id.action_nav_settings_to_nav_error_log)
                true
            }
            else -> super.onPreferenceTreeClick(preference)
        }
    }
}
