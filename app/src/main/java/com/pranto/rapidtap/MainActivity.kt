package com.pranto.rapidtap

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.pranto.rapidtap.service.OverlayService
import com.pranto.rapidtap.ui.MainScreen
import com.pranto.rapidtap.ui.Palette
import com.pranto.rapidtap.ui.RapidTapTheme

class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as RapidTapApp
        val saved = app.settings.current
        Palette.apply(saved.themeId)
        setContent {
            RapidTapTheme {
                MainScreen(
                    app = app,
                    requestNotifications = {
                        if (Build.VERSION.SDK_INT >= 33) {
                            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Overlay permission revoked while the service runs: shut it down safely.
        if (!Settings.canDrawOverlays(this)) stopService(Intent(this, OverlayService::class.java))
    }

    @Suppress("unused")
    private fun hasNotificationPermission() =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
}
