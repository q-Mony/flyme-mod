package dev.rikumi.flymemod

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import androidx.compose.ui.graphics.Color

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val preferences = ModuleSettings.preferences(this)
        setContent {
            CompositionLocalProvider(LocalModulePreferences provides preferences) {
                MiuixTheme(controller = ThemeController(
                    colorSchemeMode = ColorSchemeMode.System,
                    lightColors = lightColorScheme(primary = Color(0xFF206CFF), background = Color(0xFFF5F5F5), surface = Color(0xFFFFFFFF), onSurface = Color(0xFF1A1A1A)),
                    darkColors = darkColorScheme(primary = Color(0xFF1564ED), background = Color(0xFF101010), surface = Color(0xFF1A1A1A), onSurface = Color(0xFFF3F3F3)),
                )) {
                    Column(Modifier.fillMaxSize().padding(20.dp)) {
                        FluixLargeTitle(title = "Flyme 双功能模块")
                        FeatureSettings()
                    }
                }
            }
        }
    }
}
