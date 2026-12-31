package app.er605manager

import android.app.UiModeManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.er605manager.ui.AppTheme
import app.er605manager.ui.ManagerApp

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            val dark = when (state.theme) {
                Theme.System -> isSystemInDarkTheme()
                Theme.Light -> false
                Theme.Dark -> true
            }
            LaunchedEffect(dark, state.theme) {
                WindowCompat.getInsetsController(window, window.decorView).run {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
                // Android remembers this, so the launch screen matches too.
                if (Build.VERSION.SDK_INT >= 31) getSystemService(UiModeManager::class.java).setApplicationNightMode(
                    when (state.theme) {
                        Theme.System -> UiModeManager.MODE_NIGHT_AUTO
                        Theme.Light -> UiModeManager.MODE_NIGHT_NO
                        Theme.Dark -> UiModeManager.MODE_NIGHT_YES
                    },
                )
            }
            // Keeps what was on the screen out of the recent apps list, while screenshots still work.
            LaunchedEffect(state.lockOn) { if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!state.lockOn) }
            AppTheme(dark) {
                val surface = MaterialTheme.colorScheme.surface
                LaunchedEffect(surface) { window.setBackgroundDrawable(surface.toArgb().toDrawable()) }
                ManagerApp(model)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        model.onStart()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) model.onStop()
    }
}
