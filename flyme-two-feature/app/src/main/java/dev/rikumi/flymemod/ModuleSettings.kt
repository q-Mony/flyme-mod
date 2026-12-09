package dev.rikumi.flymemod

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri

object ModuleSettings {
    const val SMALL_WINDOW_LIMIT_ENABLED = "small_window_limit_enabled"
    const val SMALL_WINDOW_LIMIT = "small_window_limit"
    const val SMALL_WINDOW_LIMIT_DEFAULT = 6
    const val SMALL_WINDOW_LIMIT_MAX = 6
    const val STACKED_RECENTS = "stacked_recents_enabled"
    const val FILE = "two_feature_settings"
    @JvmField
    val URI: Uri = Uri.parse("content://dev.flyme.twowindows.settings/preferences")

    @JvmStatic
    fun preferences(context: Context): SharedPreferences =
        context.createDeviceProtectedStorageContext().getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
