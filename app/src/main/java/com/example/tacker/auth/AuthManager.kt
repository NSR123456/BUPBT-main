package com.example.tacker.auth

import android.content.Context
import android.content.SharedPreferences

object AuthManager {
    private const val PREFS = "auth_prefs"
    private const val KEY_TOKEN = "supabase_token"
    private const val KEY_EMAIL = "user_email"

    fun saveToken(context: Context, token: String, email: String) {
        prefs(context).edit()
            .putString(KEY_TOKEN, token)
            .putString(KEY_EMAIL, email)
            .apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }

    fun getToken(context: Context): String? = prefs(context).getString(KEY_TOKEN, null)
    fun getEmail(context: Context): String? = prefs(context).getString(KEY_EMAIL, null)

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
