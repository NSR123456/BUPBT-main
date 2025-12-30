package com.example.tacker.ui.settings

import android.os.Bundle
import androidx.preference.PreferenceFragmentCompat
import com.example.tacker.R

class TrackingSettingsFragment : PreferenceFragmentCompat() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.settings_tracking, rootKey)
    }
}
