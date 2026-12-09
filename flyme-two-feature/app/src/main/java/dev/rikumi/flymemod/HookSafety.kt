package dev.rikumi.flymemod

/** Packages that must remain available for module recovery and management. */
internal object HookSafety {
    private val protectedPackages = setOf(
        "dev.rikumi.flymemod",
        "dev.flyme.twowindows",
        "com.android.shell",
        "org.lsposed.manager",
        "de.robv.android.xposed.installer",
        "me.weishu.kernelsu",
        "com.topjohnwu.magisk",
    )

    @JvmStatic
    fun isProtected(packageName: String?): Boolean =
        packageName != null && packageName in protectedPackages
}
