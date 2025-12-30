package com.example.tacker.ui.settings

import android.os.Bundle
import androidx.preference.PreferenceFragmentCompat
import com.example.tacker.R

class MapSettingsFragment : PreferenceFragmentCompat() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        // Second-level screen with the 3 switches
        setPreferencesFromResource(R.xml.settings_map, rootKey)
    }
}
