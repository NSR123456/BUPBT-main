package com.example.tacker

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import com.example.tacker.databinding.ActivitySplashBinding

class SplashActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySplashBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySplashBinding.inflate(layoutInflater)
        setContentView(binding.root)

        Handler(Looper.getMainLooper()).postDelayed({
            val prefs = PreferenceManager.getDefaultSharedPreferences(this)
            val seen = prefs.getBoolean(OnboardingActivity.PREF_ONBOARDING_DONE, false)
            val hasToken = com.example.tacker.auth.AuthManager.getToken(this) != null
            val roleSetupDone = RoleManager.hasCompletedRoleSetup(this)
            val target = when {
                !seen -> OnboardingActivity::class.java
                !roleSetupDone -> RoleSelectActivity::class.java
                hasToken -> MainActivity::class.java
                else -> com.example.tacker.auth.AuthActivity::class.java
            }
            startActivity(Intent(this, target))
            finish()
        }, 800)
    }
}
