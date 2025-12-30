package com.example.tacker.auth

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import androidx.lifecycle.lifecycleScope
import com.example.tacker.MainActivity
import com.example.tacker.databinding.ActivityAuthBinding
import com.example.tacker.auth.AuthManager
import com.example.tacker.RoleManager
import com.example.tacker.RoleSelectActivity
import com.example.tacker.DBUtils
import kotlinx.coroutines.launch

class AuthActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAuthBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAuthBinding.inflate(layoutInflater)
        setContentView(binding.root)

        lifecycleScope.launch {
            val ok = DBUtils.pingSupabase()
            val msg = if (ok) "Supabase reachable" else "Supabase not reachable"
            Toast.makeText(this@AuthActivity, msg, Toast.LENGTH_SHORT).show()
        }

        binding.btnLogin.setOnClickListener { login() }
        binding.tabSignupButton.setOnClickListener { register() }
        binding.signupNowText.setOnClickListener { register() }
    }

    private fun login() {
        val email = binding.emailInputLogin.text.toString().trim()
        val password = binding.passwordInput.text.toString()
        if (email.isBlank() || password.isBlank()) {
            Toast.makeText(this, "Email and password required", Toast.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch {
            val session = runCatching { DBUtils.signIn(email, password) }
                .onFailure { err ->
                    Log.e("AuthActivity", "Login failed", err)
                    val msg = err.message ?: "Invalid email or password"
                    Toast.makeText(this@AuthActivity, msg, Toast.LENGTH_LONG).show()
                }
                .getOrNull()

            if (session == null) {
                Toast.makeText(this@AuthActivity, "Login failed. Please try again.", Toast.LENGTH_LONG).show()
                return@launch
            }

            AuthManager.saveToken(this@AuthActivity, session.accessToken, email)
            DBUtils.cacheRefreshToken(this@AuthActivity, session.refreshToken)
            DBUtils.cacheUserId(this@AuthActivity, session.user?.id)

            val profile = runCatching { DBUtils.fetchProfile() }
                .onFailure { err -> Log.w("AuthActivity", "Profile fetch failed; continuing", err) }
                .getOrNull()

            val resolvedEmail = profile?.email ?: email
            val resolvedName = profile?.full_name
                ?.takeIf { it.isNotBlank() }
                ?: email.substringBefore('@').ifBlank { "User" }
            profile?.role
                ?.takeIf { it.isNotBlank() }
                ?.let {
                    RoleManager.setRole(this@AuthActivity, it)
                    RoleManager.markRoleSetupDone(this@AuthActivity)
                }

            PreferenceManager.getDefaultSharedPreferences(this@AuthActivity).edit().apply {
                putString("user_email", resolvedEmail)
                putString("user_name", resolvedName)
                putString("user_student_id", profile?.student_id ?: "")
                apply()
            }

            startMain()
        }
    }

    private fun register() {
        startActivity(Intent(this, RegistrationActivity::class.java))
    }

    private fun startMain() {
        val next = Intent(this, MainActivity::class.java)
        startActivity(next.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        finish()
    }
}
