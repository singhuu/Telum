package dev.telum.launcher

import kotlin.math.roundToInt

/**
 * Pure 16:9 screen-fit and legibility-scrim geometry for cached artist photos. Keeps every photo
 * within 1920 x 1080 and matches HomeView's 960 x 540 layout grid (`photoTop` = `px(130f)`).
 */
internal data class PhotoFit(
    val cropLeft: Int,
    val cropTop: Int,
    val cropRight: Int,
    val cropBottom: Int,
    val width: Int,
    val height: Int,
) {
    fun matchesSource(srcWidth: Int, srcHeight: Int): Boolean =
        cropLeft == 0 && cropTop == 0 && cropRight == srcWidth && cropBottom == srcHeight &&
            width == srcWidth && height == srcHeight

    /** Matches HomeView's `px(130f)` (`130 / 960` of screen width, `130 / 540` of 16:9 height). */
    val topScrimHeight: Float
        get() = width * (TOP_SCRIM_UNITS / HOME_LAYOUT_WIDTH)

    val leftScrimWidth: Float
        get() = width * 0.65f

    val bottomScrimTop: Float
        get() = height * 0.4f

    companion object {
        const val MAX_WIDTH = 1920
        const val MAX_HEIGHT = 1080
        const val HOME_LAYOUT_WIDTH = 960f
        const val TOP_SCRIM_UNITS = 130f

        fun of(srcWidth: Int, srcHeight: Int, maxWidth: Int = MAX_WIDTH, maxHeight: Int = MAX_HEIGHT): PhotoFit {
            require(srcWidth > 0 && srcHeight > 0 && maxWidth > 0 && maxHeight > 0)
            val srcW = srcWidth.toLong()
            val srcH = srcHeight.toLong()
            val maxW = maxWidth.toLong()
            val maxH = maxHeight.toLong()
            val cropL: Int
            val cropT: Int
            val cropW: Int
            val cropH: Int
            when {
                srcW * maxH > srcH * maxW -> {
                    cropW = ((srcH * maxW) / maxH).toInt().coerceIn(1, srcWidth)
                    cropH = srcHeight
                    cropL = (srcWidth - cropW) / 2
                    cropT = 0
                }
                srcW * maxH < srcH * maxW -> {
                    cropW = srcWidth
                    cropH = ((srcW * maxH) / maxW).toInt().coerceIn(1, srcHeight)
                    cropL = 0
                    cropT = (srcHeight - cropH) / 2
                }
                else -> {
                    cropW = srcWidth
                    cropH = srcHeight
                    cropL = 0
                    cropT = 0
                }
            }
            val scale = minOf(1f, maxWidth.toFloat() / cropW, maxHeight.toFloat() / cropH)
            val outW = (cropW * scale).roundToInt().coerceIn(1, maxWidth)
            val outH = (cropH * scale).roundToInt().coerceIn(1, maxHeight)
            return PhotoFit(cropL, cropT, cropL + cropW, cropT + cropH, outW, outH)
        }
    }
}

/**
 * Two-slot cross-fade for full-screen music artwork. Turning back to [previous] mid-fade carries on
 * from its current opacity without jumping, and [previous] is cleared once [fade] settles.
 */
internal class PhotoCrossfade<T : Any> {
    var current: T? = null
        private set
    var previous: T? = null
        private set
    val fade = Spring(1f, 90f, 1f)

    fun update(target: T?, dt: Float, fullMotion: Boolean): Boolean {
        if (target !== current) {
            val f = fade.value.coerceIn(0f, 1f)
            if (target === previous) {
                previous = current
                fade.snap(1f - f)
            } else {
                if (f >= 0.5f) previous = current
                fade.snap(0f)
            }
            current = target
            if (current != null || previous != null) {
                fade.tune(if (fullMotion) 90f else 400f, 1f)
                fade.target = 1f
            } else {
                fade.snap(1f)
            }
        }
        val busy = fade.step(dt)
        if (!busy && fade.value > 0.999f) previous = null
        return busy
    }

    fun clear() {
        current = null
        previous = null
        fade.snap(1f)
    }
}
