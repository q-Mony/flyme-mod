package dev.rikumi.flymemod

internal object StackedRecentsGeometry {
    private const val LEFT_EFFECT_START = 1.25f
    private const val LEFT_CULL_DISTANCE = 3f

    @Volatile private var nativeAvailable = false

    init {
        try {
            System.loadLibrary("flyme_geometry")
            nativeAvailable = nativeVersion() == 1
        } catch (_: LinkageError) {
            nativeAvailable = false
        }
    }

    @JvmStatic private external fun nativeProject(
        distance: Float,
        size: Float,
        anchor: Float,
        inset: Float,
    ): FloatArray

    @JvmStatic private external fun nativeVersion(): Int

    private fun project(distance: Float, size: Float, anchor: Float, inset: Float): FloatArray {
        if (nativeAvailable) {
            try {
                val result = nativeProject(distance, size, anchor, inset)
                if (result.size >= 5 && result.all(Float::isFinite)) return result
            } catch (_: LinkageError) {
                nativeAvailable = false
            } catch (_: RuntimeException) {
                nativeAvailable = false
            }
        }
        val amount = curve(distance)
        val offset = if (distance < 0f) {
            -(anchor + inset) * amount / (amount + 3f)
        } else {
            size * .425f * distance * (1f + amount)
        }
        val fade = if (distance < -LEFT_EFFECT_START) curve(distance + LEFT_EFFECT_START) else 0f
        val opacity = if (distance < -LEFT_EFFECT_START) maxOf(.25f, 1f - .28f * fade) else 1f
        val visibilityProgress =
            ((distance + LEFT_CULL_DISTANCE) / (LEFT_CULL_DISTANCE - LEFT_EFFECT_START))
                .coerceIn(0f, 1f)
        val visibility =
            visibilityProgress * visibilityProgress * (3f - 2f * visibilityProgress)
        val titleProgress = (distance + 1.5f).coerceIn(0f, 1f)
        val title = titleProgress * titleProgress * (3f - 2f * titleProgress)
        val blur = if (distance < -LEFT_EFFECT_START) minOf(6f, 3f * fade) else 0f
        return floatArrayOf(1f, offset, opacity * visibility, title, blur)
    }

    @JvmStatic
    fun curve(distance: Float): Float = if (distance.isFinite()) {
        kotlin.math.ln1p(kotlin.math.abs(distance)) / kotlin.math.ln(2f)
    } else {
        0f
    }

    @JvmStatic
    fun offset(distance: Float, cardWidth: Float, anchor: Float, edgeInset: Float): Float =
        project(distance, cardWidth, anchor, edgeInset)[1]

    @JvmStatic
    fun scale(@Suppress("UNUSED_PARAMETER") distance: Float): Float = 1f

    @JvmStatic
    fun entryScale(
        nativeScale: Float,
        @Suppress("UNUSED_PARAMETER") startScale: Float,
        stackScale: Float,
        progress: Float,
        fullscreenStrength: Float,
    ): Float = nativeScale +
        (stackScale - nativeScale) * progress.coerceIn(0f, 1f) *
        fullscreenStrength.coerceIn(0f, 1f)

    @JvmStatic
    fun translationForCenter(
        center: Float,
        origin: Float,
        scroll: Int,
        size: Float,
        pivot: Float,
        scale: Float,
    ): Float = center - (origin - scroll + pivot + (size * .5f - pivot) * scale)

    @JvmStatic
    fun alpha(distance: Float): Float = if (distance < -LEFT_EFFECT_START) {
        maxOf(.25f, 1f - .28f * curve(distance + LEFT_EFFECT_START))
    } else {
        1f
    }

    @JvmStatic
    fun leftEdgeVisibility(distance: Float): Float =
        project(distance, 1f, 1f, 0f)[2] /
            if (distance < -LEFT_EFFECT_START) {
                maxOf(.25f, 1f - .28f * curve(distance + LEFT_EFFECT_START))
            } else {
                1f
            }

    @JvmStatic
    fun blurDp(distance: Float): Float = project(distance, 1f, 1f, 0f)[4]

    @JvmStatic
    fun titleVisibility(distance: Float): Float = project(distance, 1f, 1f, 0f)[3]

    @JvmStatic
    fun previousPage(running: Int, next: Int, count: Int): Int =
        if (running >= 0 && next == running && running + 1 < count) running + 1 else -1

    @JvmStatic
    fun dismissFocus(current: Int, removed: Int, count: Int): Int {
        if (count <= 1 || removed !in 0 until count) return -1
        val bounded = current.coerceIn(0, count - 1)
        return if (bounded != removed) bounded else if (removed == count - 1) removed - 1 else removed + 1
    }

    class Projection {
        private var valid = false
        private var distance = 0f
        private var size = 0f
        private var anchor = 0f
        private var inset = 0f
        @JvmField var scale = 1f
        @JvmField var offset = 0f
        @JvmField var opacity = 1f
        @JvmField var title = 1f
        @JvmField var blur = 0f

        fun update(distance: Float, size: Float, anchor: Float, inset: Float): Boolean {
            if (valid && this.distance == distance && this.size == size &&
                this.anchor == anchor && this.inset == inset
            ) {
                return false
            }
            this.distance = distance
            this.size = size
            this.anchor = anchor
            this.inset = inset
            val result = project(distance, size, anchor, inset)
            scale = result[0]
            offset = result[1]
            opacity = result[2]
            title = result[3]
            blur = result[4]
            valid = true
            return true
        }
    }
}
