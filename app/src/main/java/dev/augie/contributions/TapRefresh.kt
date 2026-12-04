package dev.augie.contributions

import android.content.Context
import android.os.Process
import android.os.SystemClock
import java.time.LocalDate
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A tap's refresh: the ripple out from the tap, sonar while GitHub answers,
 * and the reveal. It runs right in the tapped process, from the widget's
 * broadcast kept alive with goAsync, never through WorkManager: with Battery
 * Saver on, a queued job can start seconds late, and a strip left waiting for
 * its successor loops back to its start on screen.
 */
object TapRefresh {
    private const val WIPE_FRAMES = 15
    private const val REVEAL_FRAMES = 30
    private const val SONAR_FRAMES = 16

    /** Sonar frames the wipe's last strip plays after the wipe itself, covering the hand-off to what follows. */
    private const val SONAR_TAIL_FRAMES = 8

    /** About 30fps, kept by the launcher's own clock rather than by update round trips. */
    private const val FRAME_MS = 33

    /**
     * Times each strip's last frame repeats, as slack for the next strip to
     * land before this one wraps back to its start. Repeats share one bitmap.
     */
    private const val HOLD_FRAMES = 8

    /** Strip sizes before the bitmap cap takes over: tiny first, so the first frame lands at once. */
    private val RAMP = listOf(3, 6)

    private const val POLL_MS = 50L

    /**
     * Past this GitHub is probably timing out; stop animating and leave the
     * fetch to a job. Kept under the minute a background broadcast may run,
     * since that job may itself start late; sonar loops on its own meanwhile.
     */
    private const val MAX_WAIT_MS = 40_000L

    private val running = AtomicBoolean(false)

    /**
     * Starts on its own thread and calls [done] when the broadcast may finish.
     * A tap while one is already playing is ignored: that refresh is under way.
     */
    fun start(context: Context, tap: TapPoint, log: AnimationLog, done: () -> Unit) {
        if (!running.compareAndSet(false, true)) {
            done()
            return
        }
        Thread({
            // Frames are due on the launcher's clock; background priority can strand them on slow cores.
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            try {
                run(context, tap, log)
            } finally {
                running.set(false)
                log.save(context)
                done()
            }
        }, "tap-refresh").start()
    }

    private fun run(context: Context, tap: TapPoint, log: AnimationLog) {
        log.mark("animation thread started")
        val store = Store(context)
        val login = store.login() ?: run {
            ContributionWidget.renderAll(context)
            return
        }
        val sync = FutureTask {
            Sync.refresh(store.history(), LocalDate.now()) { year ->
                GitHub.year(login, year).also { log.mark("fetched $year: ${it.javaClass.simpleName}") }
            }
        }
        Thread(sync, "contributions-sync").start()

        // Nothing on screen to wipe on a first load: go straight to the sonar.
        if (store.history().earliest != null) {
            // The wipe trails into sonar: if the reveal or sonar strip lands late, the pulse has already begun.
            val tail = List(SONAR_TAIL_FRAMES) { Scene.Waiting(tap, it * FRAME_MS.toLong()) }
            playOnce(context, "wipe", List(WIPE_FRAMES) { Scene.Wiping(tap, (it + 1f) / WIPE_FRAMES) }, log, tail)
        }
        waitWhile(context, sync, tap, log)
        if (!sync.isDone) {
            // GitHub is slow: let a job finish the fetch rather than hold the broadcast open.
            Refresh.now(context)
            log.mark("handed the fetch to a background job")
            return
        }
        store.save(sync.get())
        log.mark("data saved")
        playOnce(context, "reveal", List(REVEAL_FRAMES) { Scene.Revealing(tap, it / REVEAL_FRAMES.toFloat()) }, log)
        ContributionWidget.renderAll(context)
        log.mark("rest")
    }

    /** Lets sonar loop from [tap] until [sync] finishes or [MAX_WAIT_MS] passes. */
    private fun waitWhile(context: Context, sync: FutureTask<*>, tap: TapPoint, log: AnimationLog) {
        if (sync.isDone) return
        // One looping strip: the launcher replays it on its own until the next update.
        val loop = SONAR_FRAMES.coerceAtMost(ContributionWidget.stripCapacity(context))
        val period = Ripple.SONAR_PERIOD_MS
        val sonar = List(loop) { Scene.Waiting(tap, it * period / loop) }
        ContributionWidget.prepareAll(context, ContributionWidget.Motion.Strip(sonar, (period / loop).toInt(), hold = 0))
            .also { log.mark("sonar drawn ($loop frames)") }
            .publish()
        log.mark("sonar sent")
        val start = SystemClock.elapsedRealtime()
        while (!sync.isDone && SystemClock.elapsedRealtime() - start < MAX_WAIT_MS) SystemClock.sleep(POLL_MS)
        // Still waiting: stop the loop rather than spin the launcher until a slow fetch gives up.
        if (!sync.isDone) ContributionWidget.renderAll(context, ContributionWidget.Motion.Still(sonar.first()))
        log.mark("fetch ${if (sync.isDone) "done" else "still running"}")
    }

    /**
     * Plays [scenes] once at [FRAME_MS] apiece, as back-to-back strips: tiny at
     * first so motion starts at once, then as long as the launcher's bitmap cap
     * allows. Each strip is drawn while the one before it plays and sent the
     * moment that one ends, so a slow draw only matters if it outlasts a strip.
     */
    private fun playOnce(context: Context, phase: String, scenes: List<Scene>, log: AnimationLog, tail: List<Scene> = emptyList()) {
        val capacity = ContributionWidget.stripCapacity(context)
        val strips = buildList {
            var rest = scenes
            var step = 0
            while (rest.isNotEmpty()) {
                val size = (RAMP.getOrNull(step++) ?: capacity).coerceAtMost(capacity)
                add(rest.take(size))
                rest = rest.drop(size)
            }
        }
        if (strips.isEmpty()) return
        // The last strip carries the tail in place of its held frames, as far as the bitmap cap allows.
        val last = strips.last()
        val shown = strips.dropLast(1) + listOf(last + tail.take((capacity - last.size).coerceAtLeast(0)))
        var dueAt = SystemClock.elapsedRealtime()
        var next = draw(context, shown.first())
        strips.forEachIndexed { i, strip ->
            val (prepared, drawMs) = next
            val wait = dueAt - SystemClock.elapsedRealtime()
            if (wait > 0) SystemClock.sleep(wait)
            val sentAt = SystemClock.elapsedRealtime()
            prepared.publish()
            val sendMs = SystemClock.elapsedRealtime() - sentAt
            log.mark("$phase strip ${i + 1}/${strips.size}: ${strip.size} frames, drawn in ${drawMs}ms, sent ${sentAt - dueAt}ms late in ${sendMs}ms")
            dueAt = sentAt + strip.size * FRAME_MS
            shown.getOrNull(i + 1)?.let { next = draw(context, it) }
        }
        // Let the last strip finish before whatever comes next replaces it.
        val wait = dueAt - SystemClock.elapsedRealtime()
        if (wait > 0) SystemClock.sleep(wait)
    }

    private fun draw(context: Context, strip: List<Scene>): Pair<ContributionWidget.Prepared, Long> {
        val start = SystemClock.elapsedRealtime()
        val prepared = ContributionWidget.prepareAll(context, ContributionWidget.Motion.Strip(strip, FRAME_MS, HOLD_FRAMES))
        return prepared to SystemClock.elapsedRealtime() - start
    }
}
