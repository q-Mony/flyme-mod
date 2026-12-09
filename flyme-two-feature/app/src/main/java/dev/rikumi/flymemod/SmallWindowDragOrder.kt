package dev.rikumi.flymemod

import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal object SmallWindowDragOrder {
    private val activeTasks = WeakHashMap<Any, WeakReference<Any>>()

    @Synchronized
    @JvmStatic
    fun begin(area: Any?, task: Any?) {
        if (area == null) return
        activeTasks.remove(area)
        if (task != null) activeTasks[area] = WeakReference(task)
    }

    @Synchronized
    @JvmStatic
    fun end(area: Any?): Any? = activeTasks.remove(area)?.get()

    @Synchronized
    @JvmStatic
    fun isActive(task: Any?): Boolean =
        task != null && activeTasks.values.any { it.get() === task }
}
