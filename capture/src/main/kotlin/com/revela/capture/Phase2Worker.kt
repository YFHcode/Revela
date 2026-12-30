package com.revela.capture

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException

/** Periodic low-power location + calendar sampling (§5.3, §5.4). */
class Phase2Worker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val owner = applicationContext as? Phase2GraphOwner ?: return Result.success()
        val graph = owner.phase2Graph
        // One source failing must not cost the others their turn.
        val failed = listOf<suspend () -> Unit>(
            graph.locationCollector::collectOnce,
            graph.calendarCollector::collectOnce,
            graph.stepsCollector::collectOnce,
        ).count { collect ->
            try {
                collect()
                false
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w("Revela", "Signal collection failed", t)
                true
            }
        }
        return if (failed == 0) Result.success() else Result.retry()
    }
}
