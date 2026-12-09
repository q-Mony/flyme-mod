package dev.rikumi.flymemod

import android.content.SharedPreferences
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Region
import android.os.Handler
import android.os.Message
import android.view.InputEvent
import android.view.MotionEvent
import dev.rikumi.flymemod.SignalHooks.Installer
import dev.rikumi.flymemod.SmallWindowDragOrder.begin
import dev.rikumi.flymemod.SmallWindowDragOrder.end
import dev.rikumi.flymemod.SmallWindowDragOrder.isActive
import dev.rikumi.flymemod.SmallWindowLimitHooks.Companion.expandedMode
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.function.BiConsumer
import java.util.function.Consumer
import kotlin.Any
import kotlin.Array
import kotlin.Float
import kotlin.FloatArray
import kotlin.Int
import kotlin.Long
import kotlin.Number
import kotlin.RuntimeException
import kotlin.String
import kotlin.Throwable
import kotlin.Throws
import kotlin.arrayOf
import kotlin.math.floor
import kotlin.math.max
import kotlin.synchronized

internal class SmallWindowInputHooks(
    private val preferences: SharedPreferences,
    private val log: BiConsumer<String, Throwable?>
) {
    private var count: Method? = null
    private var child: Method? = null
    private var asTask: Method? = null
    private var taskArea: Method? = null
    private var windowRoot: Method? = null
    private var windowInfo: Method? = null
    private var subtype: Method? = null
    private var visible: Method? = null
    private var hidden: Method? = null
    private var bounds: Method? = null
    private var position: Method? = null
    private var mode: Method? = null
    private var deferBack: Method? = null
    private var pinInfo: Class<*>? = null
    private var floatInfoClass: Class<*>? = null
    private var controllerArea: Field? = null
    private var controllerWms: Field? = null
    private var globalLock: Field? = null
    private var handle: Field? = null
    private var replaceCrop: Field? = null
    private var touchRegion: Field? = null
    private var clearCrop: Method? = null
    private var layout: Method? = null
    private var reparent: Method? = null
    private var show: Method? = null
    private var reported = false

    @Throws(ReflectiveOperationException::class)
    fun install(loader: ClassLoader, installer: Installer, deoptimize: Consumer<Method>) {
        val container = loader.loadClass(WM + "WindowContainer")
        val task = loader.loadClass(WM + "Task")
        val area = loader.loadClass(WM + "TaskDisplayArea")
        val window = loader.loadClass(WM + "WindowState")
        val transaction = loader.loadClass("android.view.SurfaceControl\$Transaction")
        val surface = loader.loadClass("android.view.SurfaceControl")
        val consumer = loader.loadClass(WM + "InputConsumerImpl")
        val inputHandle = loader.loadClass("android.view.InputWindowHandle")
        val base = loader.loadClass(WM + "FlymeWindowControllerBase")
        val ext = loader.loadClass(WM + "FlymeTaskExt")
        deferBack = accessible(ext.getDeclaredMethod("isDeferBack", task))
        val floatInfo = loader.loadClass(WM + "FlymeFloatWindowInfo")
        floatInfoClass = floatInfo
        mode = accessible(task.getMethod("getWindowingMode"))
        pinInfo = loader.loadClass(WM + "FlymePinWindowInfo")
        count = container.getMethod("getChildCount")
        child = container.getMethod("getChildAt", Int::class.javaPrimitiveType)
        asTask = container.getMethod("asTask")
        taskArea = container.getMethod("getDisplayArea")
        visible = container.getMethod("isVisibleRequested")
        windowRoot = window.getMethod("getRootTask")
        windowInfo = accessible(ext.getDeclaredMethod("getWindowInfo", task))
        subtype = accessible(ext.getDeclaredMethod("getWindowSubtype", container))
        hidden = accessible(floatInfo.getDeclaredMethod("isHidden"))
        bounds = accessible(floatInfo.getDeclaredMethod("getVisibleBound"))
        position = area.getMethod(
            "positionChildAt",
            Int::class.javaPrimitiveType,
            container,
            Boolean::class.javaPrimitiveType
        )
        controllerArea = field(base, "mTaskDisplayArea")
        controllerWms = field(base, "mWindowManager")
        globalLock = field(loader.loadClass(WM + "WindowManagerService"), "mGlobalLock")
        handle = field(consumer, "mWindowHandle")
        replaceCrop = inputHandle.getField("replaceTouchableRegionWithCrop")
        touchRegion = inputHandle.getField("touchableRegion")
        clearCrop = inputHandle.getMethod("setTouchableRegionCrop", surface)
        layout = accessible(consumer.getDeclaredMethod("layout", transaction, Rect::class.java))
        reparent = accessible(consumer.getDeclaredMethod("reparent", transaction, container))
        show = accessible(
            consumer.getDeclaredMethod(
                "show",
                transaction,
                Int::class.javaPrimitiveType
            )
        )
        for (method in arrayOf<Method>(
            count!!,
            child!!,
            asTask!!,
            taskArea!!,
            visible!!,
            windowRoot!!,
            position!!
        )) method.setAccessible(true)
        val inject = loader.loadClass(WM + "FlymeWindowManagerInjectImpl")
        val result = loader.loadClass("flyme.hook.Inject\$ResultOne")
        val arg1 = result.getField("arg1")
        val accept = inject.getDeclaredMethod(
            "injectInputMonitorAcceptWindow",
            result,
            consumer,
            transaction,
            window
        )
        installer.hook(inject.getName(), accept.getName(), Hooker { chain: XposedInterface.Chain? ->
            // The native consumer is above all task surfaces; exclude expanded windows.
            val pending = true == arg1.get(chain!!.getArg(0))
            val value = chain.proceed()
            if (enabled() && pending && false == arg1.get(chain.getArg(0))) {
                try {
                    val root = windowRoot!!.invoke(chain.getArg(3))
                    if (root != null) updateRegion(
                        chain.getArg(1),
                        chain.getArg(2),
                        taskArea!!.invoke(root)
                    )
                } catch (error: ReflectiveOperationException) {
                    report(error)
                } catch (error: RuntimeException) {
                    report(error)
                }
            }
            value
        }, result, consumer, transaction, window)
        val pin = loader.loadClass(WM + "FlymePinWindowControllerImpl")
        val input = pin.getDeclaredMethod("onInputEvent", InputEvent::class.java)
        installer.hook(pin.getName(), input.getName(), Hooker { chain: XposedInterface.Chain? ->
            val event = chain!!.getArg(0)
            if (event is MotionEvent) {
                val controller = chain.getThisObject()
                val lock: Any?
                val displayArea: Any?
                try {
                    lock = globalLock!!.get(controllerWms!!.get(controller))
                    displayArea = controllerArea!!.get(controller)
                } catch (error: ReflectiveOperationException) {
                    report(error)
                    return@Hooker chain.proceed()
                } catch (error: RuntimeException) {
                    report(error)
                    return@Hooker chain.proceed()
                }

                synchronized(lock) {
                    val finish = event.getActionMasked() == MotionEvent.ACTION_UP
                            || event.getActionMasked() == MotionEvent.ACTION_CANCEL
                    try {
                        if (enabled() && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                            val selected: Any? =
                                hit(pins(displayArea), event.getRawX(), event.getRawY())
                            begin(displayArea, selected)
                            if (selected != null) position!!.invoke(
                                displayArea,
                                (count!!.invoke(displayArea) as Number).toInt(), selected, true
                            )
                        }
                    } catch (error: ReflectiveOperationException) {
                        report(error)
                    } catch (error: RuntimeException) {
                        report(error)
                    }
                    try {
                        return@Hooker chain.proceed()
                    } finally {
                        if (finish) {
                            val selected = end(displayArea)
                            try {
                                if (enabled() && selected != null) restoreExpanded(displayArea)
                            } catch (error: ReflectiveOperationException) {
                                report(error)
                            } catch (error: RuntimeException) {
                                report(error)
                            }
                        }
                    }
                }
            }
            chain.proceed()
        }, InputEvent::class.java)
        deoptimize.accept(accept)
        deoptimize.accept(input)
        deoptimize.accept(
            loader.loadClass(WM + "InputMonitor\$UpdateInputForAllWindowsConsumer")
                .getDeclaredMethod("accept", window)
        )
        installTaskRestore(pin, base, task, transaction, installer, deoptimize)
        log.accept(
            "Flyme retained pin-window touch regions and native gesture targeting registered",
            null
        )
    }

    @Throws(ReflectiveOperationException::class)
    private fun installTaskRestore(
        pin: Class<*>, base: Class<*>, task: Class<*>, transaction: Class<*>?,
        installer: Installer, deoptimize: Consumer<Method>
    ) {
        val restore = pin.getDeclaredMethod(
            "switchPinTaskToMinimizeModeIfNeed",
            task,
            kotlin.Boolean::class.javaPrimitiveType
        )
        val dispatch: Method = accessible(
            pin.getDeclaredMethod(
                "onHandleMessage",
                Handler::class.java,
                Message::class.java
            )
        )
        val top = base.getDeclaredMethod("getTopWindowModeRootTask")
        val parent: Method = accessible(task.getMethod("getParent"))
        val handlerField: Field = field(base, "mHandler")
        val target = ThreadLocal<Array<Any?>?>()
        val resolve: Method = accessible(
            base.getDeclaredMethod(
                "getWindowModeRootTask",
                Int::class.javaPrimitiveType
            )
        )
        val taskId: Field = field(task, "mTaskId")
        val targetKey = "dev.flyme.twowindows.pin_task"

        installer.hook(
            Handler::class.java.getName(),
            "sendMessageAtTime",
            Hooker { chain: XposedInterface.Chain? ->
                val selected = target.get()
                if (selected != null && handlerField.get(selected[0]) === chain!!.getThisObject()) (chain.getArg(
                    0
                ) as Message).getData().putInt(targetKey, taskId.getInt(selected[1]))
                chain!!.proceed()
            },
            Message::class.java,
            Long::class.javaPrimitiveType!!
        )
        installer.hook(pin.getName(), "onHandleMessage", Hooker { chain: XposedInterface.Chain? ->
            val message = chain!!.getArg(1) as Message
            val data = message.peekData()
            val id = if (data == null) 0 else data.getInt(targetKey, 0)
            if (id <= 0) return@Hooker chain.proceed()
            val controller = chain.getThisObject()
            val lock = globalLock!!.get(controllerWms!!.get(controller))
            synchronized(lock!!) {
                val selected = resolve.invoke(controller, id)
                if (selected == null) return@Hooker null
                val previous = target.get()
                target.set(arrayOf<Any?>(controller, selected))
                try {
                    return@Hooker chain.proceed()
                } finally {
                    if (previous == null) target.remove() else target.set(previous)
                }
            }
        }, Handler::class.java, Message::class.java)
        for (name in arrayOf<String>("fling", "moveWindowModeBound")) {
            val parameters: Array<Class<*>> = if (name == "fling")
                arrayOf<Class<*>>(
                    Int::class.javaPrimitiveType!!,
                    Float::class.javaPrimitiveType!!,
                    Float::class.javaPrimitiveType!!,
                    Rect::class.java,
                    Point::class.java
                )
            else
                arrayOf<Class<*>>(
                    Int::class.javaPrimitiveType!!,
                    Rect::class.java,
                    FloatArray::class.java,
                    FloatArray::class.java,
                    Boolean::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!
                )
            val method = pin.getDeclaredMethod(name, *parameters)
            installer.hook(pin.getName(), name, Hooker { chain: XposedInterface.Chain? ->
                val id = chain!!.getArg(0) as Int
                if (!enabled() || id <= 0) return@Hooker chain.proceed()
                val controller = chain.getThisObject()
                val lock = globalLock!!.get(controllerWms!!.get(controller))
                synchronized(lock!!) {
                    val selected = resolve.invoke(controller, id)
                    if (selected == null) return@Hooker if (name == "fling") false else null
                    val previous = target.get()
                    target.set(arrayOf<Any?>(controller, selected))
                    try {
                        return@Hooker chain.proceed()
                    } finally {
                        if (previous == null) target.remove() else target.set(previous)
                    }
                }
            }, *parameters)
            deoptimize.accept(method)
        }
        deoptimize.accept(
            Handler::class.java.getDeclaredMethod(
                "sendMessageDelayed",
                Message::class.java,
                Long::class.javaPrimitiveType
            )
        )
        deoptimize.accept(Message::class.java.getDeclaredMethod("sendToTarget"))
        installer.hook(base.getName(), top.getName(), Hooker { chain: XposedInterface.Chain? ->
            val selected = target.get()
            if (selected != null && selected[0] === chain!!.getThisObject()) {
                val selectedTask = selected[1]
                return@Hooker if (parent.invoke(selectedTask) != null && mode!!.invoke(selectedTask) as Int? == 12)
                    selectedTask
                else
                    null
            }
            chain!!.proceed()
        })
        installer.hook(pin.getName(), restore.getName(), Hooker { chain: XposedInterface.Chain? ->
            if (!enabled()) return@Hooker chain!!.proceed()
            val controller = chain!!.getThisObject()
            val selected = chain.getArg(0)
            val info = windowInfo!!.invoke(null, selected)
            if (info == null) return@Hooker chain.proceed()
            val from = Rect(bounds!!.invoke(info) as Rect?)
            val minimize = chain.getArg(1) as kotlin.Boolean
            val handler = handlerField.get(controller) as Handler?

            handler!!.post(Runnable {
                val previous = target.get()
                target.set(arrayOf<Any?>(controller, selected))
                val message = Message.obtain(handler, 6, if (minimize) 1 else 0, 0, from)
                try {
                    log.accept(
                        "Pin bar animation target: " + selected + ", minimize=" + minimize,
                        null
                    )
                    dispatch.invoke(controller, handler, message)
                } catch (error: ReflectiveOperationException) {
                    report(error)
                } catch (error: RuntimeException) {
                    report(error)
                } finally {
                    message.recycle()
                    if (previous == null) target.remove() else target.set(previous)
                }
            })
            null
        }, task, kotlin.Boolean::class.javaPrimitiveType!!)
        deoptimize.accept(dispatch)
        // This caller can inline the small private message-producing method.
        deoptimize.accept(
            pin.getDeclaredMethod(
                "updateWindowModeShowStateInner", task,
                transaction, kotlin.Boolean::class.javaPrimitiveType
            )
        )
    }

    private fun enabled(): kotlin.Boolean {
        return preferences.getBoolean(ModuleSettings.SMALL_WINDOW_LIMIT_ENABLED, false)
    }


    @Throws(ReflectiveOperationException::class)
    private fun restoreExpanded(area: Any?) {
        for (i in (count!!.invoke(area) as Number).toInt() - 1 downTo 0) {
            val task = asTask!!.invoke(child!!.invoke(area, i))
            if (task != null && true == visible!!.invoke(task)
                && expandedMode((mode!!.invoke(task) as Number).toInt())
                && (true != deferBack!!.invoke(null, task))
            ) {
                position!!.invoke(area, Int.Companion.MAX_VALUE, task, false)
                break
            }
        }
    }

    @Throws(ReflectiveOperationException::class)
    private fun pins(area: Any?): MutableList<Pin> {
        val pins: MutableList<Pin> = ArrayList<Pin>()
        if (area == null) return pins
        val limit = max(1, ModuleSettings.SMALL_WINDOW_LIMIT_MAX)
        var i = (count!!.invoke(area) as Number).toInt() - 1
        while (i >= 0 && pins.size < limit) {
            val task = asTask!!.invoke(child!!.invoke(area, i))
            if (task == null || true != visible!!.invoke(task)) {
                i--
                continue
            }
            val info = windowInfo!!.invoke(null, task)
            if (!pinInfo!!.isInstance(info) || true == hidden!!.invoke(info)
                || (subtype!!.invoke(null, task) as Number).toInt() != 0
            ) {
                i--
                continue
            }
            val rect = Rect(bounds!!.invoke(info) as Rect?)
            if (!rect.isEmpty()) pins.add(Pin(task, rect))
            i--
        }
        return pins
    }

    @Throws(ReflectiveOperationException::class)
    private fun updateRegion(consumer: Any?, transaction: Any?, area: Any?) {
        val pins = pins(area)
        if (pins.isEmpty()) return
        val region = Region()
        for (pin in pins) region.op(pin.bounds!!, Region.Op.UNION)
        for (i in (count!!.invoke(area) as Number).toInt() - 1 downTo 0) {
            val task = asTask!!.invoke(child!!.invoke(area, i))
            if (task == null || (true != visible!!.invoke(task)) || !expandedMode(
                    (mode!!.invoke(
                        task
                    ) as Number).toInt()
                )
            ) continue
            val info = windowInfo!!.invoke(null, task)
            if (floatInfoClass!!.isInstance(info) && true != hidden!!.invoke(info)) region.op(
                (bounds!!.invoke(info) as android.graphics.Rect?)!!,
                Region.Op.DIFFERENCE
            )
        }
        // The dragged pin is above expanded windows until UP/CANCEL, including overlap.
        for (pin in pins) if (isActive(pin.task)) region.op(pin.bounds!!, Region.Op.UNION)
        val frame = region.getBounds()
        // InputWindowHandle regions are local to the input surface, not display coordinates.
        region.translate(-frame.left, -frame.top)
        val input = handle!!.get(consumer)
        clearCrop!!.invoke(input, *arrayOf<Any?>(null))
        replaceCrop!!.setBoolean(input, false)
        (touchRegion!!.get(input) as Region).set(region)
        layout!!.invoke(consumer, transaction, frame)
        reparent!!.invoke(consumer, transaction, area)
        show!!.invoke(consumer, transaction, Int.Companion.MAX_VALUE - 1)
    }

    @JvmRecord
    internal data class Pin(val task: Any?, val bounds: Rect?)

    private fun report(error: Throwable?) {
        if (!reported) {
            reported = true
            log.accept("Cannot route retained Flyme pin-window input", error)
        }
    }

    companion object {
        private const val WM = "com.android.server.wm."
        fun hit(ordered: MutableList<Pin>, x: Float, y: Float): Any? {
            for (pin in ordered) if (pin.bounds!!.contains(
                    floor(x.toDouble()).toInt(),
                    floor(y.toDouble()).toInt()
                )
            ) return pin.task
            return null
        }

        private fun accessible(method: Method): Method {
            method.setAccessible(true)
            return method
        }

        @Throws(NoSuchFieldException::class)
        private fun field(type: Class<*>, name: String): Field {
            val field = type.getDeclaredField(name)
            field.setAccessible(true)
            return field
        }
    }
}
