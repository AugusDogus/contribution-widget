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

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<RefreshWorker>(30, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** [animate] plays the dither while fetching: for taps, where someone is watching. */
    fun now(context: Context, animate: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<RefreshWorker>()
            .setInputData(workDataOf(RefreshWorker.KEY_ANIMATE to animate))
            .build()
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
        val sync = FutureTask { Sync.refresh(store.history(), LocalDate.now(), GitHub::year) }
        Thread(sync, "contributions-sync").start()
        val animate = inputData.getBoolean(KEY_ANIMATE, false)
        val shift = if (animate) dissolveWhile(sync) else 0
        when (val result = sync.get()) {
            is SyncResult.Synced -> store.saveSuccess(result.history, Instant.now())
            is SyncResult.Failed -> store.saveFailure(result.reason)
        }
        // Redraw either way: the date may have rolled over even if GitHub is unreachable.
        if (animate) reveal(shift)
        ContributionWidget.renderAll(applicationContext)
        return Result.success()
    }

    /** Dithers the old grid out, then crawls the pattern until [sync] finishes. Returns the final shift. */
    private fun dissolveWhile(sync: FutureTask<*>): Int {
        for (coverage in OUT) frame(Dither(coverage, 0))
        var shift = 0
        val deadline = SystemClock.uptimeMillis() + MAX_CRAWL_MS
        while (!sync.isDone && SystemClock.uptimeMillis() < deadline) {
            frame(Dither(FLOOR, ++shift), CRAWL_FRAME_MS)
        }
        return shift
    }

    /** Dithers the fresh grid in from the crawl's pattern; the caller draws the final full frame. */
    private fun reveal(shift: Int) {
        for (coverage in IN) frame(Dither(coverage, shift))
    }

    private fun frame(dither: Dither, holdMs: Long = FRAME_MS) {
        ContributionWidget.renderAll(applicationContext, dither)
        SystemClock.sleep(holdMs)
    }

    companion object {
        const val KEY_ANIMATE = "animate"

        private const val FRAME_MS = 55L
        private const val CRAWL_FRAME_MS = 110L
        /** Past this the fetch is probably timing out; stop animating and just wait. */
        private const val MAX_CRAWL_MS = 12_000L
        private const val FLOOR = 0.3f
        private val OUT = floatArrayOf(0.8f, 0.6f, 0.45f, FLOOR)
        private val IN = floatArrayOf(0.45f, 0.6f, 0.75f, 0.9f)
    }
}
