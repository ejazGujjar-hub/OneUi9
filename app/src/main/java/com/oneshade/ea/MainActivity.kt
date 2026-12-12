package com.oneshade.ea

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * Setup & System Persistence screen for Samsung Galaxy S9 (SM-G960N, Android 10).
 * Grants overlay, brightness, battery optimization exemption, and accessibility lock permissions.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var tvOverlayStatus: TextView
    private lateinit var tvWriteSettingsStatus: TextView
    private lateinit var tvBatteryStatus: TextView
    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var tvDndStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvOverlayStatus = findViewById(R.id.tvOverlayStatus)
        tvWriteSettingsStatus = findViewById(R.id.tvWriteSettingsStatus)
        tvBatteryStatus = findViewById(R.id.tvBatteryStatus)
        tvAccessibilityStatus = findViewById(R.id.tvAccessibilityStatus)
        tvDndStatus = findViewById(R.id.tvDndStatus)

        findViewById<Button>(R.id.btnGrantOverlay).setOnClickListener {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }

        findViewById<Button>(R.id.btnGrantWriteSettings).setOnClickListener {
            startActivity(
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))
            )
        }

        findViewById<Button>(R.id.btnIgnoreBattery).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnGrantDnd).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }

        findViewById<Button>(R.id.btnStartService).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Grant 'Appear on top' first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            // Request storage permission on Android 10 for live wallpaper RenderScript blur
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE),
                    201
                )
            }
            val serviceIntent = Intent(this, ControlCenterOverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            Toast.makeText(this, "Control Center active (side-handle).", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnStopService).setOnClickListener {
            stopService(Intent(this, ControlCenterOverlayService::class.java))
            Toast.makeText(this, "Control Center stopped.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionStates()
    }

    private fun refreshPermissionStates() {
        val overlayOk = Settings.canDrawOverlays(this)
        val writeOk = Settings.System.canWrite(this)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)
        val accessOk = ControlCenterAccessibilityService.instance != null
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val dndOk = nm.isNotificationPolicyAccessGranted

        tvOverlayStatus.text = if (overlayOk) "Granted" else "Required (Appear on top)"
        tvWriteSettingsStatus.text = if (writeOk) "Granted" else "Required (Brightness & Auto-rotate)"
        tvBatteryStatus.text = if (batteryOk) "Unrestricted (Samsung won't kill)" else "Recommended (Disable battery optimization)"
        tvAccessibilityStatus.text = if (accessOk) "Active (System persistence + Device Lock)" else "Recommended (Enables 1-tap Screen Lock)"
        tvDndStatus.text = if (dndOk) "Granted" else "Optional (Do Not Disturb toggle)"
    }
}
