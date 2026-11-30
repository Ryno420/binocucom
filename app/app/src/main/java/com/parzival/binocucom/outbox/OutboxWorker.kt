package com.parzival.binocucom.outbox

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.parzival.binocucom.BinocucomApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

class OutboxWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as BinocucomApp
        // Not paired yet: the drops wait, and pairing schedules a new run.
        val connection = app.connectionStore.connection.first() ?: return Result.success()
        return when (app.outboxSender.flush(connection)) {
            FlushOutcome.RetryLater -> Result.retry()
            FlushOutcome.Done, FlushOutcome.Paused -> Result.success()
        }
    }
}

/** Runs [OutboxWorker] as one unique job whenever there is a network. */
class OutboxScheduler(private val context: Context, private val scope: CoroutineScope) {
    private val mutex = Mutex()

    /** Try to send now. Safe to call often. */
    fun kick() {
        scope.launch {
            mutex.withLock {
                val work = WorkManager.getInstance(context)
                val running = work.getWorkInfosForUniqueWorkFlow(NAME).first()
                    .any { it.state == WorkInfo.State.RUNNING }
                // Running: queue a follow-up so a drop added at the last moment isn't missed.
                // Idle or waiting out a backoff: start over right away.
                val policy = if (running) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE
                val request = OneTimeWorkRequestBuilder<OutboxWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    // Linear, so a PC that slept overnight doesn't push retries hours apart.
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 60, TimeUnit.SECONDS)
                    .build()
                work.enqueueUniqueWork(NAME, policy, request)
            }
        }
    }

    private companion object {
        const val NAME = "outbox-flush"
    }
}
