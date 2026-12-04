package dev.augie.contributions

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.time.Instant
import java.time.LocalDate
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

    fun now(context: Context) {
        val request = OneTimeWorkRequestBuilder<RefreshWorker>().build()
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
        when (val result = Sync.refresh(store.history(), LocalDate.now(), GitHub::year)) {
            is SyncResult.Synced -> store.saveSuccess(result.history, Instant.now())
            is SyncResult.Failed -> store.saveFailure(result.reason)
        }
        // Redraw either way: the date may have rolled over even if GitHub is unreachable.
        ContributionWidget.renderAll(applicationContext)
        return Result.success()
    }
}
