package com.dchernykh.chronometer.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.dchernykh.chronometer.ChronometerApp
import com.dchernykh.chronometer.data.CutoffRepository
import com.dchernykh.chronometer.data.isUploadReady
import com.dchernykh.chronometer.net.UploadResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock

/**
 * Uploads the current snapshot of cutoffs. Enqueued with a CONNECTED constraint
 * so it runs off the UI thread and is tried again when the network returns (even
 * after the app was closed). A transient failure is retried, the pause growing by
 * 30 s a try; from [LAST_GROWING_TRY], and for every try queued five minutes on
 * ([LATER]), the work ends and the next try is a work of its own five minutes on,
 * which the failure's reason goes with. A permanent (configuration) failure is a
 * failure, which nothing retries. Only a snapshot the site took is a success saying
 * [SENT]; nothing to send -- a fresh empty list, or settings that no longer send
 * where the work was not cancelled -- and a try handed on are successes without it,
 * shown as no upload or as the next one waiting.
 */
class UploadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as ChronometerApp
        val (settings, items, revision) =
            CutoffRepository.mutationMutex.withLock {
                // One read of both: a save between two would send the old priority at the new revision.
                val (settings, revision) = app.settingsStore.loadWithRevision()
                val items =
                    app.database
                        .cutoffDao()
                        .getAll()
                        .map { it.toItem() }
                if (!settings.isUploadReady || (items.isEmpty() && !app.settingsStore.allowsEmptySnapshot())) {
                    return Result.success()
                }
                Triple(settings, items, revision)
            }
        val outcome = app.uploadClient.upload(settings, items, revision)
        // A replaced/cancelled request must not overwrite the current diagnostic.
        currentCoroutineContext().ensureActive()
        outcome.error?.let { app.uploadErrorStore.record(id.toString(), it) }
        return when (outcome.result) {
            UploadResult.SUCCESS -> {
                app.cutoffRepository.uploadTook(settings.priority)
                Result.success(workDataOf(SENT to true))
            }
            // The tries' pause grows by 30 s; past five minutes every next try waits five, a work of its own.
            UploadResult.RETRY ->
                if (!inputData.getBoolean(LATER, false) && runAttemptCount < LAST_GROWING_TRY) {
                    Result.retry()
                } else {
                    // The reason stays on screen while the next try waits: the error is that work's now.
                    val next = app.cutoffRepository.uploadLater()
                    outcome.error?.takeIf { next != null }?.let { app.uploadErrorStore.record(next.toString(), it) }
                    Result.success()
                }
            UploadResult.GIVE_UP -> Result.failure()
        }
    }

    companion object {
        /** True in a success's output when the site took the snapshot. */
        const val SENT = "sent"

        /** The try whose pause would pass five minutes: 30 s more for each one before it. */
        const val LAST_GROWING_TRY = 10

        /** True in the input of a try queued five minutes on: its failure queues the next five on. */
        const val LATER = "later"
    }
}
