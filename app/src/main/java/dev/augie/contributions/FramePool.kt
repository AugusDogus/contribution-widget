package dev.augie.contributions

import android.os.Process
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/** Draws a strip's frames side by side on a few background threads; each frame is independent. */
object FramePool {
    private val pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceIn(2, 4)) { task ->
        Thread({
            // Frames are due on the launcher's clock; background priority can strand them on slow cores.
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            task.run()
        }, "frame-draw").apply { isDaemon = true }
    }

    /** [transform] over [items] in parallel, results in order. A failure rethrows its original cause. */
    fun <T, R> map(items: List<T>, transform: (T) -> R): List<R> {
        if (items.size <= 1) return items.map(transform)
        return items.map { pool.submit(Callable { transform(it) }) }.map { future ->
            try {
                future.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
    }
}
