package dev.augie.contributions

import android.content.Context
import android.os.SystemClock
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * Fetches, caches, and redraws. Every 30 minutes, and on tap. No network
 * constraint: offline runs still redraw (the date may have rolled over) and
 * show that the numbers are stale.
 */
object Refresh {
    private const val PERIODIC = "refresh-periodic"
    private const val NOW = "refresh-now"

    /** Frames in the wipe, at [FRAME_MS] apiece. */
    const val WIPE_FRAMES = 15

    /** The first wipe frames, which the widget pushes itself the moment it's tapped. */
    const val TAP_FRAMES = 3

    /** About 30fps, kept by the launcher's own clock rather than by update round trips. */
    const val FRAME_MS = 33

    /**
     * Times each strip's last frame repeats, as slack for the next strip to
     * land before this one wraps back to its start. Repeats share one bitmap.
     */
    const val HOLD_FRAMES = 8

    fun wipe(tap: TapPoint): List<Scene> = List(WIPE_FRAMES) { Scene.Wiping(tap, (it + 1f) / WIPE_FRAMES) }

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<RefreshWorker>(30, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /**
     * With a [tap], plays the ripple from it while fetching: someone is
     * watching. [wipeFrom] skips wipe frames already on screen.
     */
    fun now(context: Context, tap: TapPoint? = null, wipeFrom: Int = 0) {
        val input = if (tap == null) {
            workDataOf()
        } else {
            workDataOf(RefreshWorker.KEY_TAP_X to tap.x, RefreshWorker.KEY_TAP_Y to tap.y, RefreshWorker.KEY_WIPE_FROM to wipeFrom)
        }
        val request = OneTimeWorkRequestBuilder<RefreshWorker>().setInputData(input).build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, request)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).apply {
            cancelUniqueWork(PERIODIC)
            cancelUniqueWork(NOW)
        }
    }
}

class RefreshWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val store = Store(applicationContext)
        // Before setup there's no one to fetch; the widget shows its setup prompt.
        val login = store.login() ?: run {
            ContributionWidget.renderAll(applicationContext)
            return Result.success()
        }
        val sync = FutureTask { Sync.refresh(store.history(), LocalDate.now()) { GitHub.year(login, it) } }
        Thread(sync, "contributions-sync").start()
        val tap = if (inputData.hasKeyWithValueOfType(KEY_TAP_X, java.lang.Float::class.java)) {
            TapPoint(inputData.getFloat(KEY_TAP_X, 0.5f), inputData.getFloat(KEY_TAP_Y, 0.5f))
        } else {
            null
        }
        when {
            tap == null -> Unit
            // Nothing on screen to wipe yet: go straight to the sonar while the first load runs.
            store.history().earliest == null -> waitWhile(sync, tap)
            else -> {
                playOnce(Refresh.wipe(tap).drop(inputData.getInt(KEY_WIPE_FROM, 0)))
                waitWhile(sync, tap)
            }
        }
        when (val result = sync.get()) {
            is SyncResult.Synced -> store.saveSuccess(result.history, Instant.now())
            is SyncResult.Failed -> store.saveFailure(result.reason)
        }
        // Redraw either way: the date may have rolled over even if GitHub is unreachable.
        if (tap != null) reveal(tap)
        ContributionWidget.renderAll(applicationContext)
        return Result.success()
    }

    /** Lets sonar loop from [tap] until [sync] finishes. */
    private fun waitWhile(sync: FutureTask<*>, tap: TapPoint) {
        if (sync.isDone) return
        // One looping strip: the launcher replays it on its own until the next update.
        val loop = SONAR_FRAMES.coerceAtMost(ContributionWidget.stripCapacity(applicationContext))
        val period = Ripple.SONAR_PERIOD_MS
        val sonar = List(loop) { Scene.Waiting(tap, it * period / loop) }
        ContributionWidget.renderAll(applicationContext, ContributionWidget.Motion.Strip(sonar, (period / loop).toInt(), hold = 0))
        val start = SystemClock.uptimeMillis()
        while (!sync.isDone && SystemClock.uptimeMillis() - start < MAX_WAIT_MS) SystemClock.sleep(POLL_MS)
        // Still waiting: stop the loop rather than spin the launcher until a slow fetch gives up.
        if (!sync.isDone) ContributionWidget.renderAll(applicationContext, ContributionWidget.Motion.Still(sonar.first()))
    }

    /** Ripples the fresh grid in from [tap]; the caller draws the final resting frame. */
    private fun reveal(tap: TapPoint) {
        playOnce(List(REVEAL_FRAMES) { Scene.Revealing(tap, it / REVEAL_FRAMES.toFloat()) })
    }

    /**
     * Plays [scenes] once at [Refresh.FRAME_MS] apiece, as back-to-back
     * strips. The first strip is short so motion starts at once; later ones are
     * as long as the launcher's bitmap cap allows, each drawn while the one
     * before it plays.
     */
    private fun playOnce(scenes: List<Scene>) {
        val capacity = ContributionWidget.stripCapacity(applicationContext)
        var rest = scenes
        var size = FIRST_STRIP.coerceAtMost(capacity)
        while (rest.isNotEmpty()) {
            val strip = rest.take(size)
            rest = rest.drop(size)
            size = capacity
            val start = SystemClock.uptimeMillis()
            ContributionWidget.renderAll(
                applicationContext,
                ContributionWidget.Motion.Strip(strip, Refresh.FRAME_MS, Refresh.HOLD_FRAMES),
            )
            // Drawing the next strip takes about as long as drawing this one did, so start it that much early.
            val drawing = SystemClock.uptimeMillis() - start
            SystemClock.sleep((strip.size * Refresh.FRAME_MS - drawing).coerceAtLeast(0L))
        }
    }

    companion object {
        const val KEY_TAP_X = "tapX"
        const val KEY_TAP_Y = "tapY"
        const val KEY_WIPE_FROM = "wipeFrom"

        private const val REVEAL_FRAMES = 30
        private const val SONAR_FRAMES = 16
        private const val FIRST_STRIP = 6
        private const val POLL_MS = 50L
        /** Past this the fetch is probably timing out; stop animating and just wait. */
        private const val MAX_WAIT_MS = 12_000L
    }
}
