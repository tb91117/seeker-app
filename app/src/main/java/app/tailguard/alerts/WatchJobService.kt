package app.tailguard.alerts

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import app.tailguard.AppGraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch

/**
 * The background watchlist check, run by Android's JobScheduler (no extra library): every 15 minutes or more
 * while the network is up, and Android may delay it further (Doze, battery saver). Alerts are "background
 * checks", not instant push.
 */
class WatchJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            try {
                WatchChecker.run(applicationContext, force = params.jobId == WatchScheduler.NOW_JOB_ID)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("TailguardWatch", "watch job failed", e)
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        scope.coroutineContext.cancelChildren()
        return true // try again later
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

object WatchScheduler {
    const val PERIODIC_JOB_ID = 41_001
    const val NOW_JOB_ID = 41_002
    const val INTERVAL_MS = 15 * 60_000L

    private fun component(context: Context) = ComponentName(context, WatchJobService::class.java)

    /** Schedules the periodic check while something is watched, and cancels it when the watchlist is empty. */
    fun sync(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (AppGraph.watchStore(context).items.value.isEmpty()) {
            scheduler.cancel(PERIODIC_JOB_ID)
            return
        }
        if (scheduler.getPendingJob(PERIODIC_JOB_ID) != null) return
        scheduler.schedule(
            JobInfo.Builder(PERIODIC_JOB_ID, component(context))
                .setPeriodic(INTERVAL_MS, 5 * 60_000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build(),
        )
    }

    /** A one-off check as soon as the network allows (the widget's refresh button). */
    fun runNow(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        scheduler.schedule(
            JobInfo.Builder(NOW_JOB_ID, component(context))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build(),
        )
    }
}
