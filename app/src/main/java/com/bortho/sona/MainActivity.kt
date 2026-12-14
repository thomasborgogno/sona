package com.bortho.sona

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.bortho.sona.ui.SonaNavHost
import com.bortho.sona.ui.theme.SonaTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Processing progress is shown in a notification.
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            SonaTheme {
                SonaNavHost()
            }
        }
    }
}
