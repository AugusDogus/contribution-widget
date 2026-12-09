package dev.augie.contributions

import android.content.Context

/**
 * The launcher's limit on bitmap bytes in one widget update. Android doesn't
 * expose it, and it isn't reliably 1.5 screens at the current resolution: a
 * Pixel 8 Pro on Android 17 allowed 13,571,712 bytes, 1.5 screens of its
 * 1008x2244 mode, while running at 1344x2992. So it starts as a cautious
 * guess and is learned from the first update Android rejects, then kept.
 */
sealed interface BitmapCap {
    val bytes: Double

    /** How much of the cap a strip may fill. */
    val usable: Double

    data class Guessed(override val bytes: Double) : BitmapCap {
        override val usable get() = bytes * 0.5
    }

    data class Learned(override val bytes: Double) : BitmapCap {
        override val usable get() = bytes * 0.85
    }

    companion object {
        private const val KEY = "learnedBitmapCap"
        private val reportedMax = Regex("""exceeds maximum bitmap memory usage \(used: \d+, max: (\d+)\)""")

        fun of(context: Context): BitmapCap {
            val learned = prefs(context).getLong(KEY, 0L)
            if (learned > 0) return Learned(learned.toDouble())
            val metrics = context.resources.displayMetrics
            return Guessed(6.0 * metrics.widthPixels * metrics.heightPixels)
        }

        /** The cap Android reported in a rejection, or null if [message] isn't one. */
        fun parse(message: String?): Long? = message?.let { reportedMax.find(it)?.groupValues?.get(1)?.toLongOrNull() }

        /** Keeps the cap from a rejection; returns whether [message] was one. */
        fun learn(context: Context, message: String?): Boolean {
            val max = parse(message) ?: return false
            prefs(context).edit().putLong(KEY, max).apply()
            return true
        }

        private fun prefs(context: Context) = context.getSharedPreferences("bitmap-cap", Context.MODE_PRIVATE)
    }
}
