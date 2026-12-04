package dev.augie.contributions

import android.app.usage.UsageStatsManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display

/**
 * Timings from the last tap animation, shown on the setup screen so stutter
 * on a phone nobody can attach a debugger to can still be measured. Times are
 * milliseconds since the tap reached the app.
 */
class AnimationLog(val tappedAt: Long, initial: String = "") {
    private val text = StringBuilder(initial)

    /** Safe from any thread: fetches mark from their own. */
    @Synchronized
    fun mark(event: String) {
        text.append("+").append(SystemClock.elapsedRealtime() - tappedAt).append("ms ").append(event).append('\n')
    }

    @Synchronized
    override fun toString() = text.toString()

    fun save(context: Context) {
        prefs(context).edit().putString(KEY_LAST, header(context) + toString()).apply()
    }

    companion object {
        private const val KEY_LAST = "lastAnimation"

        fun last(context: Context): String? = prefs(context).getString(KEY_LAST, null)

        private fun prefs(context: Context) = context.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)

        /** The device conditions that most affect frame timing. */
        private fun header(context: Context): String {
            val power = context.getSystemService(PowerManager::class.java)
            val bucket = context.getSystemService(UsageStatsManager::class.java)?.appStandbyBucket
            val refresh = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate
            return "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
                "battery saver ${if (power?.isPowerSaveMode == true) "on" else "off"}, standby bucket $bucket, " +
                "display ${refresh?.let { "%.0f".format(it) } ?: "?"} Hz, strip capacity ${ContributionWidget.stripCapacity(context)} frames\n"
        }
    }
}
