package dev.rikumi.flymemod

import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import java.lang.reflect.Method

class XposedInit : XposedModule() {
    private lateinit var preferences: android.content.SharedPreferences
    private lateinit var targetClassLoader: ClassLoader
    @Volatile private var stackedRecentsEnabled = false
    private var recentsSettingsObserved = false
    @Volatile private var recentsSettingsLoaded = false

    override fun onPackageReady(param: PackageReadyParam) {
        val packageName = param.packageName
        if (packageName != LAUNCHER_PACKAGE && packageName != SYSTEM_UI_TOOLS_PACKAGE) return

        targetClassLoader = param.classLoader
        preferences = getRemotePreferences(CameraSettingsBridge.REMOTE_FILE)
        if (packageName == LAUNCHER_PACKAGE) {
            try {
                val installer = SignalHooks.Installer(::installHook)
                val stacked = StackedRecentsHooks(
                    targetClassLoader,
                    ::loadRecentsSetting,
                    { stackedRecentsEnabled },
                    ::report,
                )
                stacked.install(installer, targetClassLoader, ::deoptimize)
                StackedRecentsMotion(targetClassLoader).install(installer, ::deoptimize, stacked::canAnimatePageSnap)
                Log.i(TAG, "Stacked recents hooks ready")
            } catch (error: ReflectiveOperationException) {
                report("Cannot initialize stacked recent tasks", error)
            } catch (error: RuntimeException) {
                report("Cannot initialize stacked recent tasks", error)
            } catch (error: LinkageError) {
                report("Cannot initialize stacked recent tasks", error)
            }
        } else {
            installWeltHandles(targetClassLoader)
        }
    }

    private fun loadRecentsSetting(context: Context) {
        registerRecentsSettingsObserver(context)
        if (!recentsSettingsLoaded) readRecentsSetting(context)
    }

    private fun registerRecentsSettingsObserver(context: Context) {
        if (recentsSettingsObserved) return
        val observerContext = context.applicationContext ?: context
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = readRecentsSetting(observerContext)
        }
        observerContext.contentResolver.registerContentObserver(ModuleSettings.URI, false, observer)
        readRecentsSetting(observerContext)
        recentsSettingsObserved = true
    }

    private fun readRecentsSetting(context: Context) {
        try {
            context.contentResolver.query(ModuleSettings.URI, null, null, null, null).use { cursor: Cursor? ->
                if (cursor != null && cursor.moveToFirst()) {
                    val column = cursor.getColumnIndex(ModuleSettings.STACKED_RECENTS)
                    stackedRecentsEnabled = column >= 0 && cursor.getInt(column) != 0
                }
                recentsSettingsLoaded = true
            }
        } catch (error: RuntimeException) {
            report("Cannot read stacked-recents setting", error)
        }
    }

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        preferences = getRemotePreferences(CameraSettingsBridge.REMOTE_FILE)
        val loader = param.classLoader
        targetClassLoader = loader
        val installer = SignalHooks.Installer(::installHook)
        try {
            SmallWindowLimitHooks(preferences, ::report).install(loader, installer, ::deoptimize)
            SmallWindowInputHooks(preferences, ::report).install(loader, installer, ::deoptimize)
        } catch (error: ReflectiveOperationException) {
            report("Cannot initialize Flyme multi-window support", error)
        } catch (error: RuntimeException) {
            report("Cannot initialize Flyme multi-window support", error)
        } catch (error: LinkageError) {
            report("Cannot initialize Flyme multi-window support", error)
        }
    }

    private fun installWeltHandles(loader: ClassLoader) {
        try {
            WeltWindowHandles(preferences, ::report).install(loader, ::installHook, ::deoptimize)
        } catch (error: ReflectiveOperationException) {
            report("Cannot initialize Flyme floating-window handles", error)
        } catch (error: RuntimeException) {
            report("Cannot initialize Flyme floating-window handles", error)
        } catch (error: LinkageError) {
            report("Cannot initialize Flyme floating-window handles", error)
        }
    }

    private fun installHook(
        className: String,
        methodName: String,
        hooker: XposedInterface.Hooker,
        vararg parameters: Class<*>,
    ) {
        try {
            val owner = Class.forName(className, false, targetClassLoader)
            val method = owner.getDeclaredMethod(methodName, *parameters)
            hook(method).intercept(hooker)
        } catch (error: ReflectiveOperationException) {
            report("Cannot hook $className#$methodName", error)
        } catch (error: RuntimeException) {
            report("Cannot hook $className#$methodName", error)
        } catch (error: LinkageError) {
            report("Cannot hook $className#$methodName", error)
        }
    }

    private fun report(message: String, error: Throwable?) {
        log(if (error == null) Log.INFO else Log.ERROR, TAG, message, error)
    }

    private fun deoptimize(method: Method) = super.deoptimize(method)

    private companion object {
        const val TAG = "FlymeTwoFeatures"
        const val LAUNCHER_PACKAGE = "com.meizu.flyme.launcher"
        const val SYSTEM_UI_TOOLS_PACKAGE = "com.flyme.systemuitools"
    }
}
