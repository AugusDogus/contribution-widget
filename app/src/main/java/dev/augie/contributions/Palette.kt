package dev.augie.contributions

/** augie.gg's tokens (src/styles/globals.css, src/lib/activity.ts), as ARGB ints. */
object Palette {
    const val ACCENT = 0xFF8FE3F0.toInt()
    const val FG_3 = 0x82EEF4F6.toInt()
    const val PROGRESS = 0xFFF2C94C.toInt()

    /** A ripple's hot edge, a touch cool like the accent. */
    const val HOT = 0xFFF4FDFF.toInt()

    /** The empty track's faint dots. */
    const val TRACK_DOT = 0x26FFFFFF

    /** Track dots where a sonar ring passes. */
    const val SONAR_DOT = 0xC0FFFFFF.toInt()

    /** Per-channel blend of ARGB [from] toward [to] by [t] (0..1), alpha included. */
    fun mix(from: Int, to: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun channel(shift: Int): Int {
            val a = (from ushr shift) and 0xFF
            val b = (to ushr shift) and 0xFF
            return (a + (b - a) * k).toInt() and 0xFF
        }
        return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    /** [color] with its alpha raised to at least [floor] (0..1). */
    fun atLeastAlpha(color: Int, floor: Float): Int {
        val alpha = maxOf((color ushr 24) and 0xFF, (floor.coerceIn(0f, 1f) * 255).toInt())
        return (alpha shl 24) or (color and 0xFFFFFF)
    }

    /** [color] with its alpha scaled by [factor] (0..1). */
    fun withAlpha(color: Int, factor: Float): Int {
        val alpha = (((color ushr 24) and 0xFF) * factor.coerceIn(0f, 1f)).toInt()
        return (alpha shl 24) or (color and 0xFFFFFF)
    }

    /** The accent at 24%, 46%, 72% and 100%, over a faint blank. */
    fun cell(shade: Shade): Int = when (shade) {
        Shade.None -> 0x14FFFFFF
        Shade.First -> 0x3D8FE3F0
        Shade.Second -> 0x758FE3F0
        Shade.Third -> 0xB88FE3F0.toInt()
        Shade.Fourth -> ACCENT
    }
}
