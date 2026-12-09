package dev.rikumi.flymemod

import android.animation.ValueAnimator
import android.util.Log
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.util.function.Consumer
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/** Uses stack drag and release physics with Flyme's page lifecycle. */
internal class StackedRecentsMotion(loader: ClassLoader) {
    private val pager = loader.loadClass(PAGER)
    private val recents = loader.loadClass("com.android.quickstep.views.RecentsView")
    private val launcherRecents = loader.loadClass("com.android.quickstep.views.LauncherRecentsView")
    private val taskView = loader.loadClass("com.android.quickstep.views.TaskView")
    private val scroller = pager.getDeclaredField("mScroller").access()
    private val nextPage = pager.getDeclaredField("mNextPage").access()
    private val minScroll = pager.getDeclaredField("mMinScroll").access()
    private val maxScroll = pager.getDeclaredField("mMaxScroll").access()
    private val touchTracker = pager.getDeclaredField("mVelocityTracker").access()
    private val activePointer = pager.getDeclaredField("mActivePointerId").access()
    private val getPageScroll = pager.getMethod("getScrollForPage", Int::class.javaPrimitiveType)
    private val isDragging = pager.getMethod("isHandlingTouch")
    private val currentPage = pager.getMethod("getCurrentPage")
    private val scrollerType = scroller.type
    private val axisScroller = scrollerType.getDeclaredField("mScrollerX").access()
    private val axisPosition = axisScroller.type.getDeclaredField("mCurrentPosition").access()
    private val abort = scrollerType.getMethod("abortAnimation")
    private val start = scrollerType.getMethod("startScroll", *Array(5) { Int::class.javaPrimitiveType!! })
    private val finished = scrollerType.getMethod("isFinished")
    private val pageTransition = pager.getDeclaredMethod("pageBeginTransition").apply { isAccessible = true }
    private val snapStates = WeakHashMap<Any, Snap>()
    private val activeDrags = WeakHashMap<View, Drag>()

    private class Drag {
        var remainder = 0.0
    }

    fun install(installer: SignalHooks.Installer, deoptimize: Consumer<Method>, active: (View) -> Boolean) {
        val touch = pager.getDeclaredMethod("onTouchEvent", MotionEvent::class.java)
        val compute = pager.getDeclaredMethod("computeScrollHelper")
        installer.hook(PAGER, touch.name, { chain ->
            val view = chain.thisObject as View
            val event = chain.getArg(0) as MotionEvent
            val kind = event.actionMasked
            val eligible = active(view)
            if (kind == MotionEvent.ACTION_DOWN) {
                activeDrags.remove(view)
                if (eligible) snapStates.remove(scroller.get(view))
            }
            if (kind == MotionEvent.ACTION_MOVE && eligible && isDragging.invoke(view) == true) {
                activeDrags.getOrPut(view) { Drag() }
            }
            val releasing = (kind == MotionEvent.ACTION_UP || kind == MotionEvent.ACTION_CANCEL) &&
                eligible && isDragging.invoke(view) == true
            val velocity = if (releasing && kind == MotionEvent.ACTION_UP) releaseVelocity(view, event) else 0f
            val result = chain.proceed()
            if (kind == MotionEvent.ACTION_CANCEL || kind == MotionEvent.ACTION_UP) activeDrags.remove(view)
            if (releasing && active(view)) {
                try {
                    startSnap(view, velocity)
                } catch (error: ReflectiveOperationException) {
                    Log.w(TAG, "Cannot start stacked recents snap", error)
                }
            }
            result
        }, MotionEvent::class.java)

        val intType = Int::class.javaPrimitiveType!!
        val getFinalDelta = recents.getDeclaredMethod("getFinalDelta", intType)
        installer.hook(recents.name, getFinalDelta.name, { chain ->
            val view = chain.thisObject as ViewGroup
            val delta = chain.proceed() as Int
            val drag = activeDrags[view] ?: return@hook delta
            if (!active(view) || delta == 0) return@hook delta
            val firstPages = firstTwoTaskScrolls(view) ?: return@hook delta
            val direction = if (firstPages.second > firstPages.first) 1 else -1
            val stackOffset = (view.scrollX - firstPages.first) * direction
            val gain = StackedRecentsTiming.stackDragGain(stackOffset, view.width)
            val scaled = delta * gain + drag.remainder
            val rounded = scaled.roundToInt()
            drag.remainder = scaled - rounded
            rounded
        }, intType)
        deoptimize.accept(getFinalDelta)

        installer.hook(scrollerType.name, "computeScrollOffset", { chain ->
            val current = chain.thisObject
            val snap = snapStates[current] ?: return@hook chain.proceed()
            val owner = snap.owner.get()
            if (owner == null || !active(owner) || finished.invoke(current) == true) {
                snapStates.remove(current)
                return@hook chain.proceed()
            }
            val elapsed = AnimationUtils.currentAnimationTimeMillis() - snap.startedAt
            val sample = snap.motion.sample(elapsed / (1000.0 * snap.animationScale))
            if (sample.isDone(1.0, 20.0)) {
                snapStates.remove(current)
                abort.invoke(current)
                Log.d(TAG, "Snap ended in $elapsed ms, target=${snap.target}, frames=${snap.frames}, overshoot=${snap.overshoot}px")
            } else {
                axisPosition.setInt(axisScroller.get(current), snap.positionAt(sample.offset))
            }
            // Let the pager present the final pixel before it commits the new page.
            true
        })

        val abortHook = XposedInterface.Hooker { chain ->
            val current = scroller.get(chain.thisObject)
            val snap = snapStates[current]
            // PagedView normally stops as soon as it sees the target pixel. The spring crosses it.
            val view = chain.thisObject as View
            if (snap?.atDestination == true && view.scrollX == snap.target && isDragging.invoke(view) != true &&
                chain.getArg(0) == false &&
                finished.invoke(current) == false) {
                null
            } else {
                snapStates.remove(current)
                chain.proceed()
            }
        }
        // LauncherRecentsView immediately calls computeScroll() after aborting.
        // Intercept the override before it can re-enter the current scroll frame.
        for (owner in listOf(pager, launcherRecents)) {
            val method = owner.getDeclaredMethod("abortScrollerAnimation", Boolean::class.javaPrimitiveType)
            installer.hook(owner.name, method.name, abortHook, Boolean::class.javaPrimitiveType!!)
            deoptimize.accept(method)
        }
        deoptimize.accept(compute)
        deoptimize.accept(touch)
        deoptimize.accept(pager.getDeclaredMethod("computeScroll"))
        deoptimize.accept(scrollerType.getDeclaredMethod("computeScrollOffset"))
        deoptimize.accept(recents.getDeclaredMethod("onTouchEvent", MotionEvent::class.java))
        deoptimize.accept(recents.getDeclaredMethod("computeScrollHelper"))
        deoptimize.accept(launcherRecents.getDeclaredMethod("onTouchEvent", MotionEvent::class.java))
    }

    private fun releaseVelocity(view: View, event: MotionEvent): Float {
        val tracker = touchTracker.get(view) as? VelocityTracker ?: return 0f
        if (event.findPointerIndex(activePointer.getInt(view)) < 0) return 0f
        tracker.computeCurrentVelocity(1000)
        return -tracker.getXVelocity(activePointer.getInt(view))
    }

    private fun firstTwoTaskScrolls(view: ViewGroup): Pair<Int, Int>? {
        var first: Int? = null
        for (index in 0 until view.childCount) {
            if (!taskView.isInstance(view.getChildAt(index))) continue
            val scroll = getPageScroll.invoke(view, index) as Int
            if (first == null) first = scroll
            else if (scroll != first) return first to scroll
        }
        return null
    }

    private fun startSnap(view: View, velocity: Float) {
        val current = scroller.get(view)
        snapStates.remove(current)
        val animationScale = ValueAnimator.getDurationScale()
        if (animationScale <= 0f) return

        val minimum = minScroll.getInt(view)
        val maximum = maxScroll.getInt(view)
        if (minimum >= maximum) return
        val origin = view.scrollX
        val projected = StackedRecentsTiming.projectedScroll(origin, velocity.toDouble())
        val group = view as ViewGroup
        var page = -1
        var destination = origin
        var closest = Double.POSITIVE_INFINITY
        for (index in 0 until group.childCount) {
            if (!taskView.isInstance(group.getChildAt(index))) continue
            val scroll = getPageScroll.invoke(view, index) as Int
            if (scroll !in minimum..maximum) continue
            val distance = abs(scroll - projected)
            if (distance < closest) {
                closest = distance
                destination = scroll
                page = index
            }
        }
        if (page < 0) return
        val delta = destination - origin
        if (delta == 0) {
            abort.invoke(current)
            nextPage.setInt(view, page)
            view.postInvalidateOnAnimation()
            return
        }

        val motion = StackedRecentsTiming.stackSnap(delta.toDouble(), velocity.toDouble() * animationScale)
        pageTransition.invoke(view)
        abort.invoke(current)
        // Pager bookkeeping uses this duration. The simulation ends on its tolerances.
        val duration = (motion.settleMillis(1.0, 20.0, 1.0) * animationScale).roundToInt().coerceAtLeast(1)
        start.invoke(current, origin, 0, delta, 0, duration)
        nextPage.setInt(view, page)
        snapStates[current] = Snap(view, destination, minimum, maximum, motion, animationScale)
        Log.d(TAG, "Snap page ${currentPage.invoke(view)} → $page, $origin → $destination, projected=${projected.roundToInt()}, duration=$duration ms")
        view.postInvalidateOnAnimation()
    }

    private class Snap(
        view: View,
        val target: Int,
        private val minimum: Int,
        private val maximum: Int,
        val motion: StackedRecentsTiming.Spring.Motion,
        val animationScale: Float,
    ) {
        val owner = java.lang.ref.WeakReference(view)
        val startedAt = AnimationUtils.currentAnimationTimeMillis()
        private val direction = if (target >= view.scrollX) 1 else -1
        var atDestination = false
            private set
        var frames = 0
            private set
        var overshoot = 0
            private set

        fun positionAt(offset: Double): Int {
            val position = (target + offset).coerceIn(minimum.toDouble(), maximum.toDouble()).roundToInt()
            atDestination = position == target
            frames++
            overshoot = maxOf(overshoot, direction * (position - target))
            return position
        }
    }

    private fun java.lang.reflect.Field.access() = apply { isAccessible = true }

    private companion object {
        const val PAGER = "com.android.launcher3.PagedView"
        const val TAG = "FlymeRecentsMotion"
    }
}
