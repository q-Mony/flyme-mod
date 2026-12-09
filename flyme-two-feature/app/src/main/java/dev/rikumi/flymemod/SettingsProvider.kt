package dev.rikumi.flymemod

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Process

class SettingsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        require(ModuleSettings.URI == uri) { "Unknown settings URI" }
        val caller = Binder.getCallingUid()
        if (caller != Process.myUid() && !isLauncherUid(caller)) {
            throw SecurityException("Unsupported settings reader")
        }

        val preferences = ModuleSettings.preferences(requireNotNull(context))
        return MatrixCursor(arrayOf(
            ModuleSettings.STACKED_RECENTS,
            ModuleSettings.SMALL_WINDOW_LIMIT_ENABLED,
        )).apply {
            addRow(arrayOf(
                if (preferences.getBoolean(ModuleSettings.STACKED_RECENTS, false)) 1 else 0,
                if (preferences.getBoolean(ModuleSettings.SMALL_WINDOW_LIMIT_ENABLED, false)) 1 else 0,
            ))
        }
    }

    private fun isLauncherUid(caller: Int): Boolean = try {
        caller == requireNotNull(context).packageManager.getPackageUid("com.meizu.flyme.launcher", 0)
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.item/vnd.flyme.two-feature-settings"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = unsupported()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = unsupported()
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = unsupported()

    private fun <T> unsupported(): T = throw UnsupportedOperationException()
}
