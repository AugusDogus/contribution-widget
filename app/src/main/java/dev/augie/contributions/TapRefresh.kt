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

    /**
     * Frames each sonar step stays up. At 2, one 16-step pulse takes about a
     * second, the reveal's pace; at 1 it took half that, matching the wipe,
     * and back to back it read as frantic. Repeats reuse a bitmap, so slowing
     * it costs no memory.
     */
    private const val PULSE_REPEAT = 2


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

    /** About 30fps, kept by the launcher's own clock; the strip layouts read the same value. */
    private fun frameMs(context: Context) = context.resources.getInteger(R.integer.frame_ms).toLong()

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

        // The wipe trails into the sonar's first frames, so the pulse is already moving when the loop takes over.
        // On a first load there's nothing to wipe: the loop starts the pulse itself, right away.
        val pulse = SONAR_FRAMES.coerceAtMost(ContributionWidget.stripCapacity(context))
        var loopFrom = 0
        var loopDueAt = SystemClock.elapsedRealtime()
        if (store.history().earliest != null) {
            val wipe = List(WIPE_FRAMES) { Scene.Wiping(tap, (it + 1f) / WIPE_FRAMES) }
            val tail = sonar(tap, pulse, from = 0, count = SONAR_TAIL_FRAMES / PULSE_REPEAT)
            val handoff = playOnce(context, "wipe", wipe, log, tail = tail)
            loopFrom = (handoff.tailFrames / PULSE_REPEAT) % pulse
            loopDueAt = handoff.endsAt + handoff.tailFrames * frameMs(context)
        }
        val loop = waitWhile(context, sync, sonar(tap, pulse, from = loopFrom, count = pulse), loopFrom, loopDueAt, log)
        if (!sync.isDone) {
            // GitHub is slow: let a job finish the fetch rather than hold the broadcast open.
            Refresh.now(context)
            log.mark("handed the fetch to a background job")
            return
        }
        store.save(sync.get())
        log.mark("data saved")
        // Let a pulse in flight fade out first: cut short, it looks like the animation restarting from the tap.
        val revealAt = loop?.nextEnd(SystemClock.elapsedRealtime()) ?: SystemClock.elapsedRealtime()
        val reveal = List(REVEAL_FRAMES) { Scene.Revealing(tap, it / REVEAL_FRAMES.toFloat()) }
        playOnce(context, "reveal", reveal, log, startAt = revealAt)
        ContributionWidget.renderAll(context)
        log.mark("rest")
    }

    /**
     * [count] sonar steps of a pulse of [frames] steps, starting at step
     * [from], each held [PULSE_REPEAT] frames. The wipe's trailing frames and the loop both come from here, so
     * they step through the pulse identically and the loop can pick up exactly
     * where the trailing frames stop.
     */
    private fun sonar(tap: TapPoint, frames: Int, from: Int, count: Int) =
        List(count) { Scene.Waiting(tap, ((from + it) % frames) / frames.toFloat()) }.flatMap { step -> List(PULSE_REPEAT) { step } }

    /**
     * Loops [loop] (one sonar pulse, starting at step [from]) until [sync]
     * finishes or [MAX_WAIT_MS] passes. It's drawn now but sent at [dueAt],
     * when the wipe's trailing frames run out; if the data arrives first, the
     * reveal takes over instead. Returns the loop's clock if it was sent.
     */
    private fun waitWhile(
        context: Context,
        sync: FutureTask<*>,
        loop: List<Scene>,
        from: Int,
        dueAt: Long,
        log: AnimationLog,
    ): PulseClock? {
        if (sync.isDone) return null
        // One looping strip: the launcher replays it on its own until the next update.
        val prepared = ContributionWidget.prepareAll(context, ContributionWidget.Motion.Strip(loop, loop = true))
        log.mark("sonar drawn (${loop.size} frames)")
        while (!sync.isDone && SystemClock.elapsedRealtime() < dueAt) {
            SystemClock.sleep((dueAt - SystemClock.elapsedRealtime()).coerceIn(1L, POLL_MS))
        }
        if (sync.isDone) return null
        val sentAt = SystemClock.elapsedRealtime()
        prepared.publish()
        log.mark("sonar sent ${sentAt - dueAt}ms late")
        val start = SystemClock.elapsedRealtime()
        while (!sync.isDone && SystemClock.elapsedRealtime() - start < MAX_WAIT_MS) SystemClock.sleep(POLL_MS)
        // Still waiting: stop the loop rather than spin the launcher until a slow fetch gives up.
        if (!sync.isDone) ContributionWidget.renderAll(context, ContributionWidget.Motion.Still(loop.first()))
        log.mark("fetch ${if (sync.isDone) "done" else "still running"}")
        return PulseClock(sentAt, from, steps = loop.size / PULSE_REPEAT, stepMs = PULSE_REPEAT * frameMs(context))
    }

    /**
     * Plays [scenes] once at one frame time apiece, as back-to-back strips: tiny at
     * first so motion starts at once, then as long as the launcher's bitmap cap
     * allows. Each strip is drawn while the one before it plays and sent the
     * moment that one ends, so a slow draw only matters if it outlasts a strip.
     */
    /** When a [playOnce]'s own frames end, and how many [tail] frames its last strip plays after them. */
    private class Handoff(val endsAt: Long, val tailFrames: Int)

    private fun playOnce(
        context: Context,
        phase: String,
        scenes: List<Scene>,
        log: AnimationLog,
        tail: List<Scene> = emptyList(),
        startAt: Long = SystemClock.elapsedRealtime(),
    ): Handoff {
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
        if (strips.isEmpty()) return Handoff(SystemClock.elapsedRealtime(), 0)
        // The last strip carries the tail before its held frames, as far as the bitmap cap allows.
        val last = strips.last()
        val tailShown = tail.take((capacity - last.size).coerceAtLeast(0))
        val shown = strips.dropLast(1) + listOf(last + tailShown)
        var dueAt = maxOf(startAt, SystemClock.elapsedRealtime())
        var next = draw(context, shown.first())
        strips.forEachIndexed { i, strip ->
            val (prepared, drawMs) = next
            val wait = dueAt - SystemClock.elapsedRealtime()
            if (wait > 0) SystemClock.sleep(wait)
            val sentAt = SystemClock.elapsedRealtime()
            prepared.publish()
            val sendMs = SystemClock.elapsedRealtime() - sentAt
            log.mark("$phase strip ${i + 1}/${strips.size}: ${strip.size} frames, drawn in ${drawMs}ms, sent ${sentAt - dueAt}ms late in ${sendMs}ms")
            dueAt = sentAt + strip.size * frameMs(context)
            shown.getOrNull(i + 1)?.let { next = draw(context, it) }
        }
        // Let the last strip's own frames finish before whatever comes next replaces it.
        val wait = dueAt - SystemClock.elapsedRealtime()
        if (wait > 0) SystemClock.sleep(wait)
        return Handoff(dueAt, tailShown.size)
    }

    private fun draw(context: Context, strip: List<Scene>): Pair<ContributionWidget.Prepared, Long> {
        val start = SystemClock.elapsedRealtime()
        val prepared = ContributionWidget.prepareAll(context, ContributionWidget.Motion.Strip(strip, loop = false))
        return prepared to SystemClock.elapsedRealtime() - start
    }
}

/**
 * Timing of a sonar loop sent at [sentAt] that began at step [from] of a
 * [steps]-step pulse, [stepMs] per step: when its pulses end.
 */
internal class PulseClock(private val sentAt: Long, private val from: Int, private val steps: Int, private val stepMs: Long) {
    /** The first pulse end at or after [now]. */
    fun nextEnd(now: Long): Long {
        val firstEnd = sentAt + (steps - from) * stepMs
        if (now <= firstEnd) return firstEnd
        val period = steps * stepMs
        return firstEnd + (now - firstEnd + period - 1) / period * period
    }
}
