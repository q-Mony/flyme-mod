package dev.rikumi.flymemod

import java.util.Collections

/**
 * Packages that must never receive hooks so the root and module managers remain usable.
 */
object HookSafety {
    private val protectedPackages = Collections.unmodifiableSet(
        setOf(
            "dev.rikumi.flymemod",
            // LSPosed's parasitic manager runs as shell and is labelled "LSPosed" on Flyme.
            "com.android.shell",
            "org.lsposed.manager",
            "de.robv.android.xposed.installer",
            "me.weishu.kernelsu",
            "com.topjohnwu.magisk",
        ),
    )

    @JvmStatic
    fun isProtected(packageName: String?): Boolean =
        packageName != null && packageName in protectedPackages
}
