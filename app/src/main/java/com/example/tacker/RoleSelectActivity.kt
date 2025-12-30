package com.example.tacker

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.example.tacker.databinding.ActivityRoleSelectBinding
import com.example.tacker.auth.AuthActivity
import com.example.tacker.auth.AuthManager
import com.example.tacker.DBUtils

class RoleSelectActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRoleSelectBinding
    private var pendingRole: String? = null

    private val fgLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val fine = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
            val coarse = result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
            if (pendingRole == RoleManager.ROLE_DRIVER) {
                if (fine || coarse) {
                    bgLauncher.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
                } else {
                    promptSettings("Volunteer mode needs location. Open settings to allow?")
                }
            } else {
                if (fine || coarse) {
                    RoleManager.setRole(this, RoleManager.ROLE_VIEWER)
                    RoleManager.markRoleSetupDone(this)
                    goAuth()
                } else {
                    promptSettings("Viewer mode can use foreground location. Open settings to allow?")
                }
            }
        }

    private val bgLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val bg = result[Manifest.permission.ACCESS_BACKGROUND_LOCATION] == true
            if (bg) {
                RoleManager.setRole(this, RoleManager.ROLE_DRIVER)
                RoleManager.markRoleSetupDone(this)
                goAuth()
            } else {
                promptSettings("Background location is required for volunteer mode. Open settings to allow?")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRoleSelectBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val preferredRole = intent.getStringExtra("preferred_role")

        binding.btnDriver.setOnClickListener {
            pendingRole = RoleManager.ROLE_DRIVER
            fgLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
        binding.btnViewer.setOnClickListener {
            pendingRole = RoleManager.ROLE_VIEWER
            // Location is optional for viewers; proceed without requesting.
            RoleManager.setRole(this, RoleManager.ROLE_VIEWER)
            goAuth()
        }

        // Auto-handle preferred role from registration for smoother flow
        if (preferredRole == RoleManager.ROLE_DRIVER) {
            binding.btnDriver.performClick()
        } else if (preferredRole == RoleManager.ROLE_VIEWER) {
            binding.btnViewer.performClick()
        }
    }

    private fun goMain() {
        startActivity(Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        finish()
    }

    private fun goAuth() {
        startActivity(Intent(this, com.example.tacker.auth.AuthActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        finish()
    }

    private fun promptSettings(message: String) {
        AlertDialog.Builder(this)
            .setMessage(message)
            .setPositiveButton("Open settings") { _, _ ->
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", packageName, null)
                }
                startActivity(intent)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
