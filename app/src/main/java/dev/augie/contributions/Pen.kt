package dev.augie.contributions

import android.graphics.Canvas
import android.graphics.Paint

/**
 * Where the graph's drawing lands: one full-color canvas, or a frame's two
 * alpha masks, which the launcher tints with the accent and with white.
 *
 * Masks are why an animation fits one update. A full-color frame costs four
 * bytes a pixel against the launcher's bitmap cap; two masks cost two, so a
 * whole wipe or reveal fits one strip, and a strip plays with no hand-offs
 * (each hand-off is a visible hitch). It works because everything the grid
 * draws while animating is the accent, white, or a blend of the two.
 */
sealed interface Pen {
    /** Runs [op] with a paint of [color]; [op] may add flags or a shader, whose alpha the paint's then scales. */
    fun draw(color: Int, op: (Canvas, Paint) -> Unit)

    class Full(private val canvas: Canvas) : Pen {
        private val paint = Paint()

        override fun draw(color: Int, op: (Canvas, Paint) -> Unit) {
            paint.reset()
            paint.color = color
            op(canvas, paint)
        }
    }

    class Masks(private val accent: Canvas, private val white: Canvas) : Pen {
        private val paint = Paint()

        override fun draw(color: Int, op: (Canvas, Paint) -> Unit) {
            val split = split(color)
            for ((canvas, alpha) in listOf(accent to split.accent, white to split.white)) {
                if (alpha <= 0f) continue
                paint.reset()
                paint.color = (alpha * 255f + 0.5f).toInt().coerceIn(0, 255) shl 24
                op(canvas, paint)
            }
        }
    }

    /** A color as the alphas of an accent layer and a white layer drawn over it. */
    data class Split(val accent: Float, val white: Float)

    companion object {
        private const val ACCENT_RED = (Palette.ACCENT shr 16) and 0xFF
        private const val HOT_RED = (Palette.HOT shr 16) and 0xFF

        /**
         * [color] as layer alphas. Its red channel says how far it is from
         * the accent toward white (the accent's red is far below the other
         * tints'), and white over accent composites back to the same color:
         * white alpha a·h and accent alpha a·(1 − h) / (1 − a·h) give alpha a
         * and the blend h of the two.
         */
        fun split(color: Int): Split {
            val alpha = ((color ushr 24) and 0xFF) / 255f
            val red = (color shr 16) and 0xFF
            val toWhite = ((red - ACCENT_RED) / (HOT_RED - ACCENT_RED).toFloat()).coerceIn(0f, 1f)
            val white = alpha * toWhite
            val accent = if (white >= 1f) 0f else alpha * (1f - toWhite) / (1f - white)
            return Split(accent, white)
        }
    }
}
