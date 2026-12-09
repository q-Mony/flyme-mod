package dev.rikumi.flymemod

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.SystemClock
import android.util.FloatProperty
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import dev.rikumi.flymemod.SignalHooks.Installer
import dev.rikumi.flymemod.StackedRecentsGeometry.Projection
import dev.rikumi.flymemod.StackedRecentsGeometry.alpha
import dev.rikumi.flymemod.StackedRecentsGeometry.blurDp
import dev.rikumi.flymemod.StackedRecentsGeometry.dismissFocus
import dev.rikumi.flymemod.StackedRecentsGeometry.entryScale
import dev.rikumi.flymemod.StackedRecentsGeometry.leftEdgeVisibility
import dev.rikumi.flymemod.StackedRecentsGeometry.offset
import dev.rikumi.flymemod.StackedRecentsGeometry.scale
import dev.rikumi.flymemod.StackedRecentsGeometry.titleVisibility
import dev.rikumi.flymemod.StackedRecentsGeometry.translationForCenter
import dev.rikumi.flymemod.StackedRecentsTiming.entryCenterXProgress
import dev.rikumi.flymemod.StackedRecentsTiming.entryCenterYAndSizeProgress
import dev.rikumi.flymemod.StackedRecentsTiming.entryDuration
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import java.lang.ref.WeakReference
import java.lang.reflect.Array
import java.lang.reflect.Field
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.WeakHashMap
import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import kotlin.Any
import kotlin.Boolean
import kotlin.Enum
import kotlin.FloatArray
import kotlin.Int
import kotlin.IntArray
import kotlin.Long
import kotlin.Number
import kotlin.RuntimeException
import kotlin.String
import kotlin.Throwable
import kotlin.Throws
import kotlin.UnsupportedOperationException
import kotlin.arrayOf
import kotlin.arrayOfNulls
import kotlin.collections.ArrayList
import kotlin.collections.MutableList
import kotlin.collections.MutableMap
import kotlin.collections.containsKey
import kotlin.collections.get
import kotlin.collections.minus
import kotlin.collections.plus
import kotlin.collections.toTypedArray
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.plus
import kotlin.sequences.minus
import kotlin.sequences.plus
import kotlin.text.compareTo
import kotlin.text.contains
import kotlin.text.startsWith
import kotlin.times

internal class StackedRecentsHooks(
    loader: ClassLoader,
    private val settings: Consumer<Context>,
    private val enabled: BooleanSupplier,
    private val log: BiConsumer<String, Throwable?>
) {
    private val recentsType: Class<*>
    private val taskType: Class<*>
    private val alphaType: Class<*>
    private val remoteHandlesType: Class<*>
    private val groupedTaskType: Class<*>
    private val overview: Field
    private val grid: Field
    private val fullscreen: Field
    private val endTarget: Field
    private val alphaTarget: Field
    private val taskModalness: Field
    private val gestureActive: Method
    private val runningIndex: Method
    private val nextPage: Method
    private val taskCount: Method
    private val scrollForPage: Method
    private val loadVisible: Method
    private val orientationHandler: Method
    private val primaryAxis: Method
    private val overScroll: Method
    private val snapImmediately: Method
    private val showIcons: Method
    private val showTaskIcon: Method
    private val dispatchScroll: Method
    private val states: MutableMap<Any?, State> = WeakHashMap<Any?, State>()
    private val cards: MutableMap<Any?, Card?> = WeakHashMap<Any?, Card?>()
    private val surfaces: MutableMap<Any?, SurfaceState?> = WeakHashMap<Any?, SurfaceState?>()
    private val submittingSimulator = ThreadLocal<Any?>()
    private val nativeTranslationX: FloatProperty<View> = nativeTranslationProperty(true)
    private val nativeTranslationY: FloatProperty<View> = nativeTranslationProperty(false)
    private val taskSimulator: Method
    private val thumbnailBounds: Method
    private val surfaceMatrix: Field
    private val surfaceCrop: Field
    private val activityTitle: Field
    private val pressAnimator: Field
    private val pressUpRunnable: Field
    private val pendingAnimations: Field
    private val updateDragging: Method
    private val resetPageOffsetX: Method
    private val resetPageOffsetY: Method
    private val gestureTaskInfo: Method
    private val taskActivityType: Method
    private val showStatusBar: Method
    private val launcherStateType: Class<*>
    private val overviewState: Any?
    private val surfacePropertiesType: Class<*>
    private val transformParamsType: Class<*>
    private val remoteAnimationTargetType: Class<*>
    private val builderProxyType: Class<*>
    private val pendingType: Class<*>
    private val pageScrollLogic: Class<*>
    private val pageScrolls: Method
    private val addPendingAnimator: Method
    private val addPendingEnd: Method

    @Volatile
    private var glassScrimActive = false

    init {
        launcherStateType = loader.loadClass("com.android.launcher3.LauncherState")
        overviewState = launcherStateType.getField("OVERVIEW").get(null)
        val mzLauncher = loader.loadClass("com.meizu.flyme.launcher.MzLauncher")
        showStatusBar =
            mzLauncher.getMethod("showSystemStatusBar", Boolean::class.javaPrimitiveType)
        mzLauncher.getDeclaredMethod("onStateSetStart", launcherStateType)
        recentsType = loader.loadClass(RECENTS)
        val recents = recentsType
        taskType = loader.loadClass(TASK)
        thumbnailBounds = taskType.getMethod(
            "getThumbnailBounds",
            Rect::class.java,
            Boolean::class.javaPrimitiveType
        )
        activityTitle = field(taskType, "mActivityTitle")
        pressAnimator = field(taskType, "mTaskThumbScaleAnimator")
        pressUpRunnable = field(taskType, "mScaleUpRunnable")
        taskType.getDeclaredMethod("scaleDown")
        taskType.getDeclaredMethod("scaleUp", Boolean::class.javaPrimitiveType)
        updateDragging = recents.getMethod("updateDraggingView", taskType)
        resetPageOffsetX =
            taskType.getDeclaredMethod("setTaskOffsetTranslationX", Float::class.javaPrimitiveType)
        resetPageOffsetY =
            taskType.getDeclaredMethod("setTaskOffsetTranslationY", Float::class.javaPrimitiveType)
        resetPageOffsetX.setAccessible(true)
        resetPageOffsetY.setAccessible(true)
        recents.getDeclaredMethod("updatePageOffsets")
        recents.getDeclaredMethod("updatePageOffsetsForFlyme")
        pendingAnimations =
            field(loader.loadClass("com.android.launcher3.anim.AnimatedPropertySetter"), "mAnim")
        pendingType = loader.loadClass("com.android.launcher3.anim.PendingAnimation")
        pageScrollLogic =
            loader.loadClass("com.android.launcher3.PagedView\$ComputePageScrollsLogic")
        pageScrolls = loader.loadClass("com.android.launcher3.PagedView")
            .getDeclaredMethod(
                "getPageScrolls",
                IntArray::class.java,
                Boolean::class.javaPrimitiveType,
                pageScrollLogic
            )
        pageScrolls.setAccessible(true)
        addPendingAnimator = pendingType.getMethod("add", Animator::class.java)
        addPendingEnd = pendingType.getMethod("addEndListener", Consumer::class.java)
        recents.getDeclaredMethod(
            "createTaskDismissAnimation",
            pendingType,
            taskType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Long::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType
        )
        recents.getDeclaredMethod(
            "createTaskSpringAnimation",
            taskType,
            Long::class.javaPrimitiveType,
            Float::class.javaPrimitiveType
        )
        groupedTaskType = loader.loadClass("com.android.wm.shell.shared.GroupedTaskInfo")
        gestureTaskInfo = groupedTaskType.getMethod("getTaskInfo1")
        taskActivityType = gestureTaskInfo.getReturnType().getMethod("getActivityType")
        dispatchScroll = recents.getDeclaredMethod("dispatchScrollChanged")
        dispatchScroll.setAccessible(true)
        showIcons = recents.getMethod("setTaskIconVisible", Boolean::class.javaPrimitiveType)
        showTaskIcon =
            taskType.getMethod("setIconVisibleForGesture", Boolean::class.javaPrimitiveType)
        val handle = loader.loadClass("com.android.quickstep.RemoteTargetGluer\$RemoteTargetHandle")
        remoteHandlesType = Array.newInstance(handle, 0).javaClass
        taskSimulator = handle.getMethod("getTaskViewSimulator")
        val simulator = loader.loadClass("com.android.quickstep.util.TaskViewSimulator")
        surfaceMatrix = field(simulator, "mMatrix")
        surfaceCrop = field(simulator, "mTmpCropRect")
        surfacePropertiesType =
            loader.loadClass("com.android.quickstep.util.SurfaceTransaction\$SurfaceProperties")
        surfacePropertiesType.getDeclaredMethod("setMatrix", Matrix::class.java)
        loader.loadClass("com.android.quickstep.util.SurfaceTransaction\$RecordingSurfaceProperties")
            .getDeclaredMethod("setMatrix", Matrix::class.java)
        remoteAnimationTargetType = loader.loadClass("android.view.RemoteAnimationTarget")
        transformParamsType = loader.loadClass("com.android.quickstep.util.TransformParams")
        builderProxyType =
            loader.loadClass("com.android.quickstep.util.TransformParams\$BuilderProxy")
        simulator.getDeclaredMethod(
            "onBuildTargetParams",
            surfacePropertiesType,
            remoteAnimationTargetType,
            transformParamsType
        )
        alphaType = loader.loadClass("com.android.launcher3.util.MultiValueAlpha")
        overview = field(recents, "mOverviewStateEnabled")
        grid = field(recents, "mOverviewGridEnabled")
        taskModalness = field(recents, "mTaskModalness")
        fullscreen = field(recents, "mFullscreenProgress")
        endTarget = field(recents, "mCurrentGestureEndTarget")
        alphaTarget = field(loader.loadClass(FACTORY), "mTarget")
        gestureActive = recents.getMethod("isGestureActive")
        runningIndex = recents.getMethod("getRunningTaskIndex")
        nextPage = recents.getMethod("getNextPage")
        taskCount = recents.getMethod("getTaskViewCount")
        scrollForPage = recents.getMethod("getScrollForPage", Int::class.javaPrimitiveType)
        snapImmediately = recents.getMethod("snapToPageImmediately", Int::class.javaPrimitiveType)
        loadVisible = recents.getMethod("loadVisibleTaskData", Int::class.javaPrimitiveType)
        orientationHandler = loader.loadClass("com.android.launcher3.PagedView")
            .getDeclaredMethod("getPagedOrientationHandler")
        orientationHandler.setAccessible(true)
        overScroll = recents.getDeclaredMethod("getUndampedOverScrollShift")
        overScroll.setAccessible(true)
        primaryAxis = loader.loadClass("com.android.launcher3.touch.PagedOrientationHandler")
            .getMethod(
                "getPrimaryValue",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
        // Validate the actual private property writers rather than intercepting View globally.
        taskType.getDeclaredMethod("applyScale")
        taskType.getDeclaredMethod("applyTranslationX")
        taskType.getDeclaredMethod("applyTranslationY")
        recents.getDeclaredMethod("dispatchDraw", Canvas::class.java)
        recents.getDeclaredMethod(
            "onPrepareGestureEndAnimation",
            AnimatorSet::class.java,
            endTarget.getType(),
            remoteHandlesType
        )
        recents.getDeclaredMethod(
            "lambda\$loadVisibleTaskData$16",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            MutableList::class.java,
            Int::class.javaPrimitiveType,
            Int::class.java,
            taskType
        )
    }

    fun install(installer: Installer) {
        installer.hook(
            RECENTS,
            "createTaskDismissAnimation",
            Hooker { chain: XposedInterface.Chain? ->
                // Native construction cancels any earlier pending animation first.
                val result = chain!!.proceed()
                val view = chain.getThisObject() as ViewGroup
                val state = states.get(view)
                val dismissed = chain.getArg(1) as View?
                if (state != null && active(view) && state.entryFinished && dismissed != null
                    && !(chain.getArg(5) as Boolean)
                    && !(chain.getArg(6) as Boolean)
                    && (taskCount.invoke(view) as Int) > 1
                ) prepareDismiss(view, state, dismissed, chain.getArg(0))
                result
            },
            pendingType,
            taskType,
            Boolean::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!,
            Long::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!
        )
        installer.hook(
            "com.meizu.flyme.launcher.MzLauncher",
            "onStateSetStart",
            Hooker { chain: XposedInterface.Chain? ->
                if (enabled.getAsBoolean() && chain!!.getArg(0) === overviewState) {
                    showStatusBar.invoke(chain.getThisObject(), false)
                }
                chain!!.proceed()
            },
            launcherStateType
        )
        installer.hook(
            RECENTS,
            "createTaskSpringAnimation",
            Hooker { chain: XposedInterface.Chain? ->
                val result = chain!!.proceed()
                val parent = chain.getThisObject() as View?
                if (result != null && states.containsKey(parent) && active(parent)) {
                    rewriteSpringTranslations(
                        pendingAnimations.get(result) as Animator?, chain.getArg(0) as View?,
                        primaryAxis.invoke(orientationHandler.invoke(parent), 1, 0) as Int? == 1
                    )
                }
                result
            },
            taskType,
            Long::class.javaPrimitiveType!!,
            Float::class.javaPrimitiveType!!
        )
        for (method in arrayOf<String>("scaleDown", "scaleUp")) {
            installer.hook(
                TASK,
                method,
                Hooker { chain: XposedInterface.Chain? ->
                    val task = chain!!.getThisObject() as View
                    val parent = task.getParent() as? ViewGroup
                        ?: return@Hooker chain.proceed()
                    if (!states.containsKey(parent) || !active(parent)) {
                        return@Hooker chain.proceed()
                    }
                    task.removeCallbacks(pressUpRunnable.get(task) as Runnable?)
                    val animator = pressAnimator.get(task) as Animator?
                    if (animator != null) animator.cancel()
                    pressAnimator.set(task, null)
                    if (method == "scaleDown") updateDragging.invoke(parent, task)
                    null
                },
                *if (method == "scaleUp")
                    arrayOf<Class<*>>(Boolean::class.javaPrimitiveType!!)
                else
                    emptyArray<Class<*>>()
            )
        }
        installer.hook(RECENTS, "setOverviewStateEnabled", Hooker { chain: XposedInterface.Chain? ->
            val view = chain!!.getThisObject() as View
            settings.accept(view.getContext())
            val entering = chain.getArg(0) as Boolean
            if (!entering) {
                glassScrimActive = false
                restore(view, true)
            } else {
                glassScrimActive = enabled.getAsBoolean()
            }
            val result = chain.proceed()
            if (entering && enabled.getAsBoolean()) loadVisible.invoke(view, 1)
            result
        }, Boolean::class.javaPrimitiveType!!)
        installer.hook(RECENTS, "onGestureAnimationStart", Hooker { chain: XposedInterface.Chain? ->
            val result = chain!!.proceed()
            val view = chain.getThisObject() as View
            settings.accept(view.getContext())
            if (enabled.getAsBoolean()) {
                glassScrimActive = true
                val group = chain.getArg(0)
                val task = if (group == null) null else gestureTaskInfo.invoke(group)
                val state = state(view)
                state.fromHome = task != null && taskActivityType.invoke(task) as Int? == 2
                loadVisible.invoke(view, 1)
            }
            result
        }, groupedTaskType)
        installer.hook(SCRIM, "setBackgroundColor", Hooker { chain: XposedInterface.Chain? ->
            val color = chain!!.getArg(0) as Int
            if (glassScrimActive && enabled.getAsBoolean()) return@Hooker chain.proceed(
                arrayOf<Any>(
                    glassScrimColor(color)
                )
            )
            chain.proceed()
        }, Int::class.javaPrimitiveType!!)
        installer.hook(
            RECENTS,
            "startIconFadeInOnGestureComplete",
            Hooker { chain: XposedInterface.Chain? ->
                val view = chain!!.getThisObject() as ViewGroup
                val state = states.get(view)
                if (enabled.getAsBoolean() && state != null && state.entryStarted) {
                    revealIcons(view)
                    return@Hooker null
                }
                chain.proceed()
            })
        installer.hook(
            RECENTS,
            "onPrepareGestureEndAnimation",
            Hooker { chain: XposedInterface.Chain? ->
                val view = chain!!.getThisObject() as View
                settings.accept(view.getContext())
                val target = chain.getArg(1)
                if (enabled.getAsBoolean() && target is Enum<*>
                    && "RECENTS" == target.name && !state(view).fromHome && !state(view).entryStarted
                ) {
                    captureEntry(view as ViewGroup)
                }
                val result = chain.proceed()
                if (enabled.getAsBoolean() && target is Enum<*>
                    && "RECENTS" == target.name && !state(view).fromHome && !state(view).entryStarted
                ) {
                    val handles = chain.getArg(2)
                    if (handles != null) for (i in 0..<Array.getLength(handles)) {
                        val handle = Array.get(handles, i)
                        surfaces.put(taskSimulator.invoke(handle), SurfaceState(view))
                    }
                    beginEntry(view, chain.getArg(0) as AnimatorSet?)
                }
                result
            },
            AnimatorSet::class.java,
            endTarget.getType(),
            remoteHandlesType
        )
        installer.hook(RECENTS, "onGestureAnimationEnd", Hooker { chain: XposedInterface.Chain? ->
            val view = chain!!.getThisObject() as View
            val target = endTarget.get(view)
            val entering = target is Enum<*> && "RECENTS" == target.name
            val result = chain.proceed()
            if (!entering) glassScrimActive = false
            if (entering && states.containsKey(view)) state(view).nativeEntryEnded = true
            if (entering && enabled.getAsBoolean() && !state(view).fromHome && !state(view).entryStarted) {
                beginEntry(view, null)
            }
            if (entering && enabled.getAsBoolean() && state(view).entryStarted) render((view as ViewGroup?)!!)
            result
        })
        installer.hook(
            RECENTS,
            "onLayout",
            Hooker { chain: XposedInterface.Chain? ->
                val result = chain!!.proceed()
                val state = states.get(chain.getThisObject())
                if (state != null && !state.dirty) {
                    state.dirty = layoutChanged((chain.getThisObject() as ViewGroup?)!!, state)
                }
                result
            },
            Boolean::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!
        )
        installer.hook(RECENTS, "dispatchDraw", Hooker { chain: XposedInterface.Chain? ->
            val view = chain!!.getThisObject() as ViewGroup
            settings.accept(view.getContext())
            try {
                if (active(view)) {
                    // Advance native edge physics once, before mapping its displacement.
                    state(view).overScroll = (overScroll.invoke(view) as Number).toFloat()
                    render(view)
                } else restore(view, false)
            } catch (error: ReflectiveOperationException) {
                restore(view, true)
                log.accept("Cannot render Flyme stacked recents", error)
            } catch (error: RuntimeException) {
                restore(view, true)
                log.accept("Cannot render Flyme stacked recents", error)
            }
            val state = states.get(view)
            if (state == null || !active(view)) return@Hooker chain.proceed()
            state.drawing = true
            try {
                return@Hooker chain.proceed()
            } finally {
                state.drawing = false
            }
        }, Canvas::class.java)
        installer.hook(RECENTS, "dispatchScrollChanged", Hooker { chain: XposedInterface.Chain? ->
            val state = states.get(chain!!.getThisObject())
            if (state != null && state.batchingEntryScroll && enabled.getAsBoolean()) return@Hooker null
            chain.proceed()
        })
        installer.hook(
            RECENTS,
            "getUndampedOverScrollShift",
            Hooker { chain: XposedInterface.Chain? ->
                val state = states.get(chain!!.getThisObject())
                if (state != null && state.drawing) 0f else chain.proceed()
            })
        installer.hook(
            "android.view.ViewGroup",
            "drawChild",
            Hooker { chain: XposedInterface.Chain? ->
                val parent = chain!!.getThisObject() as ViewGroup?
                if (!recentsType.isInstance(parent)) return@Hooker chain.proceed()
                val canvas = chain.getArg(0) as Canvas
                val child = chain.getArg(1) as View
                val card = cards.get(child)
                if (card == null) return@Hooker chain.proceed()
                val state = states.get(parent)
                // dispatchDraw has already checked the owner for this draw pass.
                if (state == null || (!state.drawing && !active(parent))) return@Hooker chain.proceed()
                if (card.hidden) return@Hooker false
                if (card.effect == null || !canvas.isHardwareAccelerated()) return@Hooker chain.proceed()

                if (card.blurNode == null) card.blurNode = RenderNode("Flyme stack task blur")
                card.bounds.set(0f, 0f, child.getWidth().toFloat(), child.getHeight().toFloat())
                child.getMatrix().mapRect(card.bounds)
                card.bounds.offset(child.getLeft().toFloat(), child.getTop().toFloat())
                val padding = ceil(
                    (card.blur * .5f * parent!!.getResources()
                        .getDisplayMetrics().density * 3f).toDouble()
                ).toInt() + 2
                val left = floor(card.bounds.left.toDouble()).toInt() - padding
                val top = floor(card.bounds.top.toDouble()).toInt() - padding
                val right = ceil(card.bounds.right.toDouble()).toInt() + padding
                val bottom = ceil(card.bounds.bottom.toDouble()).toInt() + padding
                card.blurNode!!.setPosition(left, top, right, bottom)
                card.blurNode!!.setClipToBounds(false)
                card.blurNode!!.setTranslationZ(child.getTranslationZ())
                if (card.appliedEffect != card.effect) {
                    card.blurNode!!.setRenderEffect(card.effect)
                    card.appliedEffect = card.effect
                }
                val recording = card.blurNode!!.beginRecording(right - left, bottom - top)
                var result: Any?
                try {
                    recording.translate(-left.toFloat(), -top.toFloat())
                    result = chain.proceed(arrayOf<Any?>(recording, child, chain.getArg(2)))
                } finally {
                    card.blurNode!!.endRecording()
                }
                canvas.drawRenderNode(card.blurNode!!)
                result
            },
            Canvas::class.java,
            View::class.java,
            Long::class.javaPrimitiveType!!
        )
        installer.hook(
            "com.android.quickstep.util.TransformParams",
            "createSurfaceParams",
            Hooker { chain: XposedInterface.Chain? ->
                val simulator = chain!!.getArg(0)
                val previous = submittingSimulator.get()
                if (surfaces.containsKey(simulator)) submittingSimulator.set(simulator)
                try {
                    return@Hooker chain.proceed()
                } finally {
                    if (previous == null) submittingSimulator.remove()
                    else submittingSimulator.set(previous)
                }
            },
            builderProxyType
        )
        for (properties in arrayOf<String>("SurfaceProperties", "RecordingSurfaceProperties")) {
            val deferred = properties == "RecordingSurfaceProperties"
            installer.hook(
                "com.android.quickstep.util.SurfaceTransaction$" + properties,
                "setMatrix",
                Hooker { chain: XposedInterface.Chain? ->
                    val simulator = submittingSimulator.get()
                    val surface = surfaces.get(simulator)
                    val parent = if (surface == null) null else surface.owner.get() as ViewGroup?
                    val incoming = chain!!.getArg(0) as Matrix

                    if (parent == null || !active(parent) || incoming !== surfaceMatrix.get(
                            simulator
                        )
                    ) return@Hooker chain.proceed()
                    if (surface!!.builderCorrecting) {
                        if (!deferred) return@Hooker chain.proceed()

                        surface.submissions++
                        return@Hooker chain.proceed(arrayOf<Any>(Matrix(incoming)))
                    }
                    val index = runningIndex.invoke(parent) as Int
                    val task: View =
                        (if (index >= 0 && index < parent.getChildCount()) parent.getChildAt(index) else null)!!
                    val card = cards.get(task)
                    if (card == null || card.hidden) return@Hooker chain.proceed()
                    synchronizeTransitionPose(parent, task, card)
                    incoming.getValues(surface.submitValues)
                    surface.submitMatrix.setValues(surface.submitValues)
                    surface.submitBounds.set((surfaceCrop.get(simulator) as android.graphics.Rect?)!!)
                    surface.submitMatrix.mapRect(surface.submitBounds)
                    thumbnailBounds.invoke(task, surface.submitTarget, true)
                    if (surface.submitTarget.isEmpty() || surface.submitBounds.width() <= 0f || surface.submitBounds.height() <= 0f) return@Hooker chain.proceed()
                    surface.submitMatrix.postScale(
                        surface.submitTarget.width() / surface.submitBounds.width(),
                        surface.submitTarget.height() / surface.submitBounds.height(),
                        surface.submitBounds.left,
                        surface.submitBounds.top
                    )
                    surface.submitMatrix.postTranslate(
                        surface.submitTarget.left - surface.submitBounds.left,
                        surface.submitTarget.top - surface.submitBounds.top
                    )
                    surface.submissions++
                    chain.proceed(arrayOf<Any>(if (deferred) Matrix(surface.submitMatrix) else surface.submitMatrix))
                },
                Matrix::class.java
            )
        }
        installer.hook(
            "com.android.quickstep.util.TaskViewSimulator",
            "onBuildTargetParams",
            Hooker { chain: XposedInterface.Chain? ->
                val surface = surfaces.get(chain!!.getThisObject())
                val view = if (surface == null) null else surface.owner.get() as ViewGroup?
                if (view == null || !active(view)) return@Hooker chain.proceed()
                val index = runningIndex.invoke(view) as Int
                val task: View =
                    (if (index >= 0 && index < view.getChildCount()) view.getChildAt(index) else null)!!
                val card = cards.get(task)
                if (card == null || card.hidden) return@Hooker chain.proceed()
                synchronizeTransitionPose(view, task, card)
                surface!!.frames++
                val matrix = surfaceMatrix.get(chain.getThisObject()) as Matrix?
                matrix!!.getValues(surface.savedMatrix)
                surface.bounds.set((surfaceCrop.get(chain.getThisObject()) as android.graphics.Rect?)!!)
                matrix.mapRect(surface.bounds)

                thumbnailBounds.invoke(task, surface.targetBounds, true)
                if (!surface.targetBounds.isEmpty() && surface.bounds.width() > 0f && surface.bounds.height() > 0f) {
                    matrix.postScale(
                        surface.targetBounds.width() / surface.bounds.width(),
                        surface.targetBounds.height() / surface.bounds.height(),
                        surface.bounds.left, surface.bounds.top
                    )
                    matrix.postTranslate(
                        surface.targetBounds.left - surface.bounds.left,
                        surface.targetBounds.top - surface.bounds.top
                    )
                }
                val state = states.get(view)
                if (state != null && state.entryProgress >= .95f) {
                    val stage =
                        if (!state.entryFinished) 1 else if (state.handoffProgress < 1f) 2 else 4
                    if ((surface.loggedStages and stage) == 0) {
                        surface.loggedStages = surface.loggedStages or stage
                        surface.correctedBounds.set((surfaceCrop.get(chain.getThisObject()) as android.graphics.Rect?)!!)
                        matrix.mapRect(surface.correctedBounds)
                        log.accept(
                            ("StackedRecents surface stage=" + stage + " frames=" + surface.frames
                                    + " submissions=" + surface.submissions + " progress=" + state.entryProgress
                                    + " nativeSize=" + surface.bounds.width() + "x" + surface.bounds.height()
                                    + " targetSize=" + surface.targetBounds.width() + "x" + surface.targetBounds.height()
                                    + " correctedSize=" + surface.correctedBounds.width() + "x" + surface.correctedBounds.height()
                                    + " taskScale=" + task.getScaleX() + "," + task.getScaleY()
                                    + " parentScale=" + view.getScaleX() + "," + view.getScaleY()),
                            null
                        )
                    }
                }
                val previousCorrection = surface.builderCorrecting
                surface.builderCorrecting = true
                try {
                    return@Hooker chain.proceed()
                } finally {
                    surface.builderCorrecting = previousCorrection
                    matrix.setValues(surface.savedMatrix)
                }
            },
            surfacePropertiesType,
            remoteAnimationTargetType,
            transformParamsType
        )
        installer.hook(RECENTS, "isTaskViewVisible", Hooker { chain: XposedInterface.Chain? ->
            val view = chain!!.getThisObject() as ViewGroup
            if (!active(view) || !states.containsKey(view) || states.get(view)!!.step <= 0) return@Hooker chain.proceed()
            visible(view, (chain.getArg(0) as android.view.View?)!!, 0f)
        }, taskType)
        installer.hook(
            RECENTS,
            "lambda\$loadVisibleTaskData$16",
            Hooker { chain: XposedInterface.Chain? ->
                val view = chain!!.getThisObject() as ViewGroup
                if (!active(view) || !states.containsKey(view) || states.get(view)!!.step <= 0) return@Hooker chain.proceed()

                val index = chain.getArg(6) as Int
                val visible = visible(view, (chain.getArg(7) as android.view.View?)!!, 0f)
                val args = chain.getArgs().toTypedArray()
                args[2] = if (visible) index else index + 1
                args[3] = if (visible) index else index - 1
                chain.proceed(args)
            },
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            MutableList::class.java,
            Int::class.javaPrimitiveType!!,
            Int::class.java,
            taskType
        )
        for (method in arrayOf<String>("reset", "onDetachedFromWindow")) {
            installer.hook(RECENTS, method, Hooker { chain: XposedInterface.Chain? ->
                restore(chain!!.getThisObject() as View?, true)
                chain.proceed()
            })
        }
        for (setter in arrayOf<String>("setScaleX", "setScaleY")) {
            val horizontal = setter == "setScaleX"
            installer.hook("android.view.View", setter, Hooker { chain: XposedInterface.Chain? ->
                val view = chain!!.getThisObject() as View?
                if (!taskType.isInstance(view) || !enabled.getAsBoolean()) return@Hooker chain.proceed()
                val card = cards.get(view)
                if (card != null && card.writingScale) return@Hooker chain.proceed()
                val state = states.get(view!!.getParent())
                val pose = if (state == null) null else state.entryPoses.get(view)
                val handoff =
                    state != null && card != null && state.handoffProgress < 1f && state.handoffPoses.containsKey(
                        view
                    )
                val entering = pose != null && state!!.entryStarted && !state.entryFinished
                val parent = view.getParent() as? View
                if (!handoff && !entering && (card == null || parent == null || !active(parent))) {
                    return@Hooker chain.proceed()
                }
                val nativeScale = chain.getArg(0) as Float
                val desired =
                    if (handoff) (if (horizontal) card.renderScaleX else card.renderScaleY) else if (!entering)
                        nativeScale * (if (horizontal) card!!.factorX else card!!.factorY)
                    else
                        if (horizontal)
                            pose.scaleX + (pose.targetScaleX - pose.scaleX) * state.entrySizeProgress
                        else
                            pose.scaleY + (pose.targetScaleY - pose.scaleY) * state.entrySizeProgress
                if (pose != null) {
                    if (horizontal) pose.nativeScaleX = nativeScale
                    else pose.nativeScaleY = nativeScale
                }
                if (card != null) {
                    card.scaleRevision++
                    if (horizontal) {
                        card.scaleX = nativeScale
                        card.factorX = if (nativeScale == 0f) 1f else desired / nativeScale
                    } else {
                        card.scaleY = nativeScale
                        card.factorY = if (nativeScale == 0f) 1f else desired / nativeScale
                    }
                }
                chain.proceed(arrayOf<Any>(desired))
            }, Float::class.javaPrimitiveType!!)
        }
        installer.hook(
            "android.view.View",
            "setTranslationZ",
            Hooker { chain: XposedInterface.Chain? ->
                val task = chain!!.getThisObject() as View?
                if (!taskType.isInstance(task)) return@Hooker chain.proceed()
                val card = cards.get(task)
                val parent = task?.getParent() as? View
                if (card == null || card.writingZ || !enabled.getAsBoolean()
                    || parent == null || !active(parent)
                ) return@Hooker chain.proceed()
                chain.proceed(arrayOf<Any>(card.projectedZ))
            },
            Float::class.javaPrimitiveType!!
        )
        for (setter in arrayOf<String>("setTranslationX", "setTranslationY")) {
            val horizontal = setter == "setTranslationX"
            installer.hook("android.view.View", setter, Hooker { chain: XposedInterface.Chain? ->
                val task = chain!!.getThisObject() as View?
                if (!taskType.isInstance(task)) return@Hooker chain.proceed()
                val card = cards.get(task)
                val parent = task?.getParent() as? View
                if (card == null || card.writingTranslation || !enabled.getAsBoolean()
                    || parent == null || !active(parent)
                ) return@Hooker chain.proceed()
                val value = chain.getArg(0) as Float
                val state = states.get(parent)
                val controlled: Boolean = controlsTranslation(state, task)
                if (horizontal) {
                    if (controlled) card.offsetX += card.translationX - value
                    card.translationX = value
                } else {
                    if (controlled) card.offsetY += card.translationY - value
                    card.translationY = value
                }
                card.translationRevision++
                chain.proceed(arrayOf<Any>(value + (if (horizontal) card.offsetX else card.offsetY)))
            }, Float::class.javaPrimitiveType!!)
        }
        for (method in arrayOf<String>("applyScale", "applyTranslationX", "applyTranslationY")) {
            val scale = method == "applyScale"
            val horizontal = method == "applyTranslationX"
            installer.hook(TASK, method, Hooker { chain: XposedInterface.Chain? ->
                val before = cards.get(chain!!.getThisObject())
                val revision = if (before == null) -1 else before.translationRevision
                val scaleRevision = if (before == null) -1 else before.scaleRevision
                val result = chain.proceed()
                val view = chain.getThisObject() as View
                val card = cards.get(view)
                if (card != null) {
                    if (scale) {
                        if (card.scaleRevision != scaleRevision) return@Hooker result
                        val state = states.get(view.getParent())
                        val pose = if (state == null) null else state.entryPoses.get(view)
                        if (pose != null && !state!!.entryFinished) {
                            card.scaleX = pose.nativeScaleX
                            card.scaleY = pose.nativeScaleY
                            val desiredX =
                                pose.scaleX + (pose.targetScaleX - pose.scaleX) * state.entrySizeProgress
                            val desiredY =
                                pose.scaleY + (pose.targetScaleY - pose.scaleY) * state.entrySizeProgress
                            card.factorX = if (card.scaleX == 0f) 1f else desiredX / card.scaleX
                            card.factorY = if (card.scaleY == 0f) 1f else desiredY / card.scaleY
                            writeScale(view, card, desiredX, desiredY)
                        } else if (state != null && state.handoffProgress < 1f && state.handoffPoses.containsKey(
                                view
                            )
                        ) {
                            writeScale(view, card, card.renderScaleX, card.renderScaleY)
                        } else {
                            card.scaleX = view.getScaleX()
                            card.scaleY = view.getScaleY()
                            writeScale(
                                view,
                                card,
                                card.scaleX * card.factorX,
                                card.scaleY * card.factorY
                            )
                        }
                    } else {
                        if (card.translationRevision != revision) return@Hooker result
                        val state = states.get(view.getParent())
                        val controlled: Boolean = controlsTranslation(state, view)
                        if (horizontal) {
                            if (controlled) card.offsetX += card.translationX - view.getTranslationX()
                            card.translationX = view.getTranslationX()
                            writeTranslation(view, card, true, card.translationX + card.offsetX)
                        } else {
                            if (controlled) card.offsetY += card.translationY - view.getTranslationY()
                            card.translationY = view.getTranslationY()
                            writeTranslation(view, card, false, card.translationY + card.offsetY)
                        }
                    }
                }
                result
            })
        }
        installer.hook(FACTORY, "apply", Hooker { chain: XposedInterface.Chain? ->
            if (!alphaType.isInstance(chain!!.getThisObject())) return@Hooker chain.proceed()
            val target = alphaTarget.get(chain.getThisObject())
            val card = cards.get(target)
            if (card == null) return@Hooker chain.proceed()
            card.alpha = (chain.getArg(0) as kotlin.Float?)!!
            chain.proceed(arrayOf<Any>(card.alpha * card.opacity))
        }, Float::class.javaPrimitiveType!!)
    }

    @Throws(ReflectiveOperationException::class)
    fun install(installer: Installer, loader: ClassLoader, deoptimizer: Consumer<Method>) {
        install(installer)
        for (type in arrayOf<String>(
            "com.meizu.flyme.launcher.MzLauncher",
            "com.android.launcher3.uioverrides.QuickstepLauncher"
        )) {
            deoptimizer.accept(
                loader.loadClass(type).getDeclaredMethod("onStateSetStart", launcherStateType)
            )
        }

        for (method in taskType.getDeclaredMethods()) {
            val name = method.getName()
            if ((name.startsWith("set") && (name.contains("Scale") || name.contains("Translation")))
                || name == "onGridProgressChanged" || name == "resetViewTransforms"
            ) {
                deoptimizer.accept(method)
            }
        }
        deoptimizer.accept(taskType.getDeclaredMethod("applyScale"))
        deoptimizer.accept(loader.loadClass(RECENTS).getDeclaredMethod("resetTaskVisuals"))
        deoptimizer.accept(loader.loadClass(RECENTS).getDeclaredMethod("updatePageOffsets"))
        deoptimizer.accept(loader.loadClass(RECENTS).getDeclaredMethod("updatePageOffsetsForFlyme"))
        for (method in loader.loadClass(RECENTS).getDeclaredMethods()) {
            if (method.getName() == "createTaskDismissAnimation") deoptimizer.accept(method)
        }
        try {
            val dismiss =
                loader.loadClass("com.android.launcher3.uioverrides.touchcontrollers.TaskViewDismissTouchController")
            deoptimizer.accept(
                dismiss.getDeclaredMethod(
                    "onDragStart",
                    Boolean::class.javaPrimitiveType,
                    Float::class.javaPrimitiveType
                )
            )
            deoptimizer.accept(dismiss.getDeclaredMethod("clearState"))
        } catch (error: ReflectiveOperationException) {
            log.accept("Cannot deoptimize task dismissal Z writers", error)
        }
        deoptimizer.accept(taskType.getDeclaredMethod("onClick"))
        deoptimizer.accept(loader.loadClass(RECENTS).getDeclaredMethod("onPageBeginTransition"))
        deoptimizer.accept(loader.loadClass(RECENTS).getDeclaredMethod("onPageEndTransition"))
        try {
            deoptimizer.accept(
                loader.loadClass(TASK + "\$mSnapshotViewTouchHandler$1")
                    .getDeclaredMethod("onTouch", View::class.java, MotionEvent::class.java)
            )
            deoptimizer.accept(
                loader.loadClass(TASK + "\$mScaleUpRunnable$1").getDeclaredMethod("run")
            )
        } catch (error: ReflectiveOperationException) {
            log.accept("Cannot deoptimize task press-scale callbacks", error)
        }
        for (property in arrayOf<Any>(
            View.SCALE_X,
            View.SCALE_Y,
            View.TRANSLATION_X,
            View.TRANSLATION_Y
        )) {
            for (method in property.javaClass.getDeclaredMethods()) {
                if (method.getName() == "setValue") deoptimizer.accept(method)
            }
        }
        deoptimizer.accept(alphaType.getDeclaredMethod("apply", Float::class.javaPrimitiveType))
        val property = loader.loadClass(FACTORY + "\$MultiProperty")
        deoptimizer.accept(property.getDeclaredMethod("setValue", Float::class.javaPrimitiveType))
        deoptimizer.accept(loadVisible)
        deoptimizer.accept(loader.loadClass(RECENTS).getDeclaredMethod("getScrollOffset"))
        deoptimizer.accept(dispatchScroll)

        val simulator = loader.loadClass("com.android.quickstep.util.TaskViewSimulator")
        for (method in simulator.getDeclaredMethods()) {
            if (method.getName() == "apply" || method.getName() == "onBuildTargetParams") {
                deoptimizer.accept(method)
            }
        }
        deoptimizer.accept(
            transformParamsType.getDeclaredMethod(
                "createSurfaceParams",
                loader.loadClass("com.android.quickstep.util.TransformParams\$BuilderProxy")
            )
        )
        deoptimizer.accept(
            loader.loadClass(RECENTS).getDeclaredMethod("dispatchDraw", Canvas::class.java)
        )
        deoptimizer.accept(
            ViewGroup::class.java.getDeclaredMethod(
                "dispatchDraw",
                Canvas::class.java
            )
        )

        try {
            val visibility = loader.loadClass(RECENTS + "$\$ExternalSyntheticLambda46")
            deoptimizer.accept(
                visibility.getDeclaredMethod(
                    "accept",
                    Any::class.java,
                    Any::class.java
                )
            )
        } catch (error: ReflectiveOperationException) {
            log.accept("Cannot deoptimize recent-thumbnail visibility bridge", error)
        }
    }

    fun canAnimatePageSnap(view: View?): Boolean {
        if (!recentsType.isInstance(view)) return false
        val state = states.get(view)
        if (state == null || state.dirty || !state.horizontal || state.step <= 0f || !state.entryFinished || state.handoffProgress < 1f || state.dismissToken != null) return false
        try {
            return active(view) && taskModalness.getFloat(view) == 0f && fullscreen.getFloat(view) <= .0001f
        } catch (error: ReflectiveOperationException) {
            return false
        }
    }

    @Throws(ReflectiveOperationException::class)
    private fun active(view: View?): Boolean {
        val state = states.get(view)
        val target = endTarget.get(view)
        val releasedToRecents = state != null && state.entryStarted
                && target is Enum<*> && "RECENTS" == target.name
        return enabled.getAsBoolean() && !grid.getBoolean(view) && (overview.getBoolean(view) || releasedToRecents)
                && (!(gestureActive.invoke(view) as Boolean) || releasedToRecents)
    }

    @Throws(ReflectiveOperationException::class)
    private fun visible(view: ViewGroup, child: View, buffer: Float): Boolean {
        val state = states.get(view)
        if (child.getParent() !== view || state == null || state.step <= 0) return false
        val card = cards.get(child)
        val fullscreenStrength = stackStrength(view, state)
        val strength = fullscreenStrength * state.entryProgress
        // Launching a task must not reload every previously culled thumbnail.
        if (state.entryFinished && state.handoffProgress == 1f && fullscreenStrength < 1f && card != null) return !card.hidden
        val size = if (state.horizontal) child.getWidth() else child.getHeight()
        val parentSize = if (state.horizontal) view.getWidth() else view.getHeight()
        val pose = state.entryPoses.get(child)
        if (pose != null && !state.entryFinished) {
            val targetScale = if (state.horizontal) pose.targetScaleX else pose.targetScaleY
            return pose.targetAlpha > 0f && (pose.targetCenter - size * targetScale * .5f
                    < parentSize + 96f * state.density + buffer)
        }
        val translation = if (state.horizontal)
            (if (card != null) card.translationX else child.getTranslationX())
        else
            (if (card != null) card.translationY else child.getTranslationY())
        val baseScale = if (state.horizontal)
            (if (card != null) card.scaleX else child.getScaleX())
        else
            (if (card != null) card.scaleY else child.getScaleY())
        val origin =
            (if (state.horizontal) child.getLeft() - view.getScrollX() else child.getTop() - view.getScrollY()).toFloat()
        val pivot = if (state.horizontal) child.getPivotX() else child.getPivotY()
        val center = origin + translation + pivot + (size * .5f - pivot) * baseScale
        val anchor = parentSize * .5f
        val startCenter = if (pose == null) center else (if (state.horizontal) pose.x else pose.y)
        val pageScroll = (if (card == null) scrollForPage.invoke(
            view,
            view.indexOfChild(child)
        ) as kotlin.Int? else card.scroll)!!.toFloat()
        var distance = (pageScroll - (if (state.entryStarted && !state.entryFinished)
            state.entryTargetScroll
        else
            (
                    if (state.horizontal) view.getScrollX() else view.getScrollY()).toFloat())
                + state.overScroll) / state.step
        val dismiss = state.dismissPoses.get(child)
        if (dismiss != null) distance =
            dismiss.start + (dismiss.end - dismiss.start) * state.dismissProgress
        if (distance <= -3f) return false
        val projection = if (card == null) null else card.projection
        if (projection != null) projection.update(
            distance,
            size.toFloat(),
            anchor,
            24f * state.density
        )
        val startScale =
            if (pose == null) baseScale else (if (state.horizontal) pose.scaleX else pose.scaleY)
        val scale = entryScale(
            baseScale, startScale,
            if (projection == null) scale(distance) else projection.scale,
            state.entryProgress, fullscreenStrength
        )
        val target = anchor + (if (projection == null)
            offset(distance, size.toFloat(), anchor, 24f * state.density)
        else
            projection.offset)
        val targetCenter =
            (center + (target - center) * strength + (startCenter - center) * (1f - state.entryProgress))
        val left = targetCenter - size * scale * .5f
        return distance > -3f && left < parentSize + 96f * state.density + buffer
    }

    private fun state(view: View?): State {
        return states.computeIfAbsent(view) { ignored: Any? -> State() }
    }

    @Throws(IllegalAccessException::class)
    private fun stackStrength(view: View?, state: State): Float {
        val progress = fullscreen.getFloat(view)
        if (state.entryStarted && !state.entrySettled) {
            if (state.entryFinished && state.nativeEntryEnded && state.handoffProgress == 1f && progress <= .0001f) {
                state.entrySettled = true
            } else return 1f
        }
        return max(0f, min(1f, 1f - progress))
    }

    private fun writeScale(view: View, card: Card, x: Float, y: Float) {
        card.renderScaleX = x
        card.renderScaleY = y
        if (view.getScaleX() == x && view.getScaleY() == y) return
        card.writingScale = true
        try {
            if (view.getScaleX() != x) view.setScaleX(x)
            if (view.getScaleY() != y) view.setScaleY(y)
        } finally {
            card.writingScale = false
        }
    }

    private fun writeZ(view: View, card: Card, z: Float) {
        card.projectedZ = z
        if (view.getTranslationZ() == z) return
        card.writingZ = true
        try {
            view.setTranslationZ(z)
        } finally {
            card.writingZ = false
        }
    }

    private fun writeTranslation(view: View, card: Card, horizontal: Boolean, value: Float) {
        if ((if (horizontal) view.getTranslationX() else view.getTranslationY()) == value) return
        card.writingTranslation = true
        try {
            if (horizontal) view.setTranslationX(value)
            else view.setTranslationY(value)
        } finally {
            card.writingTranslation = false
        }
    }

    private fun synchronizeTransitionPose(parent: ViewGroup, task: View, card: Card) {
        val state = states.get(parent)
        if (state == null) return
        val entry = state.entryPoses.get(task)
        if (entry != null && !state.entryFinished) {
            writeEntryPose(parent, task, card, state, entry)
        } else if (state.handoffProgress < 1f && state.handoffPoses.containsKey(task)
            && card.hasRenderedCenter
        ) {
            writeCenteredPose(
                parent, task, card, card.renderCenterX, card.renderCenterY,
                card.renderScaleX, card.renderScaleY
            )
        }
    }

    private fun writeEntryPose(
        parent: ViewGroup,
        task: View,
        card: Card,
        state: State,
        pose: EntryPose
    ) {
        val targetX = if (state.horizontal) pose.targetCenter else pose.targetCrossCenter
        val targetY = if (state.horizontal) pose.targetCrossCenter else pose.targetCenter
        writeCenteredPose(
            parent, task, card,
            pose.x + (targetX - pose.x) * state.entryCenterXProgress,
            pose.y + (targetY - pose.y) * state.entrySizeProgress,
            pose.scaleX + (pose.targetScaleX - pose.scaleX) * state.entrySizeProgress,
            pose.scaleY + (pose.targetScaleY - pose.scaleY) * state.entrySizeProgress
        )
    }

    private fun writeCenteredPose(
        parent: ViewGroup, task: View, card: Card,
        centerX: Float, centerY: Float, scaleX: Float, scaleY: Float
    ) {
        val x = translationForCenter(
            centerX, task.getLeft().toFloat(), parent.getScrollX(),
            task.getWidth().toFloat(), task.getPivotX(), scaleX
        )
        val y = translationForCenter(
            centerY, task.getTop().toFloat(), parent.getScrollY(),
            task.getHeight().toFloat(), task.getPivotY(), scaleY
        )
        card.offsetX = x - card.translationX
        card.offsetY = y - card.translationY
        card.factorX = if (card.scaleX == 0f) 1f else scaleX / card.scaleX
        card.factorY = if (card.scaleY == 0f) 1f else scaleY / card.scaleY
        writeTranslation(task, card, true, x)
        writeTranslation(task, card, false, y)
        writeScale(task, card, scaleX, scaleY)
        card.renderCenterX = centerX
        card.renderCenterY = centerY
        card.hasRenderedCenter = true
    }

    private fun nativeTranslationProperty(horizontal: Boolean): FloatProperty<View> {
        return object : FloatProperty<View>(if (horizontal) "translationX" else "translationY") {
            override fun get(view: View): Float {
                val card = cards.get(view)
                return if (card == null)
                    (if (horizontal) view.getTranslationX() else view.getTranslationY())
                else
                    (if (horizontal) card.translationX else card.translationY)
            }

            override fun setValue(view: View, value: Float) {
                if (horizontal) view.setTranslationX(value)
                else view.setTranslationY(value)
            }
        }
    }

    private fun rewriteSpringTranslations(
        animation: Animator?,
        dragged: View?,
        horizontal: Boolean
    ) {
        if (animation is AnimatorSet) {
            for (child in animation.getChildAnimations()) rewriteSpringTranslations(
                child,
                dragged,
                horizontal
            )
        } else if (animation is ObjectAnimator && cards.containsKey(animation.getTarget())) {
            val x =
                "translationX" == animation.getPropertyName() || "translateX" == animation.getPropertyName()
            val y =
                "translationY" == animation.getPropertyName() || "translateY" == animation.getPropertyName()
            if (!x && !y) return
            if (animation.getTarget() !== dragged && x == horizontal) {
                val baseline = if (x) nativeTranslationX else nativeTranslationY
                animation.setProperty(object : FloatProperty<View?>(animation.getPropertyName()) {
                    override fun get(view: View?): Float? {
                        return baseline.get(view)
                    }

                    override fun setValue(view: View?, value: Float) {}
                })
            } else animation.setProperty(if (x) nativeTranslationX else nativeTranslationY)
        }
    }

    @Throws(ReflectiveOperationException::class)
    private fun revealIcons(view: ViewGroup) {
        showIcons.invoke(view, true)
        for (i in 0..<view.getChildCount()) {
            val child = view.getChildAt(i)
            if (taskType.isInstance(child)) showTaskIcon.invoke(child, true)
        }
    }

    @Throws(ReflectiveOperationException::class)
    private fun captureEntry(view: ViewGroup) {
        val state = state(view)
        state.entryPoses.clear()
        for (i in 0..<view.getChildCount()) {
            val child = view.getChildAt(i)
            if (taskType.isInstance(child)) state.entryPoses.put(
                child, EntryPose(
                    (child!!.getLeft() - view.getScrollX() + child.getTranslationX() + child.getPivotX()
                            + (child.getWidth() * .5f - child.getPivotX()) * child.getScaleX()),
                    (child.getTop() - view.getScrollY() + child.getTranslationY() + child.getPivotY()
                            + (child.getHeight() * .5f - child.getPivotY()) * child.getScaleY()),
                    child.getScaleX(), child.getScaleY()
                )
            )
        }
    }

    // Home already animates its RecentsView during the launcher state transition.
    // Only the app-surface path needs a separate card animator.
    @Throws(ReflectiveOperationException::class)
    private fun beginEntry(view: View, nativeAnimation: AnimatorSet?) {
        if (grid.getBoolean(view)) return
        val state = state(view)
        state.entryStarted = true
        state.entrySettled = false
        state.loggedStages = 0
        if (nativeAnimation == null) state.nativeEntryEnded = true
        if (state.entryAnimator != null) state.entryAnimator!!.cancel()
        val horizontal = primaryAxis.invoke(orientationHandler.invoke(view), 1, 0) as Int? == 1
        if (state.entryPoses.isEmpty()) captureEntry((view as ViewGroup?)!!)
        for (i in 0..<(view as ViewGroup).getChildCount()) {
            val child = view.getChildAt(i)
            if (taskType.isInstance(child)) (if (horizontal) resetPageOffsetX else resetPageOffsetY).invoke(
                child,
                0f
            )
        }
        val running = runningIndex.invoke(view) as Int
        val target = StackedRecentsGeometry.previousPage(
            running,
            running,
            (taskCount.invoke(view) as kotlin.Int?)!!
        )
        state.entryPage = target
        state.entryTargetScroll = (if (target >= 0)
            scrollForPage.invoke(view, target) as kotlin.Int?
        else
            (if (horizontal) view.getScrollX() else view.getScrollY()))!!.toFloat()
        val density = view.getResources().getDisplayMetrics().density
        val count = taskCount.invoke(view) as Int
        val pageStep = if (count > 1) abs(
            (scrollForPage.invoke(view, 1) as kotlin.Int?)!!
                    - (scrollForPage.invoke(view, 0) as kotlin.Int?)!!
        ) else 0
        var maxCenterXDistance = 0.0
        var maxCenterYOrSizeDistance = 0.0
        for (item in state.entryPoses.entries) {
            val child: View = item.key!!
            val pose: EntryPose = item.value!!
            val size = if (horizontal) child.getWidth() else child.getHeight()
            val card = cards.get(child)
            val translationX = if (card == null) child.getTranslationX() else card.translationX
            val translationY = if (card == null) child.getTranslationY() else card.translationY
            val anchor = (if (horizontal) view.getWidth() else view.getHeight()) * .5f
            val step = if (count > 1) pageStep else size

            val index = view.indexOfChild(child)
            val distance = ((scrollForPage.invoke(
                view,
                index
            ) as kotlin.Int?)!! - state.entryTargetScroll) / max(1, step)
            pose.targetCenter = anchor + offset(distance, size.toFloat(), anchor, 24f * density)
            pose.targetCrossCenter = if (horizontal)
                child.getTop() - view.getScrollY() + translationY + child.getHeight() * .5f
            else
                child.getLeft() - view.getScrollX() + translationX + child.getWidth() * .5f
            pose.nativeScaleX = if (card == null) child.getScaleX() else card.scaleX
            pose.nativeScaleY = if (card == null) child.getScaleY() else card.scaleY
            pose.targetScaleX = scale(distance)
            pose.targetScaleY = pose.targetScaleX
            pose.targetAlpha = alpha(distance) * leftEdgeVisibility(distance)
            if (pose.targetAlpha > 0f && abs(distance) < 3f) {
                val targetX = if (horizontal) pose.targetCenter else pose.targetCrossCenter
                val targetY = if (horizontal) pose.targetCrossCenter else pose.targetCenter
                maxCenterXDistance = max(maxCenterXDistance, abs(targetX - pose.x).toDouble())
                maxCenterYOrSizeDistance =
                    max(maxCenterYOrSizeDistance, abs(targetY - pose.y).toDouble())
                maxCenterYOrSizeDistance = max(
                    maxCenterYOrSizeDistance, max(
                        child.getWidth() * abs(pose.targetScaleX - pose.scaleX),
                        child.getHeight() * abs(pose.targetScaleY - pose.scaleY)
                    ).toDouble()
                )
            }
        }
        state.entryFinished = false
        state.blurProgress = 0f
        if (state.blurAnimator != null) state.blurAnimator!!.cancel()
        loadVisible.invoke(view, 15)
        revealIcons(view)
        state.entryProgress = 0f
        state.entryCenterXProgress = 0f
        state.entrySizeProgress = 0f
        val owner = WeakReference<View?>(view)
        val animator = ValueAnimator.ofFloat(0f, 1f)
        state.entryAnimator = animator
        val entryDuration = entryDuration(
            maxCenterXDistance / density, maxCenterYOrSizeDistance / density
        )
        animator.setDuration(entryDuration)
        animator.setInterpolator(LinearInterpolator())
        val entryStart = SystemClock.uptimeMillis()
        animator.addUpdateListener(AnimatorUpdateListener { animation: ValueAnimator? ->
            val current = owner.get()
            if (current == null || states.get(current) != state || !enabled.getAsBoolean()) {
                animation!!.cancel()
                return@AnimatorUpdateListener
            }
            val fraction = animation!!.getAnimatedFraction()
            state.entryCenterXProgress = entryCenterXProgress(fraction, entryDuration)
            state.entrySizeProgress = entryCenterYAndSizeProgress(fraction, entryDuration)
            state.entryProgress = min(state.entryCenterXProgress, state.entrySizeProgress)
            try {
                render(current as ViewGroup)
                if (state.entryProgress != 1f || state.entryFinished) dispatchScroll.invoke(current)
            } catch (error: ReflectiveOperationException) {
                log.accept("Cannot update stacked-recents entry frame", error)
            }
            if (fraction >= 1f && !state.entryFinished) {
                Log.d(
                    "FlymeRecentsMotion", ("Entry ended in "
                            + (SystemClock.uptimeMillis() - entryStart) + " ms, fromHome=false")
                )
                state.handoffPoses.clear()
                val group = current as ViewGroup
                for (i in 0..<group.getChildCount()) {
                    val child = group.getChildAt(i)
                    if (taskType.isInstance(child)) state.handoffPoses.put(
                        child, EntryPose(
                            (child!!.getLeft() - group.getScrollX() + child.getTranslationX() + child.getPivotX()
                                    + (child.getWidth() * .5f - child.getPivotX()) * child.getScaleX()),
                            (child.getTop() - group.getScrollY() + child.getTranslationY() + child.getPivotY()
                                    + (child.getHeight() * .5f - child.getPivotY()) * child.getScaleY()),
                            child.getScaleX(), child.getScaleY(), child.getAlpha()
                        )
                    )
                }
                state.handoffProgress = 0f
                for (card in state.items) {
                    val child = card.view.get()
                    val title = if (card.title == null) null else card.title!!.get()
                    val pose = state.handoffPoses.get(child)
                    if (pose != null && title != null) pose.titleAlpha = title.getAlpha()
                }
                state.entryFinished = true
                state.batchingEntryScroll = true
                try {
                    if (state.entryPage >= 0) snapImmediately.invoke(current, state.entryPage)
                } catch (error: ReflectiveOperationException) {
                    log.accept("Cannot finalize stacked-recents page", error)
                } finally {
                    state.batchingEntryScroll = false
                }
                state.entryPoses.clear()
                try {
                    try {
                        render(current)
                    } finally {
                        dispatchScroll.invoke(current)
                    }
                } catch (error: ReflectiveOperationException) {
                    log.accept("Cannot synchronize stacked-recents handoff", error)
                }
                val blurAnimator = ValueAnimator.ofFloat(0f, 1f)
                state.blurAnimator = blurAnimator
                blurAnimator.setDuration(StackedRecentsTiming.HANDOFF_MS)
                blurAnimator.setInterpolator(DecelerateInterpolator(1f))
                blurAnimator.addUpdateListener(AnimatorUpdateListener { blurAnimation: ValueAnimator? ->
                    val parent = owner.get()
                    if (parent == null || states.get(parent) != state || !enabled.getAsBoolean()) {
                        blurAnimation!!.cancel()
                        return@AnimatorUpdateListener
                    }
                    val progress = blurAnimation!!.getAnimatedValue() as Float
                    // start() immediately delivers zero, whose pose was just rendered/flushed.
                    if (state.blurProgress == progress && state.handoffProgress == progress) {
                        return@AnimatorUpdateListener
                    }
                    state.blurProgress = progress
                    state.handoffProgress = progress
                    try {
                        render(parent as ViewGroup)
                        dispatchScroll.invoke(parent)
                    } catch (error: ReflectiveOperationException) {
                        log.accept("Cannot settle stacked-recents geometry", error)
                    }
                    if (state.handoffProgress == 1f) state.handoffPoses.clear()
                    parent.invalidate()
                })
                blurAnimator.start()
            }
            current.invalidate()
        })
        // Flyme can finish or seek its AnimatorSet during the gesture handoff.
        // Keep the card animation on its own clock so those seeks cannot skip card poses.
        animator.start()
    }

    @JvmRecord
    private data class DismissPose(val start: Float, val end: Float)

    @Throws(ReflectiveOperationException::class)
    private fun prepareDismiss(view: ViewGroup, state: State, dismissed: View?, pending: Any?) {
        if (state.dirty || state.step <= 0f) render(view)
        if (state.dirty || state.step <= 0f) return
        val removed = view.indexOfChild(dismissed)
        val count = taskCount.invoke(view) as Int
        val current = min((nextPage.invoke(view) as kotlin.Int?)!!, count - 1)
        val focus = dismissFocus(current, removed, count)
        if (removed < 0 || focus < 0 || focus >= view.getChildCount()) return
        val after = IntArray(view.getChildCount())
        val logic = Proxy.newProxyInstance(
            pageScrollLogic.getClassLoader(), arrayOf<Class<*>>(pageScrollLogic),
            InvocationHandler { proxy: Any?, method: Method?, args: kotlin.Array<Any?>? ->
                when (method!!.getName()) {
                    "shouldIncludeView" -> args!![0] !== dismissed
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args!![0]
                    "toString" -> "FlymeMod remaining task scrolls"
                    else -> throw UnsupportedOperationException(method.getName())
                }
            })
        pageScrolls.invoke(view, after, false, logic)
        state.dismissPoses.clear()
        val token = Any()
        state.dismissToken = token
        state.dismissProgress = 0f
        val scroll = (if (state.horizontal) view.getScrollX() else view.getScrollY()).toFloat()
        for (card in state.items) {
            val child = card.view.get()
            if (child == null || child === dismissed) continue
            val index = view.indexOfChild(child)
            if (index < 0) continue
            val translation = if (state.horizontal) card.translationX else card.translationY
            state.dismissPoses.put(
                child, DismissPose(
                    (card.scroll - scroll + translation + state.overScroll) / state.step,
                    (after[index] - after[focus]) / state.step
                )
            )
        }
        val owner = WeakReference<ViewGroup?>(view)
        val progress = ValueAnimator.ofFloat(0f, 1f)
        progress.setInterpolator(DecelerateInterpolator(1.5f))
        progress.addUpdateListener(AnimatorUpdateListener { animation: ValueAnimator? ->
            val group = owner.get()
            if (group == null || states.get(group) != state || state.dismissToken !== token || !enabled.getAsBoolean()) {
                return@AnimatorUpdateListener
            }
            state.dismissProgress = animation!!.getAnimatedValue() as Float
            try {
                render(group)
                dispatchScroll.invoke(group)
            } catch (error: ReflectiveOperationException) {
                log.accept("Cannot project remaining task positions", error)
            }
            group.invalidate()
        })
        // Participate in Quickstep's playback controller so cancelled drags reverse too.
        addPendingAnimator.invoke(pending, progress)
        addPendingEnd.invoke(pending, Consumer { success: Boolean? ->
            val group = owner.get()
            if (group == null || states.get(group) != state || state.dismissToken !== token) return@Consumer
            state.dismissPoses.clear()
            state.dismissToken = null
            state.dirty = true
            try {
                if (active(group)) render(group)
            } catch (error: ReflectiveOperationException) {
                log.accept("Cannot settle remaining task positions", error)
            }
            group.invalidate()
        })
    }

    @Throws(ReflectiveOperationException::class)
    private fun layoutChanged(view: ViewGroup, state: State): Boolean {
        if (state.childCount != view.getChildCount() || state.width != view.getWidth() || state.height != view.getHeight() || state.density != view.getResources()
                .getDisplayMetrics().density || state.horizontal != (primaryAxis.invoke(
                orientationHandler.invoke(view),
                1,
                0
            ) as Int? == 1)
        ) return true
        var retained = 0
        for (i in 0..<view.getChildCount()) {
            val child = view.getChildAt(i)
            if (!taskType.isInstance(child) || (if (state.horizontal) child!!.getWidth() else child!!.getHeight()) <= 0) continue
            val card = cards.get(child)
            if (card == null || card.width != child.getWidth() || card.height != child.getHeight() || card.scroll != scrollForPage.invoke(
                    view,
                    i
                ) as Int?
            ) return true
            retained++
        }
        return retained != state.items.size
    }

    @Throws(ReflectiveOperationException::class)
    private fun render(view: ViewGroup) {
        val state = state(view)
        val density = view.getResources().getDisplayMetrics().density
        if (state.dirty || state.childCount != view.getChildCount() || state.density != density) {
            restoreCards(state)
            if (state.density != density) state.effects = arrayOfNulls<RenderEffect>(25)
            state.density = density
            state.horizontal =
                primaryAxis.invoke(orientationHandler.invoke(view), 1, 0) as Int? == 1
            state.childCount = view.getChildCount()
            state.width = view.getWidth()
            state.height = view.getHeight()
            for (i in 0..<state.childCount) {
                val child = view.getChildAt(i)
                if (!taskType.isInstance(child) || (if (state.horizontal) child!!.getWidth() else child!!.getHeight()) <= 0) continue
                val card = StackedRecentsHooks.Card(
                    child,
                    (scrollForPage.invoke(view, i) as kotlin.Int?)!!
                )
                val pose = state.entryPoses.get(child)
                if (pose != null && !state.entryFinished) {
                    card.scaleX = pose.nativeScaleX
                    card.scaleY = pose.nativeScaleY
                }
                cards.put(child, card)
                state.items.add(card)
            }
            state.step =
                (if (state.items.size > 1) abs(state.items.get(1).scroll - state.items.get(0).scroll) else
                    (if (state.horizontal) view.getWidth() else view.getHeight())).toFloat()
            state.dirty = state.items.isEmpty() || state.step <= 0
            if (!state.dirty) loadVisible.invoke(view, 15)
        }
        if (state.dirty) return
        if (!state.clippingChanged) {
            state.clipChildren = view.getClipChildren()
            state.clipPadding = view.getClipToPadding()
            state.clippingChanged = true

            view.setClipChildren(false)
            view.setClipToPadding(false)
        }

        val fullscreenStrength = stackStrength(view, state)
        val strength = fullscreenStrength * state.entryProgress
        var visibilityChanged = false
        val launching =
            state.entryFinished && state.handoffProgress == 1f && fullscreenStrength < 1f
        for (card in state.items) {
            val child = card.view.get()
            if (child == null || (launching && card.hidden)) continue
            var title = if (card.title == null) null else card.title!!.get()
            if (title == null) {
                title = activityTitle.get(child) as View?
                if (title != null) {
                    card.title = WeakReference<View?>(title)
                    card.titleAlpha = title.getAlpha()
                }
            }
            val size = if (state.horizontal) child.getWidth() else child.getHeight()
            val origin =
                (if (state.horizontal) child.getLeft() - view.getScrollX() else child.getTop() - view.getScrollY()).toFloat()
            val pivot = if (state.horizontal) child.getPivotX() else child.getPivotY()
            val baseScale = if (state.horizontal) card.scaleX else card.scaleY
            val center = (origin + (if (state.horizontal) card.translationX else card.translationY)
                    + pivot + (size * .5f - pivot) * baseScale)
            val anchor = (if (state.horizontal) view.getWidth() else view.getHeight()) * .5f
            val pose = state.entryPoses.get(child)
            val startCenter =
                if (pose == null) center else (if (state.horizontal) pose.x else pose.y)
            val primaryTranslation = if (state.horizontal) card.translationX else card.translationY
            var distance = (card.scroll - (if (state.entryStarted && !state.entryFinished)
                state.entryTargetScroll
            else
                (
                        if (state.horizontal) view.getScrollX() else view.getScrollY()).toFloat())
                    + state.overScroll) / state.step
            val dismiss = state.dismissPoses.get(child)
            if (dismiss != null) distance =
                dismiss.start + (dismiss.end - dismiss.start) * state.dismissProgress
            val entering = pose != null && !state.entryFinished
            val projection = card.projection
            if (!entering) projection.update(distance, size.toFloat(), anchor, 24f * density)
            val stackScale = if (entering) 1f else projection.scale
            val target = if (entering)
                pose.targetCenter
            else
                anchor + projection.offset
            val projectedScale = baseScale * stackScale
            val hidden = if (entering)
                pose.targetAlpha <= 0f || (pose.targetCenter - size * (if (state.horizontal) pose.targetScaleX else pose.targetScaleY) * .5f
                        > (if (state.horizontal) view.getWidth() else view.getHeight()) + 96f * density)
            else
                !launching && strength == 1f && state.handoffProgress == 1f && (distance <= -3f
                        || target - size * projectedScale * .5f > (if (state.horizontal) view.getWidth() else view.getHeight()) + 96f * density)
            visibilityChanged = visibilityChanged or (hidden != card.hidden)
            if (hidden) {
                card.opacity = 0f
                if (!card.hidden) {
                    child.setAlpha(0f)
                    if (title != null) title.setAlpha(0f)
                    child.setClipToOutline(card.clipOutline)
                    card.effect = null
                    card.blur = 0
                    if (card.blurNode != null) card.blurNode!!.discardDisplayList()
                }
                card.hidden = true
                continue
            }
            card.hidden = false
            var scaleX = entryScale(
                card.scaleX,
                if (pose == null) card.scaleX else pose.scaleX,
                stackScale,
                state.entryProgress,
                fullscreenStrength
            )
            var scaleY = entryScale(
                card.scaleY,
                if (pose == null) card.scaleY else pose.scaleY,
                stackScale,
                state.entryProgress,
                fullscreenStrength
            )
            if (pose != null && !state.entryFinished) {
                scaleX = pose.scaleX + (pose.targetScaleX - pose.scaleX) * state.entrySizeProgress
                scaleY = pose.scaleY + (pose.targetScaleY - pose.scaleY) * state.entrySizeProgress
            }
            card.factorX = if (card.scaleX == 0f) 1f else scaleX / card.scaleX
            card.factorY = if (card.scaleY == 0f) 1f else scaleY / card.scaleY
            val animatedTarget =
                if (pose != null && !state.entryFinished) pose.targetCenter else target
            val stackOffset = ((animatedTarget - center) * strength
                    - (size * .5f - pivot) * ((if (state.horizontal) scaleX else scaleY) - baseScale)
                    + (startCenter - center) * (1f - state.entryProgress))

            val crossSize =
                (if (state.horizontal) child.getHeight() else child.getWidth()).toFloat()
            val crossPivot = if (state.horizontal) child.getPivotY() else child.getPivotX()
            val crossScale = if (state.horizontal) scaleY else scaleX
            val nativeCrossScale = if (state.horizontal) card.scaleY else card.scaleX
            val crossCenter = ((if (state.horizontal)
                child.getTop() - view.getScrollY() + card.translationY
            else
                child.getLeft() - view.getScrollX() + card.translationX)
                    + crossPivot + (crossSize * .5f - crossPivot) * nativeCrossScale)
            card.crossCenterShift = if (pose != null && !state.entryFinished)
                ((if (state.horizontal) pose.y else pose.x)
                        + (pose.targetCrossCenter - (if (state.horizontal) pose.y else pose.x)) * state.entryProgress
                        - crossCenter)
            else
                0f
            val crossOffset = (card.crossCenterShift
                    - (crossSize * .5f - crossPivot) * (crossScale - nativeCrossScale))
            card.offsetX = if (state.horizontal) stackOffset else crossOffset
            card.offsetY = if (state.horizontal) crossOffset else stackOffset
            card.opacity = 1f + ((if (pose != null && !state.entryFinished)
                pose.targetAlpha
            else
                projection.opacity) - 1f) * strength
            val handoff = state.handoffPoses.get(child)
            if (handoff != null && state.handoffProgress < 1f) {
                val progress = state.handoffProgress
                val goalX = (child.getLeft() - view.getScrollX() + card.translationX + card.offsetX
                        + child.getPivotX() + (child.getWidth() * .5f - child.getPivotX()) * scaleX)
                val goalY = (child.getTop() - view.getScrollY() + card.translationY + card.offsetY
                        + child.getPivotY() + (child.getHeight() * .5f - child.getPivotY()) * scaleY)
                scaleX = handoff.scaleX + (scaleX - handoff.scaleX) * progress
                scaleY = handoff.scaleY + (scaleY - handoff.scaleY) * progress
                card.offsetX = (handoff.x + (goalX - handoff.x) * progress
                        - (child.getLeft() - view.getScrollX() + card.translationX + child.getPivotX()
                        + (child.getWidth() * .5f - child.getPivotX()) * scaleX))
                card.offsetY = (handoff.y + (goalY - handoff.y) * progress
                        - (child.getTop() - view.getScrollY() + card.translationY + child.getPivotY()
                        + (child.getHeight() * .5f - child.getPivotY()) * scaleY))
                val desiredAlpha =
                    handoff.alpha + (card.alpha * card.opacity - handoff.alpha) * progress
                card.opacity = if (card.alpha == 0f) 1f else desiredAlpha / card.alpha
                card.factorX = if (card.scaleX == 0f) 1f else scaleX / card.scaleX
                card.factorY = if (card.scaleY == 0f) 1f else scaleY / card.scaleY
            }
            if (entering) writeEntryPose(view, child, card, state, pose)
            else {
                writeTranslation(child, card, true, card.translationX + card.offsetX)
                writeTranslation(child, card, false, card.translationY + card.offsetY)
                writeScale(child, card, card.scaleX * card.factorX, card.scaleY * card.factorY)
                card.renderCenterX = (child.getLeft() - view.getScrollX() + child.getTranslationX()
                        + child.getPivotX() + (child.getWidth() * .5f - child.getPivotX()) * child.getScaleX())
                card.renderCenterY = (child.getTop() - view.getScrollY() + child.getTranslationY()
                        + child.getPivotY() + (child.getHeight() * .5f - child.getPivotY()) * child.getScaleY())
                card.hasRenderedCenter = true
            }
            val alpha = card.alpha * card.opacity
            if (child.getAlpha() != alpha) child.setAlpha(alpha)
            if (title != null) {
                val titleVisibility = if (entering) titleVisibility(distance) else projection.title
                var titleAlpha = card.titleAlpha * (1f + (titleVisibility - 1f) * strength)
                if (handoff != null && state.handoffProgress < 1f && handoff.titleAlpha.isFinite()) {
                    titleAlpha =
                        handoff.titleAlpha + (titleAlpha - handoff.titleAlpha) * state.handoffProgress
                }
                if (title.getAlpha() != titleAlpha) title.setAlpha(titleAlpha)
            }
            writeZ(child, card, card.z + max(0f, min(8f, distance + 4f)) * density * strength)

            val blur = if (launching) card.blur else if (state.blurProgress < 1f)
                0
            else
                Math.round((if (entering) blurDp(distance) else projection.blur) * fullscreenStrength * 2f)
            if (card.blur != blur) {
                card.blur = blur
                if (blur == 0) card.effect = null
                child.setClipToOutline(blur == 0 && card.clipOutline)
                if (blur > 0) {
                    if (state.effects[blur] == null) {
                        val radius = blur * .5f * density
                        state.effects[blur] =
                            RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL)
                    }
                    card.effect = state.effects[blur]
                }
            }
        }
        if (state.entryStarted && state.entryProgress >= .95f) {
            val stage = if (!state.entryFinished) 1 else if (state.handoffProgress < 1f) 2 else 4
            if ((state.loggedStages and stage) == 0) {
                state.loggedStages = state.loggedStages or stage
                val index = runningIndex.invoke(view) as Int
                val running: View =
                    (if (index >= 0 && index < view.getChildCount()) view.getChildAt(index) else null)!!
                val runningCard = cards.get(running)
                if (runningCard != null) {
                    log.accept(
                        ("StackedRecents card stage=" + stage + " progress=" + state.entryProgress
                                + " page=" + state.entryPage + " scroll=" + (if (state.horizontal) view.getScrollX() else view.getScrollY())
                                + " pageScroll=" + runningCard.scroll
                                + " nativeScale=" + runningCard.scaleX + "," + runningCard.scaleY
                                + " renderedScale=" + running.getScaleX() + "," + running.getScaleY()
                                + " parentScale=" + view.getScaleX() + "," + view.getScaleY()
                                + " size=" + running.getWidth() + "x" + running.getHeight()
                                + " fullscreen=" + fullscreen.getFloat(view)), null
                    )
                }
            }
        }
        if (visibilityChanged) loadVisible.invoke(view, 15)
    }

    private fun restore(view: View?, remove: Boolean) {
        val state = states.get(view)
        if (state == null) return
        if (state.entryAnimator != null) {
            state.entryAnimator!!.cancel()
            state.entryAnimator = null
        }
        state.entryProgress = 1f
        state.entryCenterXProgress = 1f
        state.entrySizeProgress = 1f
        state.entryStarted = false
        state.fromHome = false
        state.nativeEntryEnded = false
        state.entrySettled = false
        state.entryPoses.clear()
        state.dismissPoses.clear()
        state.dismissToken = null
        state.handoffPoses.clear()
        state.handoffProgress = 1f
        surfaces.values.removeIf { surface: SurfaceState? -> surface!!.owner.get() === view }
        state.entryFinished = true
        state.blurProgress = 1f
        if (state.blurAnimator != null) {
            state.blurAnimator!!.cancel()
            state.blurAnimator = null
        }
        restoreCards(state)
        if (state.clippingChanged && view is ViewGroup) {
            view.setClipChildren(state.clipChildren)
            view.setClipToPadding(state.clipPadding)
            state.clippingChanged = false
        }
        state.dirty = true
        if (remove) states.remove(view)
    }

    private fun restoreCards(state: State) {
        for (card in state.items) {
            val view = card.view.get()
            if (view == null) continue
            writeTranslation(view, card, true, card.translationX)
            writeTranslation(view, card, false, card.translationY)
            writeScale(view, card, card.scaleX, card.scaleY)
            cards.remove(view)
            view.setAlpha(card.alpha)
            writeZ(view, card, card.z)
            val title = if (card.title == null) null else card.title!!.get()
            if (title != null) title.setAlpha(card.titleAlpha)
            if (card.blur > 0) view.setClipToOutline(card.clipOutline)
            if (card.blurNode != null) card.blurNode!!.discardDisplayList()
        }
        state.items.clear()
    }

    private class State {
        val items: ArrayList<Card> = ArrayList<Card>()
        var effects: kotlin.Array<RenderEffect?> = arrayOfNulls<RenderEffect>(25)
        var dirty: Boolean = true
        var fromHome: Boolean = false
        var horizontal: Boolean = true
        var batchingEntryScroll: Boolean = false
        var clippingChanged: Boolean = false
        var clipChildren: Boolean = false
        var clipPadding: Boolean = false
        var drawing: Boolean = false
        var entryStarted: Boolean = false
        var nativeEntryEnded: Boolean = false
        var entrySettled: Boolean = false
        var overScroll: kotlin.Float = 0f
        var entryTargetScroll: kotlin.Float = 0f
        var entryPage: Int = -1
        var entryFinished: Boolean = true
        var entryProgress: kotlin.Float = 1f
        var entryCenterXProgress: kotlin.Float = 1f
        var entrySizeProgress: kotlin.Float = 1f
        var blurProgress: kotlin.Float = 1f
        var handoffProgress: kotlin.Float = 1f
        var entryAnimator: ValueAnimator? = null
        var blurAnimator: ValueAnimator? = null
        val entryPoses: MutableMap<View?, EntryPose?> = WeakHashMap<View?, EntryPose?>()
        val handoffPoses: MutableMap<View?, EntryPose?> = WeakHashMap<View?, EntryPose?>()
        val dismissPoses: MutableMap<View?, DismissPose?> = WeakHashMap<View?, DismissPose?>()
        var dismissProgress: kotlin.Float = 0f
        var dismissToken: Any? = null
        var childCount: Int = 0
        var width: Int = 0
        var height: Int = 0
        var loggedStages: Int = 0
        var step: kotlin.Float = 0f
        var density: kotlin.Float = 0f
    }

    private class EntryPose @JvmOverloads constructor(
        var x: kotlin.Float,
        var y: kotlin.Float,
        val scaleX: kotlin.Float,
        val scaleY: kotlin.Float,
        val alpha: kotlin.Float = 1f
    ) {
        var targetCenter: kotlin.Float = 0f
        var targetCrossCenter: kotlin.Float = 0f
        var targetScaleX: kotlin.Float = 0f
        var targetScaleY: kotlin.Float = 0f
        var targetAlpha: kotlin.Float = 0f
        var nativeScaleX: kotlin.Float
        var nativeScaleY: kotlin.Float
        var titleAlpha: kotlin.Float = kotlin.Float.Companion.NaN

        init {
            nativeScaleX = scaleX
            nativeScaleY = scaleY
        }
    }

    private class SurfaceState(owner: View?) {
        val owner: WeakReference<View?>
        val savedMatrix: FloatArray = FloatArray(9)
        val bounds: RectF = RectF()
        val targetBounds: Rect = Rect()
        val correctedBounds: RectF = RectF()
        var frames: Int = 0
        var submissions: Int = 0
        var loggedStages: Int = 0
        var builderCorrecting: Boolean = false
        val submitValues: FloatArray = FloatArray(9)
        val submitMatrix: Matrix = Matrix()
        val submitBounds: RectF = RectF()
        val submitTarget: Rect = Rect()

        init {
            this.owner = WeakReference<View?>(owner)
        }
    }

    private class Card(view: View, val scroll: Int) {
        val projection: Projection = Projection()
        val view: WeakReference<View?>
        var title: WeakReference<View?>? = null
        var titleAlpha: kotlin.Float = 0f
        val width: Int
        val height: Int
        val z: kotlin.Float
        val clipOutline: Boolean
        var translationX: kotlin.Float
        var translationY: kotlin.Float
        var scaleX: kotlin.Float
        var scaleY: kotlin.Float
        var renderScaleX: kotlin.Float
        var renderScaleY: kotlin.Float
        var alpha: kotlin.Float
        var projectedZ: kotlin.Float
        var renderCenterX: kotlin.Float = 0f
        var renderCenterY: kotlin.Float = 0f
        var offsetX: kotlin.Float = 0f
        var offsetY: kotlin.Float = 0f
        var crossCenterShift: kotlin.Float = 0f
        var factorX: kotlin.Float = 1f
        var factorY: kotlin.Float = 1f
        var opacity: kotlin.Float = 1f
        var blur: Int = 0
        var hidden: Boolean = false
        var writingScale: Boolean = false
        var writingZ: Boolean = false
        var writingTranslation: Boolean = false
        var hasRenderedCenter: Boolean = false
        var translationRevision: Long = 0
        var scaleRevision: Long = 0
        var effect: RenderEffect? = null
        var appliedEffect: RenderEffect? = null
        var blurNode: RenderNode? = null
        val bounds: RectF = RectF()

        init {
            this.view = WeakReference<View?>(view)
            width = view.getWidth()
            height = view.getHeight()
            clipOutline = view.getClipToOutline()
            translationX = view.getTranslationX()
            translationY = view.getTranslationY()
            scaleX = view.getScaleX()
            scaleY = view.getScaleY()
            renderScaleX = scaleX
            renderScaleY = scaleY
            alpha = view.getAlpha()
            z = view.getTranslationZ()
            projectedZ = z
        }
    }

    companion object {
        private const val RECENTS = "com.android.quickstep.views.RecentsView"
        private const val TASK = "com.android.quickstep.views.TaskView"
        private const val FACTORY = "com.android.launcher3.util.MultiPropertyFactory"
        private const val SCRIM = "com.android.launcher3.views.ScrimView"
        private fun controlsTranslation(state: State?, task: View?): Boolean {
            return state != null && ((!state.entryFinished && state.entryPoses.containsKey(task))
                    || (state.handoffProgress < 1f && state.handoffPoses.containsKey(task)))
        }

        private fun glassScrimColor(original: Int): Int {
            val tint = if (Color.luminance(original) < .5f)
                Color.rgb(14, 18, 24)
            else
                Color.rgb(244, 247, 250)
            return Color.argb(78, Color.red(tint), Color.green(tint), Color.blue(tint))
        }

        @Throws(NoSuchFieldException::class)
        private fun field(type: Class<*>, name: String): Field {
            val result = type.getDeclaredField(name)
            result.setAccessible(true)
            return result
        }
    }
}
