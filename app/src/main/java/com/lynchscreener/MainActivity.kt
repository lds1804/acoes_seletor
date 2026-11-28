package com.lynchscreener

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lynchscreener.data.repository.ThemeMode
import com.lynchscreener.ui.AppNavHost
import com.lynchscreener.ui.theme.LynchScreenerTheme
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        val splashDone = AtomicBoolean(savedInstanceState != null)
        if (!splashDone.get()) {
            splashScreen.setKeepOnScreenCondition { !splashDone.get() }
            Handler(Looper.getMainLooper()).postDelayed({
                splashDone.set(true)
                window.decorView.postInvalidateOnAnimation()
            }, 720L)
        }
        splashScreen.setOnExitAnimationListener { provider ->
            provider.view.animate()
                .alpha(0f)
                .scaleX(1.06f)
                .scaleY(1.06f)
                .setDuration(220L)
                .withEndAction { runCatching { provider.remove() } }
                .start()
        }

        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val container = (application as LynchScreenerApp).container

        setContent {
            val themeMode by container.syncSettings.themeMode.collectAsStateWithLifecycle()
            val darkTheme = when (themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }

            LaunchedEffect(darkTheme) {
                val barStyle = if (darkTheme) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
            }

            LynchScreenerTheme(darkTheme = darkTheme) {
                AppNavHost(container)
            }
        }
    }
}
