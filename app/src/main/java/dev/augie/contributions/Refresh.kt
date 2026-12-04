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

    /** With a [tap], plays the ripple from it while fetching: someone is watching. */
    fun now(context: Context, tap: TapPoint? = null) {
        val input = if (tap == null) workDataOf() else workDataOf(RefreshWorker.KEY_TAP_X to tap.x, RefreshWorker.KEY_TAP_Y to tap.y)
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
        val sync = FutureTask { Sync.refresh(store.history(), LocalDate.now(), GitHub::year) }
        Thread(sync, "contributions-sync").start()
        val tap = if (inputData.hasKeyWithValueOfType(KEY_TAP_X, java.lang.Float::class.java)) {
            TapPoint(inputData.getFloat(KEY_TAP_X, 0.5f), inputData.getFloat(KEY_TAP_Y, 0.5f))
        } else {
            null
        }
        if (tap != null) wipeWhile(sync, tap)
        when (val result = sync.get()) {
            is SyncResult.Synced -> store.saveSuccess(result.history, Instant.now())
            is SyncResult.Failed -> store.saveFailure(result.reason)
        }
        // Redraw either way: the date may have rolled over even if GitHub is unreachable.
        if (tap != null) reveal(tap)
        ContributionWidget.renderAll(applicationContext)
        return Result.success()
    }

    /** Ripples the old grid away from [tap], then pulses sonar from it until [sync] finishes. */
    private fun wipeWhile(sync: FutureTask<*>, tap: TapPoint) {
        for (f in 1..WIPE_FRAMES) frame(Scene.Wiping(tap, f / WIPE_FRAMES.toFloat()))
        val start = SystemClock.uptimeMillis()
        while (!sync.isDone && SystemClock.uptimeMillis() - start < MAX_WAIT_MS) {
            frame(Scene.Waiting(tap, SystemClock.uptimeMillis() - start), WAIT_FRAME_MS)
        }
    }

    /** Ripples the fresh grid in from [tap]; the caller draws the final resting frame. */
    private fun reveal(tap: TapPoint) {
        for (f in 0 until REVEAL_FRAMES) frame(Scene.Revealing(tap, f / REVEAL_FRAMES.toFloat()))
    }

    /** Draws [scene] and holds it until [holdMs] after the draw began, so slow draws don't stretch the ripple. */
    private fun frame(scene: Scene, holdMs: Long = FRAME_MS) {
        val start = SystemClock.uptimeMillis()
        ContributionWidget.renderAll(applicationContext, scene)
        SystemClock.sleep((holdMs - (SystemClock.uptimeMillis() - start)).coerceAtLeast(0L))
    }

    companion object {
        const val KEY_TAP_X = "tapX"
        const val KEY_TAP_Y = "tapY"

        private const val FRAME_MS = 55L
        private const val WAIT_FRAME_MS = 80L
        private const val WIPE_FRAMES = 9
        private const val REVEAL_FRAMES = 18
        /** Past this the fetch is probably timing out; stop animating and just wait. */
        private const val MAX_WAIT_MS = 12_000L
    }
}
