package dev.augie.contributions

import android.content.Context
import android.os.Process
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
     * watching. [wipeFrom] skips wipe frames already on screen, which end at
     * [wipeDueAt] (elapsed realtime); [log] carries the tap's timings on into
     * the worker's.
     */
    fun now(context: Context, tap: TapPoint? = null, wipeFrom: Int = 0, wipeDueAt: Long = 0L, log: AnimationLog? = null) {
        val input = if (tap == null) {
            workDataOf()
        } else {
            workDataOf(
                RefreshWorker.KEY_TAP_X to tap.x,
                RefreshWorker.KEY_TAP_Y to tap.y,
                RefreshWorker.KEY_WIPE_FROM to wipeFrom,
                RefreshWorker.KEY_WIPE_DUE_AT to wipeDueAt,
                RefreshWorker.KEY_TAPPED_AT to (log?.tappedAt ?: SystemClock.elapsedRealtime()),
                RefreshWorker.KEY_LOG to (log?.toString() ?: ""),
            )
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
        if (tap == null) {
            save(store, sync.get())
            ContributionWidget.renderAll(applicationContext)
            return Result.success()
        }

        val log = AnimationLog(inputData.getLong(KEY_TAPPED_AT, SystemClock.elapsedRealtime()), inputData.getString(KEY_LOG) ?: "")
        log.mark("worker started")
        // WorkManager runs at background priority; frames that arrive late are what stutter, so draw at display priority.
        val priority = Process.getThreadPriority(Process.myTid())
        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        try {
            // Nothing on screen to wipe on a first load: go straight to the sonar.
            if (store.history().earliest != null) {
                val remaining = Refresh.wipe(tap).drop(inputData.getInt(KEY_WIPE_FROM, 0))
                playOnce("wipe", remaining, log, firstDueAt = inputData.getLong(KEY_WIPE_DUE_AT, 0L))
            }
            waitWhile(sync, tap, log)
            save(store, sync.get())
            log.mark("data saved")
            playOnce("reveal", List(REVEAL_FRAMES) { Scene.Revealing(tap, it / REVEAL_FRAMES.toFloat()) }, log)
            ContributionWidget.renderAll(applicationContext)
            log.mark("rest")
        } finally {
            Process.setThreadPriority(priority)
            log.save(applicationContext)
        }
        return Result.success()
    }

    private fun save(store: Store, result: SyncResult) = when (result) {
        is SyncResult.Synced -> store.saveSuccess(result.history, Instant.now())
        is SyncResult.Failed -> store.saveFailure(result.reason)
    }

    /** Lets sonar loop from [tap] until [sync] finishes. */
    private fun waitWhile(sync: FutureTask<*>, tap: TapPoint, log: AnimationLog) {
        if (sync.isDone) return
        // One looping strip: the launcher replays it on its own until the next update.
        val loop = SONAR_FRAMES.coerceAtMost(ContributionWidget.stripCapacity(applicationContext))
        val period = Ripple.SONAR_PERIOD_MS
        val sonar = List(loop) { Scene.Waiting(tap, it * period / loop) }
        ContributionWidget.prepareAll(applicationContext, ContributionWidget.Motion.Strip(sonar, (period / loop).toInt(), hold = 0))
            .also { log.mark("sonar drawn ($loop frames)") }
            .publish()
        log.mark("sonar sent")
        val start = SystemClock.uptimeMillis()
        while (!sync.isDone && SystemClock.uptimeMillis() - start < MAX_WAIT_MS) SystemClock.sleep(POLL_MS)
        // Still waiting: stop the loop rather than spin the launcher until a slow fetch gives up.
        if (!sync.isDone) ContributionWidget.renderAll(applicationContext, ContributionWidget.Motion.Still(sonar.first()))
        log.mark("fetch ${if (sync.isDone) "done" else "still running"}")
    }

    /**
     * Plays [scenes] once at [Refresh.FRAME_MS] apiece, as back-to-back
     * strips. The first strip is short so motion starts at once; later ones are
     * as long as the launcher's bitmap cap allows. Each strip is drawn while
     * the one before it plays and sent the moment that one ends, so a slow
     * draw only matters if it outlasts a whole strip.
     */
    private fun playOnce(phase: String, scenes: List<Scene>, log: AnimationLog, firstDueAt: Long = 0L) {
        if (scenes.isEmpty()) return
        val capacity = ContributionWidget.stripCapacity(applicationContext)
        val strips = buildList {
            var rest = scenes
            var size = FIRST_STRIP.coerceAtMost(capacity)
            while (rest.isNotEmpty()) {
                add(rest.take(size))
                rest = rest.drop(size)
                size = capacity
            }
        }
        // Elapsed realtime throughout, so a due time handed over from the tap means the same thing here.
        var dueAt = maxOf(firstDueAt, SystemClock.elapsedRealtime())
        var next = draw(strips.first())
        strips.forEachIndexed { i, strip ->
            val (prepared, drawMs) = next
            val wait = dueAt - SystemClock.elapsedRealtime()
            if (wait > 0) SystemClock.sleep(wait)
            val sentAt = SystemClock.elapsedRealtime()
            prepared.publish()
            val sendMs = SystemClock.elapsedRealtime() - sentAt
            log.mark("$phase strip ${i + 1}/${strips.size}: ${strip.size} frames, drawn in ${drawMs}ms, sent ${sentAt - dueAt}ms late in ${sendMs}ms")
            dueAt = sentAt + strip.size * Refresh.FRAME_MS
            strips.getOrNull(i + 1)?.let { next = draw(it) }
        }
        // Let the last strip finish before whatever comes next replaces it.
        val wait = dueAt - SystemClock.elapsedRealtime()
        if (wait > 0) SystemClock.sleep(wait)
    }

    private fun draw(strip: List<Scene>): Pair<ContributionWidget.Prepared, Long> {
        val start = SystemClock.uptimeMillis()
        val prepared = ContributionWidget.prepareAll(
            applicationContext,
            ContributionWidget.Motion.Strip(strip, Refresh.FRAME_MS, Refresh.HOLD_FRAMES),
        )
        return prepared to SystemClock.uptimeMillis() - start
    }

    companion object {
        const val KEY_TAP_X = "tapX"
        const val KEY_TAP_Y = "tapY"
        const val KEY_WIPE_FROM = "wipeFrom"
        const val KEY_WIPE_DUE_AT = "wipeDueAt"
        const val KEY_TAPPED_AT = "tappedAt"
        const val KEY_LOG = "log"

        private const val REVEAL_FRAMES = 30
        private const val SONAR_FRAMES = 16
        private const val FIRST_STRIP = 6
        private const val POLL_MS = 50L
        /** Past this the fetch is probably timing out; stop animating and just wait. */
        private const val MAX_WAIT_MS = 12_000L
    }
}
