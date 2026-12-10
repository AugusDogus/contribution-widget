package dev.augie.contributions

import android.content.Context
import android.os.Process
import android.os.SystemClock
import java.time.LocalDate
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A tap's refresh: the ripple out from the tap, sonar while GitHub answers,
 * and the reveal. It runs right in the tapped process (in TapService), never
 * through WorkManager: with Battery Saver on, a queued job can start seconds
 * late, and a strip left waiting for its successor loops back to its start.
 */
object TapRefresh {
    private const val REVEAL_FRAMES = 30

    /**
     * The wipe's ring moves at a fixed speed, in grid pitches per second, so
     * a tap far from the grid's far side takes longer instead of racing. It
     * matches its old half second from the middle of a 4x1 graph, which felt
     * right. The sonar's sits between the wipe's and the reveal's average,
     * so the three read as one motion.
     */
    private const val WIPE_PITCHES_PER_SECOND = 38f
    private const val PULSE_PITCHES_PER_SECOND = 34f

    /** For reach when no widget is placed to measure (it can't be seen then anyway). */
    private const val FALLBACK_REACH = 20f

    /**
     * Strip sizes before the bitmap cap takes over: a tiny first strip, so
     * the first frame lands at once, then the rest of the phase in one.
     */
    private val RAMP = listOf(3)

    private const val POLL_MS = 50L

    /**
     * Past this GitHub is probably timing out; stop animating and leave the
     * fetch to a job. Well inside a short service's three minutes; the job
     * may itself start late.
     */
    private const val MAX_WAIT_MS = 40_000L

    private val running = AtomicBoolean(false)

    /** About 30fps, kept by the launcher's own clock; the strip layouts read the same value. */
    private fun frameMs(context: Context) = context.resources.getInteger(R.integer.frame_ms).toLong()

    /**
     * Starts on its own thread and calls [done] when it's finished. Returns
     * false, without calling [done], for a tap while a refresh is already
     * playing: that one is ignored.
     */
    fun start(context: Context, tap: TapPoint, log: AnimationLog, done: () -> Unit): Boolean {
        if (!running.compareAndSet(false, true)) {
            log.mark("ignored: a refresh is already playing")
            return false
        }
        Thread({
            // Frames are due on the launcher's clock; background priority can strand them on slow cores.
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            try {
                run(context, tap, log)
            } catch (e: Exception) {
                // Last resort at the thread's root: a strip left on screen would loop forever, so end at rest.
                log.mark("failed: $e")
                runCatching { ContributionWidget.renderAll(context) }
            } finally {
                running.set(false)
                log.save(context)
                done()
            }
        }, "tap-refresh").start()
        return true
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

        val frameMs = frameMs(context)
        val reach = ContributionWidget.reach(context, tap) ?: FALLBACK_REACH
        val capacity = ContributionWidget.stripCapacity(context)
        val wipeFrames = Ripple.frames(Ripple.wipeSpan(reach), WIPE_PITCHES_PER_SECOND, frameMs, min = 12, max = 36)
        // One whole pulse, looped by the launcher: as many frames as its speed takes, within what one update carries.
        val sonarCapacity = ContributionWidget.sonarCapacity(context)
        val pulseFrames = Ripple.frames(Ripple.sonarSpan(reach), PULSE_PITCHES_PER_SECOND, frameMs, min = minOf(12, sonarCapacity), max = sonarCapacity)
        val periodMs = pulseFrames * frameMs
        log.mark("reach ${"%.1f".format(reach)} pitches: wipe $wipeFrames frames, pulse $pulseFrames, strips of $capacity")

        // The wipe ends with every cell cleared to track, which the pulse then plays over.
        val cleared = Scene.Wiping(tap, 1f)
        val sonar = List(pulseFrames) { Scene.Waiting(tap, it / pulseFrames.toFloat()) }
        // Drawn alongside the wipe, so it's ready the moment the wipe ends.
        val pulse = FutureTask { ContributionWidget.prepareAll(context, ContributionWidget.Motion.Pulse(cleared, sonar)) }
        Thread(pulse, "pulse-draw").start()
        val wipe = List(wipeFrames) { Scene.Wiping(tap, (it + 1f) / wipeFrames) }
        // On a first load there's nothing to wipe: the pulse starts right away.
        val wiped = store.history().earliest == null || play(context, drawn(context, "wipe", ramped(wipe, capacity)).asSequence(), log)
        if (!wiped) log.mark("wipe cut short")
        val pulseFrom = SystemClock.elapsedRealtime()
        when (val published = pulse.get().publish()) {
            ContributionWidget.Published.Sent -> log.mark("pulse sent, ${SystemClock.elapsedRealtime() - pulseFrom}ms to send")
            is ContributionWidget.Published.TooBig -> {
                log.mark("pulse too big for the launcher: ${published.reason}")
                ContributionWidget.renderAll(context, ContributionWidget.Motion.Still(cleared))
            }
        }
        // Every tap plays at least one whole pulse, so a quick fetch doesn't make that tap noticeably faster.
        val deadline = pulseFrom + MAX_WAIT_MS
        SystemClock.sleep(periodMs)
        while (!sync.isDone && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(POLL_MS)
        if (!sync.isDone) {
            // GitHub is slow: let a job finish the fetch rather than keep the service running.
            ContributionWidget.renderAll(context, ContributionWidget.Motion.Still(cleared))
            Refresh.now(context)
            log.mark("handed the fetch to a background job")
            return
        }
        store.save(sync.get())
        log.mark("data saved")
        // The reveal starts as a pulse ends: cut mid-ring, it looks like the animation restarting.
        val elapsed = SystemClock.elapsedRealtime() - pulseFrom
        val revealAt = pulseFrom + (elapsed + periodMs - 1) / periodMs * periodMs
        // A frame or two shorter beats a hand-off mid-reveal, but not by much.
        val revealFrames = if (capacity >= REVEAL_FRAMES - 4) REVEAL_FRAMES.coerceAtMost(capacity) else REVEAL_FRAMES
        val reveal = List(revealFrames) { Scene.Revealing(tap, it / revealFrames.toFloat()) }
        play(context, drawn(context, "reveal", evenly(reveal, capacity)).asSequence(), log, startAt = revealAt)
        ContributionWidget.renderAll(context)
        log.mark("rest")
    }

    /** One strip, drawn and ready to send. */
    private class Drawn(val label: String, val prepared: ContributionWidget.Prepared, val scenes: List<Scene>, val drawMs: Long)

    private fun draw(context: Context, label: String, scenes: List<Scene>): Drawn {
        val start = SystemClock.elapsedRealtime()
        val prepared = ContributionWidget.prepareAll(context, ContributionWidget.Motion.Strip(scenes))
        return Drawn(label, prepared, scenes, SystemClock.elapsedRealtime() - start)
    }

    private fun drawn(context: Context, phase: String, strips: List<List<Scene>>) =
        strips.mapIndexed { i, scenes -> lazy { draw(context, "$phase ${i + 1}/${strips.size}", scenes) } }

    /**
     * Sends [strips] back to back at one frame time per frame, the first at
     * [startAt] (or now) and each later one the moment the one before it runs
     * out. Each is drawn (and [strips] advanced) while its predecessor plays,
     * so a slow draw only matters if it outlasts a
     * strip. Returns false if the launcher refused one as too big; the cap is
     * learned for next time, and the strip's last frame is left up still.
     */
    private fun play(context: Context, strips: Sequence<Lazy<Drawn>>, log: AnimationLog, startAt: Long = 0L): Boolean {
        val frameMs = frameMs(context)
        val upcoming = strips.iterator()
        if (!upcoming.hasNext()) return true
        fun take(next: Lazy<Drawn>) = (if (next.isInitialized()) "reused" else null).let { reused ->
            next.value to (reused ?: "drawn in ${next.value.drawMs}ms")
        }
        var next = take(upcoming.next())
        var dueAt = maxOf(startAt, SystemClock.elapsedRealtime())
        while (true) {
            val (strip, drawing) = next
            val wait = dueAt - SystemClock.elapsedRealtime()
            if (wait > 0) SystemClock.sleep(wait)
            val sentAt = SystemClock.elapsedRealtime()
            val published = strip.prepared.publish()
            if (published is ContributionWidget.Published.TooBig) {
                log.mark("${strip.label} too big for the launcher: ${published.reason}")
                ContributionWidget.renderAll(context, ContributionWidget.Motion.Still(strip.scenes.last()))
                return false
            }
            log.mark("${strip.label}: ${strip.scenes.size} frames, $drawing, sent ${sentAt - dueAt}ms late in ${SystemClock.elapsedRealtime() - sentAt}ms")
            dueAt = sentAt + strip.scenes.size * frameMs
            if (!upcoming.hasNext()) break
            next = take(upcoming.next())
        }
        // Let the last strip finish before whatever comes next replaces it.
        val wait = dueAt - SystemClock.elapsedRealtime()
        if (wait > 0) SystemClock.sleep(wait)
        return true
    }

    /** Tiny strips first so motion starts at once, then as long as the bitmap cap allows. */
    private fun <T> ramped(items: List<T>, capacity: Int): List<List<T>> = buildList {
        var rest = items
        var step = 0
        while (rest.isNotEmpty()) {
            val size = (RAMP.getOrNull(step++) ?: capacity).coerceAtMost(capacity)
            add(rest.take(size))
            rest = rest.drop(size)
        }
    }

    /** As few strips as fit [capacity], sized alike so none is a short stub. */
    private fun <T> evenly(items: List<T>, capacity: Int): List<List<T>> {
        val count = (items.size + capacity - 1) / capacity
        return List(count) { i -> items.subList(i * items.size / count, (i + 1) * items.size / count) }
    }
}
