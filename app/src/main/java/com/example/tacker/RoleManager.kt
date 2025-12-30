package com.example.tacker

import android.content.Context
import androidx.preference.PreferenceManager

object RoleManager {
    private const val KEY_ROLE = "user_role"
    private const val KEY_ROLE_SETUP_DONE = "role_setup_done"
    const val ROLE_DRIVER = "volunteer"
    const val ROLE_VIEWER = "viewer"

    fun setRole(context: Context, role: String) {
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putString(KEY_ROLE, role)
            .apply()
    }

    fun getRole(context: Context): String? =
        PreferenceManager.getDefaultSharedPreferences(context)
            .getString(KEY_ROLE, null)

    fun isDriver(context: Context): Boolean = getRole(context) == ROLE_DRIVER

    fun clearRole(context: Context) {
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .remove(KEY_ROLE)
            .apply()
    }

    fun markRoleSetupDone(context: Context) {
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putBoolean(KEY_ROLE_SETUP_DONE, true)
            .apply()
    }

    fun hasCompletedRoleSetup(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(KEY_ROLE_SETUP_DONE, false)
}
