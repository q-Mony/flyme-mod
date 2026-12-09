package dev.rikumi.flymemod

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

internal object StackedRecentsTiming {
    // App-surface handoff in Flyme.
    const val HANDOFF_MS = 80L

    // libapp.so e4ec58, called by the normal stack physics at 157b080/157b584.
    private val stackSpring = Spring(0.5, 100.0, 15.556349186104047)
    // FrictionSimulation takes log(exp(-4.2)) from _kStackFlingFriction at 0x157b700.
    private const val STACK_FRICTION_LOG = -4.2
    // CLOSE_TO_RECENTS (type 3), standard phone path at 167f358–167f470.
    private const val ELEGANT_GESTURE_SPEED = 1.0
    private val appCenterX = folmeSpring(dampingRatio = 1.1, responseSeconds = 0.30).motion(-1.0, 0.0)
    private val appCenterYAndSize = folmeSpring(dampingRatio = 1.1, responseSeconds = 0.35).motion(-1.0, 0.0)

    fun stackSnap(distance: Double, releaseVelocity: Double): Spring.Motion =
        stackSpring.motion(-distance, 2.0 * releaseVelocity)

    fun projectedScroll(position: Int, releaseVelocity: Double): Double =
        position - 2.0 * releaseVelocity / STACK_FRICTION_LOG

    // StackCenterSnapScrollPhysics._calculateSpeeder at 0xe5aba0.
    fun stackDragGain(stackOffset: Int, viewportWidth: Int): Double {
        if (stackOffset <= 0 || viewportWidth <= 0) return 2.0
        val screenFraction = (stackOffset.toDouble() / viewportWidth).coerceIn(0.0, 1.0)
        return 1.25 * (1.8 - 0.6 * screenFraction)
    }

    @JvmStatic
    fun entryDuration(centerXDistanceDp: Double, centerYOrSizeDistanceDp: Double): Long {
        return maxOf(
            appCenterX.settleMillis(0.075, 1.25, centerXDistanceDp),
            appCenterYAndSize.settleMillis(0.075, 1.25, centerYOrSizeDistanceDp),
        )
    }

    @JvmStatic
    fun entryCenterXProgress(fraction: Float, durationMs: Long): Float =
        appProgress(appCenterX, fraction, durationMs)

    @JvmStatic
    fun entryCenterYAndSizeProgress(fraction: Float, durationMs: Long): Float =
        appProgress(appCenterYAndSize, fraction, durationMs)

    private fun appProgress(motion: Spring.Motion, fraction: Float, durationMs: Long): Float {
        if (fraction >= 1f) return 1f
        return (1.0 + motion.sample(fraction.toDouble() * durationMs / 1000.0).offset).toFloat()
    }

    private fun folmeSpring(dampingRatio: Double, responseSeconds: Double): Spring {
        val frequency = 2.0 * PI / (responseSeconds * ELEGANT_GESTURE_SPEED)
        return Spring(1.0, frequency * frequency, 2.0 * dampingRatio * frequency)
    }

    class Spring(mass: Double, stiffness: Double, damping: Double) {
        private val decay = damping / (2.0 * mass)
        private val discriminant = stiffness / mass - decay * decay

        fun motion(offset: Double, velocity: Double): Motion {
            val frequency = sqrt(abs(discriminant))
            return when {
                discriminant > 0.0 -> {
                    val sine = (velocity + decay * offset) / frequency
                    Motion { seconds ->
                        val phase = frequency * seconds
                        val wave = offset * cos(phase) + sine * sin(phase)
                        val derivative = frequency * (sine * cos(phase) - offset * sin(phase))
                        val envelope = exp(-decay * seconds)
                        Sample(envelope * wave, envelope * (derivative - decay * wave))
                    }
                }
                discriminant < 0.0 -> {
                    val slow = -decay + frequency
                    val fast = -decay - frequency
                    val slowWeight = (velocity - fast * offset) / (slow - fast)
                    val fastWeight = offset - slowWeight
                    Motion { seconds ->
                        val a = slowWeight * exp(slow * seconds)
                        val b = fastWeight * exp(fast * seconds)
                        Sample(a + b, slow * a + fast * b)
                    }
                }
                else -> {
                    val slope = velocity + decay * offset
                    Motion { seconds ->
                        val wave = offset + slope * seconds
                        val envelope = exp(-decay * seconds)
                        Sample(envelope * wave, envelope * (slope - decay * wave))
                    }
                }
            }
        }

        class Motion(val sample: (Double) -> Sample) {
            fun settleMillis(distanceTolerance: Double, velocityTolerance: Double, amplitude: Double): Long {
                if (amplitude == 0.0) return 1L
                for (ms in 1L..3000L) {
                    if (sample(ms / 1000.0).isDone(distanceTolerance / amplitude, velocityTolerance / amplitude)) return ms
                }
                return 3000L
            }
        }

        data class Sample(val offset: Double, val velocity: Double) {
            fun isDone(distanceTolerance: Double, velocityTolerance: Double): Boolean =
                abs(offset) < distanceTolerance && abs(velocity) < velocityTolerance
        }
    }
}
