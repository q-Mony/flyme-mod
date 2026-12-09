package dev.rikumi.flymemod

import android.content.ComponentName
import android.content.SharedPreferences
import android.graphics.Rect
import android.util.DisplayMetrics
import dev.rikumi.flymemod.SignalHooks.Installer
import dev.rikumi.flymemod.SmallWindowDragOrder.isActive
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.function.BiConsumer
import java.util.function.Consumer
import java.util.function.Predicate
import java.util.function.ToIntFunction
import kotlin.Any
import kotlin.Array
import kotlin.IllegalStateException
import kotlin.Int
import kotlin.Number
import kotlin.RuntimeException
import kotlin.String
import kotlin.Throwable
import kotlin.Throws
import kotlin.arrayOf
import kotlin.math.max
import kotlin.math.min

internal class SmallWindowLimitHooks(
    private val preferences: SharedPreferences,
    private val log: BiConsumer<String, Throwable?>
) {
    private val trimming = ThreadLocal<Trim?>()
    private var displayArea: Field? = null
    private var activityComponent: Field? = null
    private var launchedFromPackage: Field? = null
    private var taskSupervisor: Field? = null
    private var rootActivity: Method? = null
    private var removeTask: Method? = null
    private var childCount: Method? = null
    private var childAt: Method? = null
    private var asTask: Method? = null
    private var mode: Method? = null
    private var home: Method? = null
    private var deferBack: Method? = null
    private var activityCount: Method? = null
    private var rootTask: Method? = null
    private var parent: Method? = null
    private var moveWindow: Method? = null
    private var position: Method? = null
    private val collapsing = ThreadLocal<Boolean?>()
    private var errorLogged = false

    @JvmRecord
    private data class Trim(
        val controller: Any?,
        val incoming: Any?,
        val privatePath: Boolean,
        val floatingDestination: Boolean
    )

    @Throws(ReflectiveOperationException::class)
    fun install(loader: ClassLoader, installer: Installer, deoptimize: Consumer<Method>) {
        val task = loader.loadClass(WM + "Task")
        val container = loader.loadClass(WM + "WindowContainer")
        val base = loader.loadClass(WM + "FlymeWindowControllerBase")
        val mini = loader.loadClass(WM + "FlymeMiniWindowControllerImpl")
        displayArea = base.getDeclaredField("mTaskDisplayArea")
        displayArea!!.setAccessible(true)
        childCount = container.getMethod("getChildCount")
        childAt = container.getMethod("getChildAt", Int::class.javaPrimitiveType)
        asTask = container.getMethod("asTask")
        parent = container.getMethod("getParent")
        rootTask = task.getMethod("getRootTask")
        val activity = loader.loadClass(WM + "ActivityRecord")
        rootActivity = task.getDeclaredMethod("getRootActivity")
        rootActivity!!.setAccessible(true)
        activityComponent = activity.getDeclaredField("mActivityComponent")
        activityComponent!!.setAccessible(true)
        launchedFromPackage = activity.getDeclaredField("launchedFromPackage")
        launchedFromPackage!!.setAccessible(true)
        var type: Class<*>? = task
        while (type != null) {
            try {
                taskSupervisor = type.getDeclaredField("mTaskSupervisor")
                break
            } catch (ignored: NoSuchFieldException) {
            }
            type = type.getSuperclass()
        }
        if (taskSupervisor == null) throw NoSuchFieldException("Task.mTaskSupervisor")
        taskSupervisor!!.setAccessible(true)
        removeTask = loader.loadClass(WM + "ActivityTaskSupervisor")
            .getDeclaredMethod(
                "removeTask",
                task,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                String::class.java
            )
        removeTask!!.setAccessible(true)
        mode = task.getMethod("getWindowingMode")
        home = task.getMethod("isActivityTypeHome")
        activityCount = task.getMethod("getNonFinishingActivityCount")
        deferBack = loader.loadClass(WM + "FlymeTaskExt").getDeclaredMethod("isDeferBack", task)
        deferBack!!.setAccessible(true)
        val areaClass = loader.loadClass(WM + "TaskDisplayArea")
        position = areaClass.getMethod(
            "positionChildAt",
            Int::class.javaPrimitiveType,
            container,
            Boolean::class.javaPrimitiveType
        )
        position!!.setAccessible(true)
        val priority = areaClass.getDeclaredMethod("getPriority", container)
        installer.hook(
            areaClass.getName(),
            priority.getName(),
            Hooker { chain: XposedInterface.Chain? ->
                val result = chain!!.proceed()
                if (!enabled()) return@Hooker result
                val childTask = asTask!!.invoke(chain.getArg(0))
                if (childTask == null) return@Hooker result
                val windowMode = (mode!!.invoke(childTask) as Number).toInt()
                // Native pin priority 2 otherwise prevents an expanded window moving above it.
                if (windowMode == 12 && (result as Number).toInt() == 2) return@Hooker if (isActive(
                        childTask
                    )
                ) 2 else 1
                if (expandedMode(windowMode) && true != deferBack!!.invoke(
                        null,
                        childTask
                    )
                ) return@Hooker 2
                result
            },
            container
        )
        val topChildren = areaClass.getDeclaredMethod("isAlwaysOnTopChildren", task)
        installer.hook(
            areaClass.getName(),
            topChildren.getName(),
            Hooker { chain: XposedInterface.Chain? ->
                val result = chain!!.proceed()
                val childTask = chain.getArg(0)
                if (enabled() && childTask != null && expandedMode((mode!!.invoke(childTask) as Number).toInt())
                    && (true != deferBack!!.invoke(null, childTask))
                ) return@Hooker true
                result
            },
            task
        )
        // Flyme's override calls super before adding defer-back tasks to this group.
        deoptimize.accept(
            loader.loadClass(WM + "FlymeTaskDisplayArea")
                .getDeclaredMethod("isAlwaysOnTopChildren", task)
        )
        for (name in arrayOf<String>(
            "findMinPositionForRootTask",
            "findMaxPositionForRootTask"
        )) deoptimize.accept(areaClass.getDeclaredMethod(name, task))
        deoptimize.accept(
            areaClass.getDeclaredMethod(
                "assignRootTaskOrdering",
                loader.loadClass("android.view.SurfaceControl\$Transaction")
            )
        )
        val animationLayer = loader.loadClass(WM + "FlymeTaskDisplayArea")
            .getDeclaredMethod(
                "getWinAppAnimationLayer",
                kotlin.Boolean::class.javaPrimitiveType,
                kotlin.Boolean::class.javaPrimitiveType
            )
        animationLayer.setAccessible(true)
        mini.getDeclaredMethod("getAnimationLeashParent", task)
        installer.hook(
            mini.getName(),
            "getAnimationLeashParent",
            Hooker { chain: XposedInterface.Chain? ->
                val result = chain!!.proceed()
                val target = chain.getArg(0)
                if (result != null && enabled() && target != null && expandedMode(
                        (mode!!.invoke(
                            target
                        ) as Number).toInt()
                    )
                    && (true != deferBack!!.invoke(null, target))
                ) return@Hooker animationLayer.invoke(
                    displayArea!!.get(chain.getThisObject()),
                    true,
                    true
                )
                result
            },
            task
        )
        val taskParentSurface = container.getMethod("getParentSurfaceControl")
        taskParentSurface.setAccessible(true)
        val subtype = loader.loadClass(WM + "FlymeTaskExt")
            .getDeclaredMethod("getWindowSubtype", container)
        subtype.setAccessible(true)
        task.getDeclaredMethod("getAnimationLeashParent")
        installer.hook(
            task.getName(),
            "getAnimationLeashParent",
            Hooker { chain: XposedInterface.Chain? ->
                val target = chain!!.getThisObject()
                if (enabled() && (mode!!.invoke(target) as Number).toInt() == 12 && (subtype.invoke(
                        null,
                        target
                    ) as Number).toInt() == 0
                ) {
                    val surface = taskParentSurface.invoke(target)
                    if (surface != null) return@Hooker surface
                }
                chain.proceed()
            })
        for (method in loader.loadClass(WM + "SurfaceAnimator")
            .getDeclaredMethods()) if (method.getName() == "createAnimationLeash"
            || method.getName() == "startAnimation"
        ) deoptimize.accept(method)
        for (method in arrayOf<Method>(
            childCount!!, childAt!!, asTask!!, parent!!, rootTask!!,
            mode!!, home!!, activityCount!!
        )) method.setAccessible(true)
        val predicates = arrayOf<String?>(
            "FlymeWindowControllerBase", "FlymeMiniWindowControllerImpl",
            "FlymeFreeFormWindowControllerImpl", "FlymeWeltWindowControllerImpl"
        )
        for (name in predicates) loader.loadClass(WM + name)
            .getDeclaredMethod("needPositionTaskAtBottom", task, task)
        val move = base.getDeclaredMethod(
            "moveTasksToOtherWindowInner",
            task,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            kotlin.Boolean::class.javaPrimitiveType,
            kotlin.Boolean::class.javaPrimitiveType
        )
        moveWindow = move
        moveWindow!!.setAccessible(true)
        val under = base.getDeclaredMethod("moveUnderWindowTaskToBack", task)
        val miniUnder = mini.getDeclaredMethod("moveUnderTaskToBack", task)
        mini.getDeclaredMethod(
            "positionWindowTaskAtBottom",
            task,
            kotlin.Boolean::class.javaPrimitiveType
        )
        val shouldBack = mini.getDeclaredMethod("shouldToBack", task, task)
        val front = loader.loadClass(WM + "FlymeFreeFormWindowControllerImpl")
            .getDeclaredMethod("onTaskMoveToFront", String::class.java, task)
        val switchFront = mini.getDeclaredMethod(
            "postSwitchTasksByNewFrontTask",
            task,
            task,
            Int::class.javaPrimitiveType,
            kotlin.Boolean::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            kotlin.Boolean::class.javaPrimitiveType
        )
        val factory = loader.loadClass(WM + "FlymeFeatureFactory")
        deoptimize.accept(factory.getDeclaredMethod("getAnimationLeashParent", task))
        deoptimize.accept(
            loader.loadClass(WM + "FlymeFreeFormWindowControllerImpl")
                .getDeclaredMethod("getAnimationLeashParent", task)
        )
        val invisible =
            factory.getDeclaredMethod("isWindowContainerWillInvisible", container, container)
        val resultOne = loader.loadClass("flyme.hook.Inject\$ResultOne")
        val visibilityResult = resultOne.getField("arg1")
        val inject = loader.loadClass(WM + "FlymeWindowManagerInjectImpl")
        val injectInvisible = inject.getDeclaredMethod(
            "isWindowContainerWillInvisible",
            resultOne,
            container,
            container
        )
        val pausing = mini.getDeclaredMethod("onTaskStartPausing", task, activity)
        installer.hook(
            factory.getName(),
            "isWindowContainerWillInvisible",
            Hooker { chain: XposedInterface.Chain? ->
                if (enabled() && retainedPair(
                        chain!!.getArg(0),
                        chain.getArg(1)
                    )
                ) return@Hooker false
                chain!!.proceed()
            },
            container,
            container
        )

        installer.hook(
            inject.getName(),
            "isWindowContainerWillInvisible",
            Hooker { chain: XposedInterface.Chain? ->
                val result = chain!!.proceed()
                if (enabled() && retainedPair(
                        chain.getArg(1),
                        chain.getArg(2)
                    )
                ) visibilityResult.set(chain.getArg(0), false)
                result
            },
            resultOne,
            container,
            container
        )
        installer.hook(mini.getName(), "shouldToBack", Hooker { chain: XposedInterface.Chain? ->
            val result = chain!!.proceed()
            val incoming = chain.getArg(0)
            val old = chain.getArg(1)
            if (true == result && enabled() && isFloating(incoming) && isFloating(old)
                && (true != deferBack!!.invoke(
                    null,
                    old
                )) && (activityCount!!.invoke(old) as Number).toInt() > 0 && keep(
                    chain.getThisObject(),
                    incoming,
                    old
                )
            ) return@Hooker false
            result
        }, task, task)

        for (name in arrayOf<String>(
            "FlymeMiniWindowControllerImpl",
            "FlymeFreeFormWindowControllerImpl"
        )) {
            installer.hook(WM + name, "onTaskMoveToFront", Hooker { chain: XposedInterface.Chain? ->
                val result = chain!!.proceed()
                collapseOtherExpanded(chain.getThisObject(), chain.getArg(1))
                result
            }, String::class.java, task)
        }
        val update = mini.getDeclaredMethod(
            "updateWindowModeInfo",
            task,
            Int::class.javaPrimitiveType,
            kotlin.Boolean::class.javaPrimitiveType,
            kotlin.Boolean::class.javaPrimitiveType
        )
        installer.hook(
            mini.getName(),
            update.getName(),
            Hooker { chain: XposedInterface.Chain? ->
                val result = chain!!.proceed()
                if (true == chain.getArg(2)) collapseOtherExpanded(
                    chain.getThisObject(),
                    chain.getArg(0)
                )
                result
            },
            task,
            Int::class.javaPrimitiveType!!,
            kotlin.Boolean::class.javaPrimitiveType!!,
            kotlin.Boolean::class.javaPrimitiveType!!
        )
        for (entry in arrayOf<Array<String?>?>(
            arrayOf<String?>(mini.getName(), "enterMiniWindowWithoutWindowMode"),
            arrayOf<String?>(
                WM + "FlymeFreeFormWindowControllerImpl",
                "enterFreeWindowWithoutWindowModeChange"
            )
        )) {
            val enter = loader.loadClass(entry!![0])
                .getDeclaredMethod(entry[1], task, kotlin.Boolean::class.javaPrimitiveType)
            installer.hook(entry[0]!!, entry[1]!!, Hooker { chain: XposedInterface.Chain? ->
                val result = chain!!.proceed()
                if (true == result) collapseOtherExpanded(
                    chain.getThisObject(),
                    chain.getArg(0)
                )
                result
            }, task, kotlin.Boolean::class.javaPrimitiveType!!)
            deoptimize.accept(enter)
        }
        deoptimize.accept(update)
        deoptimize.accept(mini.getDeclaredMethod("onTaskMoveToFront", String::class.java, task))
        for (name in predicates) {
            installer.hook(
                WM + name,
                "needPositionTaskAtBottom",
                Hooker { chain: XposedInterface.Chain? ->
                    val result = chain!!.proceed()
                    val trim = trimming.get()
                    if (trim == null || !trim.floatingDestination || trim.controller !== chain.getThisObject() || trim.incoming !== chain.getArg(
                            0
                        ) || !enabled()
                    ) return@Hooker result
                    val candidate = chain.getArg(1)
                    if (candidate === trim.incoming) return@Hooker false

                    if (isFloating(candidate) && true != home!!.invoke(candidate)) return@Hooker !keep(
                        trim.controller,
                        trim.incoming,
                        candidate
                    )
                    result
                },
                task,
                task
            )
        }
        installer.hook(
            base.getName(),
            "moveTasksToOtherWindowInner",
            Hooker { chain: XposedInterface.Chain? ->
                val previous = trimming.get()
                trimming.set(
                    Trim(
                        chain!!.getThisObject(), chain.getArg(0), false,
                        floatingMode((chain.getArg(1) as Number).toInt())
                    )
                )
                try {
                    return@Hooker chain.proceed()
                } finally {
                    if (previous == null) trimming.remove() else trimming.set(previous)
                }
            },
            task,
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            kotlin.Boolean::class.javaPrimitiveType!!,
            kotlin.Boolean::class.javaPrimitiveType!!
        )
        installer.hook(
            base.getName(),
            "moveUnderWindowTaskToBack",
            Hooker { chain: XposedInterface.Chain? ->
                val previous = trimming.get()
                if (previous == null) {
                    val incoming = chain!!.getArg(0)
                    trimming.set(
                        Trim(
                            chain.getThisObject(), incoming, false,
                            incoming != null && floatingMode((mode!!.invoke(incoming) as Number).toInt())
                        )
                    )
                }
                try {
                    return@Hooker chain!!.proceed()
                } finally {
                    if (previous == null) trimming.remove() else trimming.set(previous)
                }
            },
            task
        )
        installer.hook(
            mini.getName(),
            "moveUnderTaskToBack",
            Hooker { chain: XposedInterface.Chain? ->
                val previous = trimming.get()
                trimming.set(Trim(chain!!.getThisObject(), chain.getArg(0), true, true))
                try {
                    return@Hooker chain.proceed()
                } finally {
                    if (previous == null) trimming.remove() else trimming.set(previous)
                }
            },
            task
        )
        installer.hook(
            mini.getName(),
            "positionWindowTaskAtBottom",
            Hooker { chain: XposedInterface.Chain? ->
                val trim = trimming.get()
                if (trim != null && trim.privatePath && trim.controller === chain!!.getThisObject() && enabled()
                    && keep(trim.controller, trim.incoming, chain.getArg(0))
                ) return@Hooker false
                chain!!.proceed()
            },
            task,
            kotlin.Boolean::class.javaPrimitiveType!!
        )
        deoptimize.accept(move)
        deoptimize.accept(under)
        deoptimize.accept(miniUnder)
        deoptimize.accept(shouldBack)
        deoptimize.accept(front)
        deoptimize.accept(switchFront)
        deoptimize.accept(invisible)
        deoptimize.accept(injectInvisible)
        deoptimize.accept(pausing)
        deoptimize.accept(
            loader.loadClass(WM + "TaskFragment").getDeclaredMethod("getVisibility", activity)
        )
        for (method in loader.loadClass(WM + "FlymeFreeFormWindowControllerImpl")
            .getDeclaredMethods()) if (method.getName() == "onTaskStartPausing") deoptimize.accept(
            method
        )
        deoptimize.accept(
            mini.getDeclaredMethod(
                "enterMiniWindowWithoutWindowMode",
                task,
                kotlin.Boolean::class.javaPrimitiveType
            )
        )
        deoptimize.accept(mini.getDeclaredMethod("moveWindowTaskToBackIfNeed"))
        deoptimize.accept(
            loader.loadClass(WM + "FlymeWeltWindowControllerImpl")
                .getDeclaredMethod("moveWindowTaskToBackIfNeed")
        )
        installPlacement(loader, installer, deoptimize)
        log.accept(
            "Flyme small-window limit hooks registered: concurrent pin visibility, expanded-window handoff and automatic eviction paths covered",
            null
        )
    }

    @Throws(ReflectiveOperationException::class)
    private fun installPlacement(
        loader: ClassLoader, installer: Installer,
        deoptimize: Consumer<Method>
    ) {
        val task = loader.loadClass(WM + "Task")
        val pin = loader.loadClass(WM + "FlymePinWindowControllerImpl")
        val info = loader.loadClass(WM + "FlymePinWindowInfo")
        val window = loader.loadClass(WM + "FlymeWindowInfo")
        val getInfo = loader.loadClass(WM + "FlymeTaskExt").getDeclaredMethod("getWindowInfo", task)
        getInfo.setAccessible(true)
        val visible = window.getMethod("getVisibleBound")
        visible.setAccessible(true)
        val drag = info.getDeclaredMethod("getDragBound")
        drag.setAccessible(true)
        val move = info.getDeclaredMethod(
            "updatePosition",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            kotlin.Boolean::class.javaPrimitiveType
        )
        move.setAccessible(true)
        val hidden = loader.loadClass(WM + "FlymeFloatWindowInfo").getDeclaredMethod("isHidden")
        hidden.setAccessible(true)
        val getDisplay = task.getMethod("getDisplayContent")
        getDisplay.setAccessible(true)
        val metrics = loader.loadClass(WM + "DisplayContent").getMethod("getDisplayMetrics")
        metrics.setAccessible(true)
        val entering = ThreadLocal<Any?>()
        installer.hook(
            pin.getName(),
            "updateWindowModeInfo",
            Hooker { chain: XposedInterface.Chain? ->
                val previous = entering.get()
                if (enabled() && chain!!.getArg(2) as Boolean && chain.getArg(1) as Int != 12) entering.set(
                    chain.getArg(0)
                )
                try {
                    return@Hooker chain!!.proceed()
                } finally {
                    if (previous == null) entering.remove() else entering.set(previous)
                }
            },
            task,
            Int::class.javaPrimitiveType!!,
            kotlin.Boolean::class.javaPrimitiveType!!,
            kotlin.Boolean::class.javaPrimitiveType!!
        )
        installer.hook(
            pin.getName(),
            "createWindowInfo",
            Hooker { chain: XposedInterface.Chain? ->
                val result = chain!!.proceed()
                val incoming = chain.getArg(0)
                if (!enabled() || entering.get() !== incoming || !info.isInstance(result)) return@Hooker result
                try {
                    val bounds = visible.invoke(result) as Rect?
                    val safe = drag.invoke(result) as Rect?
                    val area = displayArea!!.get(chain.getThisObject())
                    for (i in (childCount!!.invoke(area) as Number).toInt() - 1 downTo 0) {
                        val other = asTask!!.invoke(childAt!!.invoke(area, i))
                        if (other == null || other === incoming || mode!!.invoke(other) as Int? != 12) continue
                        val old = getInfo.invoke(null, other)
                        if (!info.isInstance(old) || true == hidden.invoke(old)) continue
                        val last = visible.invoke(old) as Rect?
                        if (!Rect.intersects(last!!, safe!!)) continue
                        val density =
                            (metrics.invoke(getDisplay.invoke(incoming)) as DisplayMetrics).density
                        val x = max(safe.left, min(safe.right - bounds!!.width(), last.left))
                        val y: Int = nextPinTop(
                            last.bottom,
                            bounds.height(),
                            safe.top,
                            safe.bottom,
                            Math.round(8 * density)
                        )
                        move.invoke(result, x, y, true)
                        break
                    }
                } catch (error: ReflectiveOperationException) {
                    reportCountingError(error)
                } catch (error: RuntimeException) {
                    reportCountingError(error)
                }
                result
            },
            task,
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!
        )
        deoptimize.accept(
            pin.getDeclaredMethod(
                "updateWindowModeInfo",
                task,
                Int::class.javaPrimitiveType,
                kotlin.Boolean::class.javaPrimitiveType,
                kotlin.Boolean::class.javaPrimitiveType
            )
        )
    }

    private fun collapseOtherExpanded(controller: Any?, incoming: Any?) {
        var incoming = incoming
        if (!enabled() || true == collapsing.get() || incoming == null) return
        try {
            incoming = rootTask!!.invoke(incoming)
            if (incoming == null || !expandedMode((mode!!.invoke(incoming) as Number).toInt())) return
            val area = displayArea!!.get(controller)
            if (parent!!.invoke(incoming) !== area) return
            // Snapshot first: native mode changes can reorder the display area's children.
            val expanded: MutableList<Any?> = ArrayList<Any?>()
            for (i in (childCount!!.invoke(area) as Number).toInt() - 1 downTo 0) {
                val candidate = asTask!!.invoke(childAt!!.invoke(area, i))
                if (candidate != null && candidate !== incoming && (expandedMode(
                        (mode!!.invoke(
                            candidate
                        ) as Number).toInt()
                    )
                            || (isFloating(candidate) && isMoreApps(candidate)))
                    && (true != deferBack!!.invoke(
                        null,
                        candidate
                    )) && (activityCount!!.invoke(candidate) as Number).toInt() > 0
                ) expanded.add(candidate)
            }
            collapsing.set(true)
            try {
                for (candidate in expanded) {
                    if (isMoreApps(candidate)) {
                        removeTask!!.invoke(
                            taskSupervisor!!.get(candidate), candidate, false, true,
                            "flyme-mod-more-apps-selected"
                        )
                    } else moveWindow!!.invoke(controller, candidate, 12, 0, true, true)
                }
                // Shrinking can reorder children. Reapply native ordering with the new priorities.
                position!!.invoke(area, Int.Companion.MAX_VALUE, incoming, false)
            } finally {
                collapsing.remove()
            }
        } catch (error: ReflectiveOperationException) {
            reportCountingError(error)
        } catch (error: RuntimeException) {
            reportCountingError(error)
        }
    }

    @Throws(ReflectiveOperationException::class)
    private fun isMoreApps(task: Any?): kotlin.Boolean {
        val activity = rootActivity!!.invoke(task)
        if (activity == null) return false
        val component = activityComponent!!.get(activity) as ComponentName?
        return component != null && isMoreAppsComponent(
            component.getPackageName(), component.getClassName(),
            launchedFromPackage!!.get(activity) as String?
        )
    }

    private fun enabled(): kotlin.Boolean {
        return preferences.getBoolean(ModuleSettings.SMALL_WINDOW_LIMIT_ENABLED, false)
    }

    @Throws(ReflectiveOperationException::class)
    private fun isFloating(task: Any?): kotlin.Boolean {
        return task != null && floatingMode((mode!!.invoke(task) as Number).toInt())
    }

    private fun keep(controller: Any?, incoming: Any?, candidate: Any?): kotlin.Boolean {
        try {
            return keepInArea(displayArea!!.get(controller), incoming, candidate)
        } catch (error: ReflectiveOperationException) {
            reportCountingError(error)
            return false
        } catch (error: RuntimeException) {
            reportCountingError(error)
            return false
        }
    }

    private fun retainedPair(lower: Any?, upper: Any?): kotlin.Boolean {
        try {
            if (lower == null || upper == null) return false
            val lowerTask = asTask!!.invoke(lower)
            val upperTask = asTask!!.invoke(upper)
            if (lowerTask == null || upperTask == null) return false
            val old = rootTask!!.invoke(lowerTask)
            val incoming = rootTask!!.invoke(upperTask)
            if (old === incoming || !isFloating(old) || !isFloating(incoming) || true == deferBack!!.invoke(
                    null,
                    old
                )
            ) return false
            val area = parent!!.invoke(old)
            return area != null && area === parent!!.invoke(incoming) && keepInArea(
                area,
                incoming,
                old
            )
        } catch (error: ReflectiveOperationException) {
            reportCountingError(error)
            return false
        } catch (error: RuntimeException) {
            reportCountingError(error)
            return false
        }
    }

    private fun reportCountingError(error: Throwable?) {
        if (!errorLogged) {
            errorLogged = true
            log.accept("Cannot count Flyme window-mode tasks", error)
        }
    }

    @Throws(ReflectiveOperationException::class)
    private fun keepInArea(area: Any?, incoming: Any?, candidate: Any?): kotlin.Boolean {
        val count = (childCount!!.invoke(area) as Number).toInt()
        val ordered: MutableList<Any?> = ArrayList<Any?>(count)
        for (i in count - 1 downTo 0) {
            val child = asTask!!.invoke(childAt!!.invoke(area, i))
            if (child != null) ordered.add(child)
        }
        val limit = max(1, ModuleSettings.SMALL_WINDOW_LIMIT_MAX)
        return retain(ordered, incoming, candidate, limit, ToIntFunction { value: Any? ->
            try {
                return@ToIntFunction (mode!!.invoke(value) as Number).toInt()
            } catch (error: ReflectiveOperationException) {
                throw IllegalStateException(error)
            }
        }, Predicate { value: Any? ->
            try {
                return@Predicate home!!.invoke(value) as Boolean
            } catch (error: ReflectiveOperationException) {
                throw IllegalStateException(error)
            }
        })
    }

    companion object {
        private const val WM = "com.android.server.wm."
        fun nextPinTop(previousBottom: Int, height: Int, top: Int, bottom: Int, gap: Int): Int {
            val next = max(top, previousBottom + gap)
            return if (next.toLong() + height <= bottom) next else top
        }

        @JvmStatic
        fun expandedMode(mode: Int): kotlin.Boolean {
            return mode == 11 || mode == 1035
        }

        fun isMoreAppsComponent(
            packageName: String?,
            className: String?,
            launchedFrom: String?
        ): kotlin.Boolean {
            return "com.flyme.systemuitools" == packageName
                    && ("com.flyme.systemuitools.windowmode.views.MoreAppWindow" == className
                    || ("com.flyme.systemuitools" == launchedFrom
                    && "com.flyme.systemuitools.windowmode.views.SlideLaunchAppSettings" == className))
        }

        fun floatingMode(mode: Int): kotlin.Boolean {
            return mode == 11 || mode == 12 || mode == 1035 || mode == 268
        }

        fun retain(
            ordered: MutableList<Any?>, incoming: Any?, candidate: Any?, limit: Int,
            mode: ToIntFunction<Any?>, home: Predicate<Any?>
        ): kotlin.Boolean {
            if (candidate === incoming) return true
            var rank = 1
            for (task in ordered) {
                if (home.test(task)) break
                if (task === incoming || !floatingMode(mode.applyAsInt(task))) continue
                rank++
                if (task === candidate) return rank <= limit
            }
            return false
        }
    }
}
