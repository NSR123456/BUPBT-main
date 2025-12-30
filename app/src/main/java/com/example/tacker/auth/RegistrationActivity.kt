package com.example.tacker.auth

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import androidx.lifecycle.lifecycleScope
import com.example.tacker.MainActivity
import com.example.tacker.auth.AuthActivity
import com.example.tacker.databinding.ActivityRegistrationBinding
import com.example.tacker.RoleManager
import com.example.tacker.RoleSelectActivity
import com.example.tacker.DBUtils
import kotlinx.coroutines.launch

class RegistrationActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRegistrationBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRegistrationBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnSubmit.setOnClickListener { submit() }
        binding.tabLoginButton.setOnClickListener { goToLogin() }
        binding.loginNowText.setOnClickListener { goToLogin() }
    }

    private fun submit() {
        val name = binding.nameInput.text.toString()
        val studentId = binding.studentIdInput.text.toString()
        val email = binding.emailInput.text.toString()
        val password = binding.passwordInput.text.toString()
        val confirmPassword = binding.confirmPasswordInput.text.toString()
        val role = when (binding.roleRadioGroup.checkedRadioButtonId) {
            binding.radioVolunteer.id -> RoleManager.ROLE_DRIVER
            else -> RoleManager.ROLE_VIEWER
        }
        if (name.isBlank() || studentId.isBlank() || email.isBlank() || password.isBlank() || confirmPassword.isBlank()) {
            Toast.makeText(this, "All fields required", Toast.LENGTH_SHORT).show()
            return
        }
        if (password != confirmPassword) {
            Toast.makeText(this, "Passwords do not match", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            runCatching {
                val session = DBUtils.signUp(email, password) ?: error("No session")
                AuthManager.saveToken(this@RegistrationActivity, session.accessToken, email)
                DBUtils.cacheRefreshToken(this@RegistrationActivity, session.refreshToken)
                DBUtils.cacheUserId(this@RegistrationActivity, session.user?.id)
                DBUtils.insertProfile(
                    userId = session.user?.id ?: error("No user id"),
                    name = name,
                    studentId = studentId,
                    email = email,
                    role = role
                )
                PreferenceManager.getDefaultSharedPreferences(this@RegistrationActivity).edit().apply {
                    putString("user_email", email)
                    putString("user_name", name)
                    putString("user_student_id", studentId)
                    apply()
                }
            }.onSuccess {
                val next = Intent(this@RegistrationActivity, RoleSelectActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    putExtra("preferred_role", role)
                }
                startActivity(next)
                finish()
            }.onFailure { err ->
                Toast.makeText(this@RegistrationActivity, "Signup failed: ${err.message ?: "Unknown error"}", Toast.LENGTH_LONG).show()
                Toast.makeText(this@RegistrationActivity, "Profiles can only be deleted by contacting admin.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun goToLogin() {
        startActivity(Intent(this, AuthActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
    }
}
