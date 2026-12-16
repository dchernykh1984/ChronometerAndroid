package com.dchernykh.chronometer.data

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.dchernykh.chronometer.io.BackupWriter
import com.dchernykh.chronometer.io.RawFiles
import com.dchernykh.chronometer.io.Sidecar
import com.dchernykh.chronometer.startprotocol.StartProtocolFile
import com.dchernykh.chronometer.util.TimeFormatter
import com.dchernykh.chronometer.work.UploadWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Orchestrates the durable-first recording sequence for each cutoff. Its many functions are the
 * one place that changes the cutoffs, their files and their upload together, under one lock.
 */
@Suppress("TooManyFunctions")
class CutoffRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val settingsStore: SettingsStore,
    private val backupWriter: BackupWriter,
    private val dao: CutoffDao = db.cutoffDao(),
    /** Where the sidecar's writer runs: its own, apart from every press (spec 002, R3). */
    sidecarScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    val cutoffs: Flow<List<CutoffEntity>> = dao.observeNewestFirst()

    private val backupFailedState = MutableStateFlow(false)
    private val newCompetitionListeners = CopyOnWriteArrayList<() -> Unit>()

    /**
     * Which competition this is, counted since the app started; a new one counts on. A source
     * event carries the one it arrived in, and is dropped, under [mutationMutex], once it is past.
     */
    @Volatile
    var competition = 0L
        private set

    /** True after the most recent cutoff failed to write its local files. */
    val backupFailed: StateFlow<Boolean> = backupFailedState.asStateFlow()

    private val sidecarAsks = Channel<Unit>(Channel.CONFLATED)
    private val sidecarFailedState = MutableStateFlow(false)

    /** True while the last write of the sidecar failed: a warning of its own, until one succeeds. */
    val sidecarFailed: StateFlow<Boolean> = sidecarFailedState.asStateFlow()

    init {
        // One writer, never under mutationMutex: the latest ask, with the values current when it
        // writes, so two writes never share a temporary file and an older one never lands last.
        sidecarScope.launch {
            sidecarAsks.consumeEach {
                val written =
                    runCatching {
                        val settings = settingsStore.load()
                        val text = Sidecar.text(settings.deviceUuid, settings.priority, settings.pointNumber)
                        backupWriter.writeSidecar(settings.folderPath, text)
                    }.getOrDefault(false)
                sidecarFailedState.value = !written
            }
        }
    }

    /**
     * The sidecar is due -- at start, after a snapshot, a save of the settings, a new competition --
     * and is written apart from the caller, who waits for nothing (spec 002, R3).
     */
    fun askSidecar() {
        sidecarAsks.trySend(Unit)
    }

    /** Live state of the background upload work (for the on-screen diagnostics). */
    val uploadWorkInfo: Flow<List<WorkInfo>> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(UPLOAD_WORK)

    /**
     * 1) Durable write to Room BEFORE anything else, 2) snapshot to the files,
     * 3) enqueue the async upload. Steps 2-3 never block or fail the cutoff; a
     * failed file write is recorded in [backupFailed] and surfaced on screen.
     */
    suspend fun record(
        number: String,
        event: String,
        /** The tap's moment, taken before anything that may wait for [mutationMutex]. */
        now: Long = System.currentTimeMillis(),
    ) {
        // No `#` or line break may reach the `number#time#event#` line, nor a number past the cap.
        val trimmed = cutoffText(number)
        if (trimmed.isEmpty()) {
            return
        }
        val timeStr = TimeFormatter.currentTimeString(now)

        mutationMutex.withLock {
            val id =
                dao.insert(
                    CutoffEntity(
                        number = trimmed,
                        timeStr = timeStr,
                        event = event,
                        createdAt = now,
                    ),
                )
            afterChange(id)
        }
    }

    /**
     * What every change to the list does once it is in Room: the next revision, a
     * snapshot, the upload. Callers hold [mutationMutex]; a batch of source cutoffs calls
     * it once, so a mass finish writes one snapshot rather than one a cutoff.
     *
     * The snapshot is named by [stamp], a row id rather than the millisecond clock, so two
     * presses in the same millisecond never collide.
     *
     * The change is in Room already: what fails from here is a file or an upload, shown as the
     * file warning, and never undoes the change -- nor makes a source store its batch twice.
     */
    @Suppress("TooGenericExceptionCaught")
    internal suspend fun afterChange(stamp: Long) {
        try {
            settingsStore.nextClientRevision()
            val settings = settingsStore.load()
            val items = dao.getAll().map { it.toItem() }
            val backupOk =
                withContext(Dispatchers.IO) {
                    backupWriter.writeSnapshot(settings.folderPath, items, stamp)
                }
            backupFailedState.value = !backupOk
            askSidecar()
            if (settings.isUploadReady) {
                enqueueUpload()
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            // Shown as the file warning; the log says what it was.
            Log.w(TAG, "files after change $stamp", failure)
            backupFailedState.value = true
        }
    }

    /**
     * Correct a mis-recorded cutoff: overwrite its number and time, then run the
     * same durable-file + upload sequence a fresh cutoff does. Only the number and
     * time change; the event, id and original createdAt stay, but for a DSQ reason
     * stored before the cap, cut to [CUTOFF_TEXT_LIMIT] characters as the number is.
     * Returns false (row left untouched) when the number is blank or the time is not a
     * valid "D H:M:S.mmm" string. `#` and line breaks are stripped from the number so an
     * edit can never break the `#`-delimited record.
     *
     * The snapshot is written under the row id, so it lands next to the original as
     * `backup/<id>-N.txt` (BackupWriter never overwrites a snapshot) and nothing in
     * the audit trail is lost.
     */
    suspend fun editCutoff(
        id: Long,
        number: String,
        timeStr: String,
    ): Boolean {
        val cleanedNumber = cutoffText(number)
        val cleanedTime = timeStr.trim()
        if (cleanedNumber.isEmpty() || !TimeFormatter.isValidTimeString(cleanedTime)) {
            return false
        }

        return mutationMutex.withLock {
            dao.getAll().firstOrNull { it.id == id }?.let {
                dao.update(it.copy(number = cleanedNumber, timeStr = cleanedTime, event = CutoffEvent.capped(it.event)))
            }
            afterChange(id)
            true
        }
    }

    /** Refuse deletion until the complete original list has an immutable backup. */
    suspend fun deleteCutoff(id: Long): Boolean =
        mutationMutex.withLock {
            val before = dao.getAll()
            if (before.none { it.id == id }) {
                return@withLock false
            }
            val settings = settingsStore.load()
            val backedUp =
                withContext(Dispatchers.IO) {
                    backupWriter.writeSnapshot(settings.folderPath, before.map { it.toItem() }, id)
                }
            if (!backedUp) {
                backupFailedState.value = true
                return@withLock false
            }

            // Once deleted, always finish the new snapshot and queue the upload.
            withContext(NonCancellable) {
                // Persist intent before the delete so a restart can still send an empty list.
                settingsStore.allowEmptySnapshot()
                dao.deleteById(id)
                afterChange(id)
                true
            }
        }

    /**
     * Enqueue an upload for cutoffs already stored in Room. Called after the user
     * turns on or fixes the upload settings, so data recorded while sending was
     * off/misconfigured is pushed without waiting for the next new cutoff. Settings that
     * cannot send drop the upload not through yet, which would run only to send nothing:
     * no upload waits then, and turning sending on again queues the whole snapshot.
     */
    suspend fun uploadPendingCutoffs() =
        mutationMutex.withLock {
            if (!settingsStore.load().isUploadReady) {
                cancelUpload(context)
            } else if (dao.getAll().isNotEmpty() || settingsStore.allowsEmptySnapshot()) {
                enqueueUpload()
            }
        }

    /**
     * Start a new competition (spec FR-016): `start.txt` and the raw device files move into
     * `backup/`, `results.txt` is emptied, the cutoffs and what the sources left -- pending
     * beam breaks, chip reads, passes -- are cleared in one transaction, the upload not through
     * yet cancelled (the settings ask before it is), the token dropped and the point number
     * reset; the revision counter keeps counting. Backups on disk are preserved. What
     * registered with [whenANewCompetitionStarts] starts over under the same lock, so no
     * source event is applied with the last competition's chip map.
     *
     * The files go first. If one cannot be moved or `results.txt` cannot be reset, the files
     * moved are put back and the Room/settings state is kept intact, so the referee does not
     * lose the current competition.
     */
    suspend fun startNewCompetition(): Boolean =
        mutationMutex.withLock {
            // Once a file has moved, the rest is done, or undone, whatever cancels the caller.
            withContext(NonCancellable) {
                val folder = settingsStore.load().folderPath
                val moved =
                    withContext(Dispatchers.IO) {
                        backupWriter.moveAside(folder, SET_ASIDE, System.currentTimeMillis())?.takeIf { moved ->
                            // The competition stays as it was: its files go back too.
                            backupWriter.resetResults(folder).also { if (!it) backupWriter.putBackSaying(moved) }
                        }
                    }
                val started = moved != null && clearTables(folder, moved)
                if (started) {
                    // The upload not through yet goes too: the settings asked before it does.
                    cancelUpload(context)
                    settingsStore.resetForNewCompetition()
                    // results.txt stays, emptied, and its sidecar names the point reset to 0.
                    askSidecar()
                    competition++
                    newCompetitionListeners.forEach { it() }
                }
                backupFailedState.value = !started
                started
            }
        }

    /**
     * The competition's rows gone in one transaction. When that fails, Room still holds the
     * competition, so its files come back and `results.txt` is written from Room again.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun clearTables(
        folder: String,
        moved: List<Pair<File, File>>,
    ): Boolean =
        try {
            db.withTransaction {
                dao.deleteAll()
                db.beamDao().clearBreaks()
                db.chipDao().clearReads()
                db.passDao().clearPasses()
            }
            true
        } catch (failure: Exception) {
            Log.w(TAG, "new competition kept: its rows could not be cleared", failure)
            withContext(Dispatchers.IO) {
                backupWriter.putBackSaying(moved)
                runCatching {
                    backupWriter.writeSnapshot(
                        folder,
                        dao.getAll().map { it.toItem() },
                        System.currentTimeMillis(),
                    )
                }
            }
            false
        }

    /**
     * [listener] runs, under [mutationMutex], once a new competition has cleared the tables:
     * whoever keeps a competition's state in memory starts over with it, without its caller
     * having to remember.
     */
    internal fun whenANewCompetitionStarts(listener: () -> Unit) {
        newCompetitionListeners += listener
    }

    /** Size of the data folder (results + backups) for the settings info line. */
    suspend fun dataFolderSizeBytes(): Long =
        withContext(Dispatchers.IO) {
            backupWriter.folderSizeBytes(settingsStore.load().folderPath)
        }

    /**
     * The site took an upload carrying [priority] (spec 002, R2): recorded, and when the setting
     * changed meanwhile, the next upload follows it with a new revision. It takes the place of the work
     * that took this one, whose job is done: a chain never keeps a sent upload ahead of a later one,
     * where the line on screen would say "sent" over that one's refusal.
     */
    suspend fun uploadTook(priority: Int) =
        mutationMutex.withLock {
            settingsStore.recordSentPriority(priority)
            val settings = settingsStore.load()
            if (settings.priority != priority && settings.isUploadReady) {
                settingsStore.nextClientRevision()
                enqueueUpload()
            }
        }

    /**
     * A failing upload past its growing pauses: the next try in five minutes, a work of its own.
     * Its id, for the reason shown while it waits; null when it could not be queued.
     */
    fun uploadLater(): UUID? = enqueueUpload(ExistingWorkPolicy.APPEND_OR_REPLACE, later = true)

    /**
     * At start: a priority the site has not taken -- saved just before the app was killed, or
     * changed while the site could not be reached -- goes with the next revision (spec 002, R2).
     * One never sent since this version waits for the first cutoff, which carries it.
     */
    suspend fun sendAPriorityTheSiteLacks() =
        mutationMutex.withLock {
            val settings = settingsStore.load()
            val sent = settingsStore.sentPriority() ?: return@withLock
            val wouldSend = dao.getAll().isNotEmpty() || settingsStore.allowsEmptySnapshot()
            if (sent != settings.priority && settings.isUploadReady && wouldSend) {
                settingsStore.nextClientRevision()
                enqueueUpload()
            }
        }

    /**
     * An upload that cannot be queued is no file problem, so it is no file warning: it is
     * logged, and the next change or settings save queues it again. The id of the work queued,
     * null when none could be.
     */
    @Suppress("TooGenericExceptionCaught")
    private fun enqueueUpload(
        policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE,
        later: Boolean = false,
    ): UUID? {
        val request =
            OneTimeWorkRequestBuilder<UploadWorker>()
                .setInitialDelay(if (later) LATER_MINUTES else 0, TimeUnit.MINUTES)
                // Past the growing pauses every next try waits five minutes, not 30 s again.
                .setInputData(workDataOf(UploadWorker.LATER to later))
                // 30 s, then 30 s more each try, never doubling to hours (spec 002, R2).
                .setBackoffCriteria(BackoffPolicy.LINEAR, BACKOFF_SECONDS, TimeUnit.SECONDS)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                ).build()
        return try {
            WorkManager
                .getInstance(context)
                .enqueueUniqueWork(UPLOAD_WORK, policy, request)
            request.id
        } catch (failure: Exception) {
            Log.w(TAG, "upload not queued", failure)
            null
        }
    }

    companion object {
        // Writers and the worker must agree on the list, revision and snapshot filenames.
        internal val mutationMutex = Mutex()

        private const val UPLOAD_WORK = "chronometer_upload"
        private const val BACKOFF_SECONDS = 30L
        private const val LATER_MINUTES = 5L

        /** One competition's files, moved into backup/ by a new competition. */
        private val SET_ASIDE = listOf(StartProtocolFile.NAME, RawFiles.CHIP_READS, RawFiles.BEAM_BREAKS)

        /** The upload not through yet dropped; one that cannot be is logged, and finds nothing to send. */
        private fun cancelUpload(context: Context) {
            runCatching { WorkManager.getInstance(context).cancelUniqueWork(UPLOAD_WORK) }
                .onFailure { Log.w(TAG, "upload not cancelled", it) }
        }
    }
}

private const val TAG = "CutoffRepository"

/** [moved] back where it was; one that cannot go back stays in `backup/`, and is logged. */
private fun BackupWriter.putBackSaying(moved: List<Pair<File, File>>) {
    if (!putBack(moved)) {
        Log.w(TAG, "a file moved aside for a new competition could not go back: $moved")
    }
}
