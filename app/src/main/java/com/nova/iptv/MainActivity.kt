package com.nova.iptv

import android.content.Intent
import android.graphics.Color
import androidx.compose.runtime.mutableStateOf
import com.nova.iptv.data.RefreshGate
import com.nova.iptv.data.download.OfflineDownloads
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import com.nova.iptv.ui.LocalAppContainer
import com.nova.iptv.ui.NovaAppUi
import com.nova.iptv.ui.theme.NovaColors
import com.nova.iptv.ui.theme.NovaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /** Screen requested from outside, e.g. the downloads notification. */
    private val openRequest = mutableStateOf<String?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openRequest.value = intent.getStringExtra(OfflineDownloads.EXTRA_OPEN)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openRequest.value = intent?.getStringExtra(OfflineDownloads.EXTRA_OPEN)
        applySystemBars(NovaColors.palette.isLight)
        val container = (application as NovaApp).container
        RefreshGate.appOpened()
        // Every screen reads the saved catalogue: nothing is downloaded from the provider at start-up.
        container.appScope.launch {
            container.profiles.activeProfile.first()?.let { container.epg.refreshIfStale(it.id) }
        }
        setContent {
            NovaTheme {
                val light = NovaColors.palette.isLight
                LaunchedEffect(light) { applySystemBars(light) }
                CompositionLocalProvider(LocalAppContainer provides container) {
                    Surface(Modifier.fillMaxSize(), color = NovaColors.Background) {
                        NovaAppUi(openRequest.value) { openRequest.value = null }
                    }
                }
            }
        }
    }

    /** Dark status/navigation bar icons on the light theme, light icons otherwise. */
    private fun applySystemBars(light: Boolean) {
        val style = if (light) {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        } else {
            SystemBarStyle.dark(Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }
}
