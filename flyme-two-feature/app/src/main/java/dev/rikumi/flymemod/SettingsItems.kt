package dev.rikumi.flymemod

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp


internal val LocalModulePreferences = androidx.compose.runtime.staticCompositionLocalOf<SharedPreferences> {
    error("Module preferences unavailable")
}

internal data class FeatureSetting(val key: String, val title: String, val subtitle: String)

@Composable
internal fun FeatureSettings() {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        FeatureSettingRow(FeatureSetting(ModuleSettings.STACKED_RECENTS,
            "小米风格最近任务堆叠", "使用录屏中的堆叠卡片布局和动画"))
        FeatureSettingRow(FeatureSetting(ModuleSettings.SMALL_WINDOW_LIMIT_ENABLED,
            "同时打开最多 6 个小窗", "启用 Flyme 多小窗管理"))
    }
}

@Composable
private fun FeatureSettingRow(setting: FeatureSetting) {
    val context = LocalContext.current
    val preferences = LocalModulePreferences.current
    var enabled by remember(setting.key) { mutableStateOf(preferences.getBoolean(setting.key, false)) }
    FluixSwitchPreference(
        checked = enabled,
        onCheckedChange = { checked ->
            enabled = checked
            preferences.edit().putBoolean(setting.key, checked).apply()
            context.contentResolver.notifyChange(ModuleSettings.URI, null)
        },
        title = setting.title,
        subtitle = setting.subtitle,
    )
}
