package dev.rikumi.flymemod

import android.app.Application
import android.content.SharedPreferences
import android.util.Log
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.CopyOnWriteArraySet

class CameraSettingsBridge : Application() {
    private val services = CopyOnWriteArraySet<XposedService>()
    private lateinit var local: SharedPreferences
    private val changes = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> publish() }

    override fun onCreate() {
        super.onCreate()
        local = ModuleSettings.preferences(this)
        local.registerOnSharedPreferenceChangeListener(changes)
        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(service: XposedService) {
                services.add(service)
                publish(service)
            }

            override fun onServiceDied(service: XposedService) {
                services.remove(service)
            }
        })
    }

    private fun publish() = services.forEach(::publish)

    private fun publish(service: XposedService) {
        try {
            service.getRemotePreferences(REMOTE_FILE).edit()
                .putBoolean(ModuleSettings.STACKED_RECENTS,
                    local.getBoolean(ModuleSettings.STACKED_RECENTS, false))
                .putBoolean(ModuleSettings.SMALL_WINDOW_LIMIT_ENABLED,
                    local.getBoolean(ModuleSettings.SMALL_WINDOW_LIMIT_ENABLED, false))
                .putInt(ModuleSettings.SMALL_WINDOW_LIMIT, ModuleSettings.SMALL_WINDOW_LIMIT_MAX)
                .commit()
        } catch (error: RuntimeException) {
            Log.e(TAG, "Cannot publish feature settings", error)
        }
    }

    companion object {
        const val REMOTE_FILE = "two_feature_settings"
        private const val TAG = "FlymeTwoFeatures"
    }
}
