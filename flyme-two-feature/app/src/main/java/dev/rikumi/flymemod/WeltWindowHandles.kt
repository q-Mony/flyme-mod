package dev.rikumi.flymemod

import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.content.res.Configuration
import android.graphics.Point
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.view.WindowManager
import dev.rikumi.flymemod.SignalHooks.Installer
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.function.BiConsumer
import java.util.function.Consumer
import kotlin.Any
import kotlin.Array
import kotlin.Float
import kotlin.FloatArray
import kotlin.Int
import kotlin.Long
import kotlin.RuntimeException
import kotlin.String
import kotlin.Throwable
import kotlin.Throws
import kotlin.intArrayOf
import kotlin.math.max
import kotlin.math.min

internal class WeltWindowHandles(
    private val preferences: SharedPreferences,
    private val log: BiConsumer<String, Throwable?>
) {
    private val main = Handler(Looper.getMainLooper())
    private val owners: MutableMap<Any?, Entry?> = IdentityHashMap<Any?, Entry?>()
    private val active: MutableMap<Int, Entry?> = HashMap<Int, Entry?>()
    private val pool: MutableList<Entry?> = ArrayList<Entry?>()
    private val current = ThreadLocal<Entry?>()
    private var context: Context? = null
    private var extension: Any? = null
    private var barClass: Class<*>? = null
    private var initialize: Method? = null
    private var toggle: Method? = null
    private var update: Method? = null
    private var virtualMode: Method? = null
    private var bounds: Method? = null
    private var restore: Method? = null
    private var move: Method? = null
    private var fling: Method? = null
    private var rootView: Field? = null
    private var layoutParams: Field? = null
    private var taskDisplay: Field? = null
    private var taskConfiguration: Field? = null
    private var windowConfiguration: Field? = null
    private var rawMode: Method? = null
    private var clearing = false
    private var controllerMode: Field? = null
    private var nativePinBar: Field? = null
    private var nativeWeltBar: Field? = null
    private var barShown: Field? = null
    private var showTask: Method? = null
    private var started = false
    private var reported = false
    private var lastState: String? = null
    private val nativeTasks: MutableMap<Int?, Int?> = ConcurrentHashMap<Int?, Int?>()
    private val tick: Runnable = object : Runnable {
        override fun run() {
            try {
                refresh()
            } catch (error: ReflectiveOperationException) {
                if (!reported) {
                    reported = true
                    log.accept("Cannot update per-task welt handles", error)
                }
            } catch (error: RuntimeException) {
                if (!reported) {
                    reported = true
                    log.accept("Cannot update per-task welt handles", error)
                }
            }
        }
    }

    @Throws(ReflectiveOperationException::class)
    fun install(loader: ClassLoader, installer: Installer, deoptimize: Consumer<Method>) {
        barClass = loader.loadClass(BAR)
        controllerMode = barClass!!.getDeclaredField("q0")
        controllerMode!!.setAccessible(true)
        initialize =
            barClass!!.getDeclaredMethod("t0", Context::class.java, Int::class.javaPrimitiveType)
        toggle = barClass!!.getDeclaredMethod("b1", Boolean::class.javaPrimitiveType)
        update = barClass!!.getDeclaredMethod("h1", Rect::class.java)
        rootView = barClass!!.getDeclaredField("i")
        rootView!!.setAccessible(true)
        layoutParams = barClass!!.getDeclaredField("h")
        layoutParams!!.setAccessible(true)
        val info = loader.loadClass("android.app.TaskInfo")
        taskDisplay = info.getField("displayId")
        taskConfiguration = info.getField("configuration")
        windowConfiguration = Configuration::class.java.getField("windowConfiguration")
        rawMode = loader.loadClass("android.app.WindowConfiguration").getMethod("getWindowingMode")
        val ext = loader.loadClass("flyme.view.WindowManagerExt")
        virtualMode = ext.getMethod(
            "getVirtualWindowingModeByTask",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType
        )
        bounds = ext.getMethod(
            "getWindowModeBound",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType
        )
        restore = ext.getMethod(
            "goBackPreviousWindowMode",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType
        )
        move = ext.getMethod(
            "moveWindowModeBound",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Rect::class.java,
            FloatArray::class.java,
            FloatArray::class.java,
            Boolean::class.javaPrimitiveType
        )
        fling = ext.getMethod(
            "flingWindowMode",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Point::class.java
        )
        val instance = ext.getMethod("getInstance", Context::class.java)

        val windowMode = loader.loadClass("com.flyme.systemuitools.windowmode.WindowMode")
        val nativeBar = windowMode.getDeclaredField("o")
        nativeBar.setAccessible(true)
        nativeWeltBar = nativeBar
        nativePinBar = windowMode.getDeclaredField("m")
        nativePinBar!!.setAccessible(true)
        barShown = barClass!!.getDeclaredField("m")
        barShown!!.setAccessible(true)
        showTask = ext.getMethod(
            "updateWindowModeShowState",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType
        )
        val barContext = barClass!!.getDeclaredField("f")
        barContext.setAccessible(true)
        main.post(object : Runnable {
            override fun run() {
                if (started) return
                try {
                    val ready = barContext.get(nativeBar.get(null)) as Context?
                    if (ready != null) {
                        context = ready
                        extension = instance.invoke(null, context)
                        started = true
                        log.accept("Welt handles started from native controller context", null)
                        main.removeCallbacks(tick)
                        main.post(tick)
                        return
                    }
                } catch (error: ReflectiveOperationException) {
                    if (!reported) {
                        reported = true
                        log.accept("Cannot initialize welt controller context", error)
                    }
                } catch (error: RuntimeException) {
                    if (!reported) {
                        reported = true
                        log.accept("Cannot initialize welt controller context", error)
                    }
                }
                main.postDelayed(this, 1000)
            }
        })
        for (method in windowMode.getDeclaredMethods()) deoptimize.accept(method)
        val listener = loader.loadClass("com.flyme.systemuitools.windowmode.utils.h")
        val listenerMode = listener.getDeclaredField("c")
        listenerMode.setAccessible(true)
        listener.getDeclaredMethod(
            "invoke",
            Any::class.java,
            Method::class.java,
            Array<Any>::class.java
        )
        installer.hook(listener.getName(), "invoke", Hooker { chain: XposedInterface.Chain? ->
            val callback = chain!!.getArg(1) as Method
            val args = chain.getArg(2) as Array<Any?>?
            val callbackMode = listenerMode.getInt(chain.getThisObject())
            if ((callbackMode == 12 || callbackMode == 268) && args != null && callback.getName() == "onStackWindowModeChanged"
                && args.size == 2 && args[1] is Bundle
            ) {
                val bundle = args[1] as Bundle
                nativeTasks.put(
                    callbackMode,
                    if (true == args[0]) bundle.getInt("taskId") else 0
                )
                requestRefresh()
            }
            val result = chain.proceed()
            if (callbackMode == 12 || callbackMode == 268) requestRefresh()
            result
        }, Any::class.java, Method::class.java, Array<Any>::class.java)

        for (method in barClass!!.getDeclaredMethods()) {
            installer.hook(BAR, method.getName(), Hooker { chain: XposedInterface.Chain? ->
                var owner = chain!!.getThisObject()
                if (owner == null && method.getParameterCount() > 0 && method.getParameterTypes()[0] == barClass) owner =
                    chain.getArg(0)
                val entry = if (enabled() || clearing) owners.get(owner) else null
                val previous = current.get()
                if (entry != null) current.set(entry)
                try {
                    if (entry != null && method.getName() == "s0") return@Hooker if (entry.task > 0) Rect(
                        entry.bounds
                    ) else null
                    val result = chain.proceed()
                    if (entry != null && method.getName() == "l0"
                        && owner !== nativePinBar!!.get(null) && owner !== nativeWeltBar!!.get(null)
                    ) {
                        (layoutParams!!.get(owner) as WindowManager.LayoutParams)
                            .setTitle("Flyme Mod Welt task " + entry.task)
                    }
                    if (entry == null && method.getName() == "t0" && chain.getArg(1) as Int? == 268 && !started) {
                        context = chain.getArg(0) as Context
                        extension = instance.invoke(null, context)
                        started = true
                        main.post(tick)
                        log.accept("Welt handles started from native initialization", null)
                    }
                    if (method.getParameterCount() == 1 && method.getParameterTypes()[0] == Intent::class.java) requestRefresh()
                    return@Hooker result
                } finally {
                    if (previous == null) current.remove() else current.set(previous)
                }
            }, *method.getParameterTypes())
            deoptimize.accept(method)
        }

        installer.hook(windowMode.getName(), "M0", Hooker { chain: XposedInterface.Chain? ->
            val mode = chain!!.getArg(1) as Int
            if (enabled() && started && (mode == 12 || mode == 268)) {
                reconcile()
                requestRefresh()
                return@Hooker null
            }
            chain.proceed()
        }, Rect::class.java, Int::class.javaPrimitiveType!!)
        installer.hook(
            windowMode.getName(),
            "m0",
            Hooker { chain: XposedInterface.Chain? ->
                val mode = chain!!.getArg(0) as Int
                if (enabled() && started && (mode == 12 || mode == 268)) {
                    reconcile()
                    requestRefresh()
                    return@Hooker null
                }
                chain.proceed()
            },
            Int::class.javaPrimitiveType!!,
            kotlin.Boolean::class.javaPrimitiveType!!,
            Long::class.javaPrimitiveType!!
        )
        installer.hook(windowMode.getName(), "o0", Hooker { chain: XposedInterface.Chain? ->
            if (enabled() && started) {
                requestRefresh()
                return@Hooker null
            }
            chain!!.proceed()
        }, Rect::class.java, Rect::class.java)
        installer.hook(
            ext.getName(),
            "updateWindowModeShowState",
            Hooker { chain: XposedInterface.Chain? ->
                val entry = current.get()
                if (entry != null && entry.task > 0) {
                    showTask!!.invoke(
                        extension,
                        0,
                        entry.task,
                        entry.mode,
                        chain!!.getArg(1),
                        false
                    )
                    requestRefresh()
                    return@Hooker null
                }
                chain!!.proceed()
            },
            Int::class.javaPrimitiveType!!,
            kotlin.Boolean::class.javaPrimitiveType!!
        )
        preferences.registerOnSharedPreferenceChangeListener(preferenceChanges)
        installer.hook(
            ext.getName(),
            "goBackPreviousWindowMode",
            Hooker { chain: XposedInterface.Chain? ->
                val entry = current.get()
                if (entry != null) {
                    current.remove()
                    try {
                        restore!!.invoke(extension, 0, entry.task, entry.mode)
                        return@Hooker null
                    } finally {
                        current.set(entry)
                    }
                }
                chain!!.proceed()
            },
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!
        )
        installer.hook(
            ext.getName(),
            "moveWindowModeBound",
            Hooker { chain: XposedInterface.Chain? ->
                val entry = current.get()
                if (entry != null) {
                    move!!.invoke(
                        extension,
                        0,
                        entry.task,
                        entry.mode,
                        chain!!.getArg(1),
                        null,
                        null,
                        chain.getArg(2)
                    )
                    return@Hooker null
                }
                chain!!.proceed()
            },
            Int::class.javaPrimitiveType!!,
            Rect::class.java,
            kotlin.Boolean::class.javaPrimitiveType!!
        )
        installer.hook(ext.getName(), "flingWindowMode", Hooker { chain: XposedInterface.Chain? ->
            val entry = current.get()
            if (entry != null) {
                fling!!.invoke(
                    extension,
                    0,
                    entry.task,
                    entry.mode,
                    chain!!.getArg(0),
                    chain.getArg(1),
                    chain.getArg(2)
                )
                return@Hooker null
            }
            chain!!.proceed()
        }, Float::class.javaPrimitiveType!!, Float::class.javaPrimitiveType!!, Point::class.java)
        installer.hook(
            ext.getName(),
            "flingWindowMode",
            Hooker { chain: XposedInterface.Chain? ->
                val entry = current.get()
                if (entry != null) {
                    fling!!.invoke(
                        extension,
                        0,
                        entry.task,
                        entry.mode,
                        chain!!.getArg(1),
                        chain.getArg(2),
                        chain.getArg(3)
                    )
                    return@Hooker null
                }
                chain!!.proceed()
            },
            Int::class.javaPrimitiveType!!,
            Float::class.javaPrimitiveType!!,
            Float::class.javaPrimitiveType!!,
            Point::class.java
        )
        log.accept("Persistent per-task native bar controllers registered", null)
    }

    @Throws(ReflectiveOperationException::class)
    private fun refresh() {
        val enabled = preferences.getBoolean(ModuleSettings.SMALL_WINDOW_LIMIT_ENABLED, false)
        val power = context!!.getSystemService<PowerManager>(PowerManager::class.java)
        val keyguard = context!!.getSystemService<KeyguardManager>(KeyguardManager::class.java)
        if (!enabled || !power.isInteractive() || keyguard.isKeyguardLocked()) {
            clear()
            return
        }
        val limit = max(
            1, min(
                ModuleSettings.SMALL_WINDOW_LIMIT_MAX,
                preferences.getInt(
                    ModuleSettings.SMALL_WINDOW_LIMIT,
                    ModuleSettings.SMALL_WINDOW_LIMIT_DEFAULT
                )
            )
        )
        val tasks: MutableList<Int> = ArrayList<Int>()
        val rectangles: MutableMap<Int?, Rect?> = HashMap<Int?, Rect?>()
        val modes: MutableMap<Int?, Int?> = HashMap<Int?, Int?>()
        val screen = Point()
        context!!.getSystemService<WindowManager?>(WindowManager::class.java).getDefaultDisplay()
            .getRealSize(screen)
        val manager = context!!.getSystemService<ActivityManager>(ActivityManager::class.java)
        for (task in manager.getRunningTasks(100)) {
            if (taskDisplay!!.getInt(task) != 0 || rawMode!!.invoke(
                    windowConfiguration!!.get(taskConfiguration!!.get(task))
                ) as Int? != 12
            ) continue
            // Ordinary pins moved offscreen remain virtual mode 12; 268 is a separate subtype.
            val mode = virtualMode!!.invoke(extension, 0, task.taskId) as Int
            if (mode != 12 && mode != 268) continue
            val rect = bounds!!.invoke(extension, 0, task.taskId, mode) as Rect?
            if (rect == null || rect.isEmpty() || !isEdgeHidden(
                    rect.left,
                    rect.right,
                    screen.x
                )
            ) continue
            modes.put(task.taskId, mode)
            tasks.add(task.taskId)
            rectangles.put(task.taskId, Rect(rect))
            if (tasks.size >= limit) break
        }
        val state = "tasks=" + tasks + ", native=" + nativeTasks + ", limit=" + limit
        if (state != lastState) {
            lastState = state
            log.accept("Welt handles: " + state, null)
        }
        for (task in ArrayList<Int>(active.keys)) if (!tasks.contains(task)) release(task)
        for (task in tasks) {
            var entry = active.get(task)
            if (entry == null) {
                entry = acquire(modes.get(task)!!)
                entry!!.task = task
                entry.mode = modes.get(task)!!
                controllerMode!!.setInt(entry.controller, entry.mode)
                entry.bounds.set(rectangles.get(task)!!)
                active.put(task, entry)
                if (!barShown!!.getBoolean(entry.controller)) update!!.invoke(
                    entry.controller,
                    entry.bounds
                )
            } else if (entry.mode != modes.get(task) || (entry.bounds != rectangles.get(task)) || !barShown!!.getBoolean(
                    entry.controller
                )
            ) {
                entry.mode = modes.get(task)!!
                controllerMode!!.setInt(entry.controller, entry.mode)
                entry.bounds.set(rectangles.get(task)!!)
                update!!.invoke(entry.controller, entry.bounds)
            }
        }
        arrange(tasks)
    }

    @Throws(ReflectiveOperationException::class)
    private fun acquire(mode: Int): Entry? {
        val original = (if (mode == 12) nativePinBar else nativeWeltBar)!!.get(null)
        val known = owners.get(original)
        if (known == null) {
            val entry = Entry(original)
            owners.put(original, entry)
            return entry
        }
        if (known.task == 0) {
            pool.remove(known)
            return known
        }
        if (!pool.isEmpty()) return pool.removeAt(pool.size - 1)
        val controller: Any = barClass!!.getDeclaredConstructor().newInstance()
        val entry = Entry(controller)
        owners.put(controller, entry)
        initialize!!.invoke(controller, context, mode)
        return entry
    }

    private fun enabled(): kotlin.Boolean {
        return preferences.getBoolean(ModuleSettings.SMALL_WINDOW_LIMIT_ENABLED, false)
    }

    private val preferenceChanges =
        OnSharedPreferenceChangeListener { prefs: SharedPreferences?, key: String? -> requestRefresh() }

    private fun requestRefresh() {
        main.post(Runnable {
            if (!started) return@Runnable
            main.removeCallbacks(tick)
            main.post(tick)
            // A native event can precede the final animation bounds transaction.
            main.removeCallbacks(settled)
            main.postDelayed(settled, 350)
        })
    }

    private val settled = Runnable { reconcile() }
    private fun reconcile() {
        try {
            refresh()
        } catch (error: ReflectiveOperationException) {
            if (!reported) {
                reported = true
                log.accept("Cannot reconcile native task bars", error)
            }
        } catch (error: RuntimeException) {
            if (!reported) {
                reported = true
                log.accept("Cannot reconcile native task bars", error)
            }
        }
    }

    @Throws(ReflectiveOperationException::class)
    private fun release(task: Int) {
        val entry = active.get(task)

        entry!!.task = 0
        toggle!!.invoke(entry.controller, false)
        entry.bounds.setEmpty()
        active.remove(task)
        pool.add(entry)
    }

    @Throws(ReflectiveOperationException::class)
    private fun clear() {
        clearing = true
        try {
            for (task in ArrayList<Int>(active.keys)) release(task)
        } finally {
            clearing = false
        }
    }

    @Throws(ReflectiveOperationException::class)
    private fun arrange(tasks: MutableList<Int>) {
        val screen = Point()
        val wm = context!!.getSystemService<WindowManager>(WindowManager::class.java)
        wm.getDefaultDisplay().getRealSize(screen)
        val occupied: MutableList<Rect> = ArrayList<Rect>()
        val gap = Math.round(8 * context!!.getResources().getDisplayMetrics().density)
        for (task in tasks) {
            val entry = active.get(task)
            val view = rootView!!.get(entry!!.controller) as View?
            if (view == null || !view.isAttachedToWindow()) continue
            val params = view.getLayoutParams() as WindowManager.LayoutParams
            val height = params.height
            val y: Int =
                findSlot(params.y, height, screen.y, gap, entry.bounds.left < 0, occupied)
            if (params.y != y) {
                params.y = y
                wm.updateViewLayout(view, params)
            }
            occupied.add(Rect(entry.bounds.left, y, entry.bounds.right, y + height))
        }
    }

    private class Entry(val controller: Any?) {
        val bounds: Rect = Rect()
        var task: Int = 0
        var mode: Int = 0
    }

    companion object {
        private const val BAR = "com.flyme.systemuitools.windowmode.views.A"
        fun isEdgeHidden(left: Int, right: Int, screenWidth: Int): kotlin.Boolean {
            return left >= screenWidth || right <= 0
        }

        fun findSlot(
            preferred: Int,
            height: Int,
            screen: Int,
            gap: Int,
            left: kotlin.Boolean,
            occupied: MutableList<Rect>
        ): Int {
            val max = max(gap, screen - height - gap)
            val start = max(gap, min(max, preferred))
            var distance = 0
            while (distance <= screen) {
                for (candidate in intArrayOf(start + distance, start - distance)) {
                    if (candidate < gap || candidate > max) continue
                    var free = true
                    for (rect in occupied) if ((rect.left < 0) == left && candidate < rect.bottom + gap && candidate + height + gap > rect.top) {
                        free = false
                        break
                    }
                    if (free) return candidate
                }
                distance += max(1, height + gap)
            }
            return start
        }
    }
}
