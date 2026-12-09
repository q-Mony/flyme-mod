package dev.rikumi.flymemod

import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method

internal object SignalHooks {
    fun interface Installer {
        fun hook(
            className: String,
            methodName: String,
            hooker: XposedInterface.Hooker,
            vararg parameters: Class<*>,
        )
    }

    fun interface Deoptimizer {
        fun deoptimize(method: Method)
    }
}
