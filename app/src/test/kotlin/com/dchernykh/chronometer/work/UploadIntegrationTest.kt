package com.dchernykh.chronometer.work

import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.dchernykh.chronometer.ChronometerApp
import com.dchernykh.chronometer.data.CutoffEvent
import com.dchernykh.chronometer.data.CutoffRepository
import com.dchernykh.chronometer.data.PRIORITY_DEFAULT
import com.dchernykh.chronometer.data.UploadErrorStore
import com.dchernykh.chronometer.ui.UploadStatus
import com.dchernykh.chronometer.ui.uploadDiagnosticsOf
import com.dchernykh.chronometer.ui.uploadStatusOf
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * End-to-end coverage of the "cutoff -> results.txt -> background upload of the
 * whole snapshot -> UI status" chain, wired through the real app singletons
 * (Room, SettingsStore, the HTTP client) plus a test WorkManager and a
 * MockWebServer.
 */
@RunWith(RobolectricTestRunner::class)
class UploadIntegrationTest {
    private val snapshotSent = ListenableWorker.Result.success(workDataOf(UploadWorker.SENT to true))
    private lateinit var app: ChronometerApp
    private lateinit var repository: CutoffRepository
    private lateinit var server: MockWebServer
    private lateinit var folder: File

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as ChronometerApp
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        runBlocking { app.database.cutoffDao().deleteAll() }
        server = MockWebServer()
        server.start()
        folder = File(app.cacheDir, "upload-${System.nanoTime()}")
        repository = CutoffRepository(app, app.database, app.settingsStore, app.backupWriter)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun configureUpload(pointNumber: Int) {
        app.settingsStore.save(
            app.settingsStore.load().copy(
                siteUrl = server.url("/").toString().trimEnd('/'),
                token = "race-token",
                pointNumber = pointNumber,
                folderPath = folder.path,
                sendEnabled = true,
            ),
        )
    }

    private fun runWorker(): ListenableWorker.Result =
        runBlocking { TestListenableWorkerBuilder<UploadWorker>(app).build().doWork() }

    private fun uploadWork(): List<WorkInfo> =
        WorkManager
            .getInstance(app)
            .getWorkInfosForUniqueWork("chronometer_upload")
            .get()

    private fun uploadStatus(): UploadStatus = uploadStatusOf(uploadWork())

    /** The network back: the upload queued runs, as WorkManager runs it, to its end. */
    private fun networkBack() {
        val driver = checkNotNull(WorkManagerTestInitHelper.getTestDriver(app))
        uploadWork().filterNot { it.state.isFinished }.forEach { driver.setAllConstraintsMet(it.id) }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (uploadWork().any { !it.state.isFinished }) {
            check(System.nanoTime() < deadline) { "upload still ${uploadWork().map { it.state }}" }
            Thread.sleep(10)
        }
    }

    /**
     * The network back until every upload queued has run to its end, those the uploads queue as
     * they end too: each released once, for the network alone. One that waits for a delay -- the
     * five-minute try, a retry's backoff -- is not released here, and the loop ends at its deadline.
     */
    private fun networkBackThroughTheChain() {
        val driver = checkNotNull(WorkManagerTestInitHelper.getTestDriver(app))
        val released = mutableSetOf<java.util.UUID>()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (uploadWork().any { !it.state.isFinished }) {
            check(System.nanoTime() < deadline) { "upload still ${uploadWork().map { it.state }}" }
            uploadWork()
                .filter { it.state == WorkInfo.State.ENQUEUED && released.add(it.id) }
                .forEach { driver.setAllConstraintsMet(it.id) }
            Thread.sleep(10)
        }
    }

    @Test
    fun recordsWriteTheFullResultsFileAndQueueTheUpload() =
        runTest {
            configureUpload(pointNumber = 3)
            repository.record("11", CutoffEvent.NEXT_LAP)
            repository.record("22", CutoffEvent.NEXT_LAP)

            val results = File(folder, "results.txt").readText()
            assertTrue(results.contains("11#"))
            assertTrue(results.contains("22#"))
            assertEquals(2, results.trim().lines().size)

            // Sending is on but the network constraint is unmet: queued, not failed.
            assertEquals(UploadStatus.PENDING, uploadStatus())
        }

    @Test
    fun workerUploadsTheWholeSnapshotWithEveryPayloadField() =
        runTest {
            server.enqueue(MockResponse().setResponseCode(204))
            configureUpload(pointNumber = 3)
            repository.record("11", CutoffEvent.NEXT_LAP)
            repository.record("22", CutoffEvent.NEXT_LAP)

            assertEquals(snapshotSent, runWorker())

            val request = server.takeRequest(5, TimeUnit.SECONDS)
            assertNotNull(request)
            assertEquals("/api/v1/remote-points/", request!!.path)
            val body = request.body.readUtf8()
            assertTrue(body.contains("\"competition_token\":\"race-token\""))
            assertTrue(body.contains("\"device_id\":\"${app.settingsStore.load().deviceUuid}\""))
            assertTrue(body.contains("\"point_number\":3"))
            assertTrue(body.contains("\"client_revision\":"))
            assertTrue(body.contains("11#"))
            assertTrue(body.contains("22#"))
        }

    @Test
    fun workerUploadsAnEmptySnapshotWithANewerRevisionAfterDeletingTheLastCutoff() =
        runTest {
            // Both endpoints replace this device's full stream, including an empty list.
            for (point in listOf(0, 3)) {
                configureUpload(pointNumber = point)
                repository.record("11", CutoffEvent.NEXT_LAP)
                val revision = app.settingsStore.clientRevision()
                val row =
                    app.database
                        .cutoffDao()
                        .getAll()
                        .single()
                assertTrue(repository.deleteCutoff(row.id))
                server.enqueue(MockResponse().setResponseCode(204))

                assertEquals(snapshotSent, runWorker())

                val request = server.takeRequest(5, TimeUnit.SECONDS)!!
                val endpoint = if (point == 0) "finish-times" else "remote-points"
                assertEquals("/api/v1/$endpoint/", request.path)
                val body = request.body.readUtf8()
                assertTrue(body.contains("\"items\":[]"))
                assertTrue(body.contains("\"client_revision\":${revision + 1}"))
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun workerWaitsForTheMutationAndReadsTheMatchingListAndRevision() =
        runTest {
            configureUpload(pointNumber = 0)
            repository.record("11", CutoffEvent.NEXT_LAP)
            server.enqueue(MockResponse().setResponseCode(204))
            val worker = TestListenableWorkerBuilder<UploadWorker>(app).build()
            val upload: Deferred<ListenableWorker.Result>
            val revision: Long
            CutoffRepository.mutationMutex.withLock {
                upload = async { worker.doWork() }
                runCurrent()
                assertFalse(upload.isCompleted)
                assertEquals(0, server.requestCount)
                app.database.cutoffDao().deleteAll()
                app.settingsStore.allowEmptySnapshot()
                revision = app.settingsStore.nextClientRevision()
            }
            assertEquals(snapshotSent, upload.await())
            val body = server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()
            assertTrue(body.contains("\"items\":[]"))
            assertTrue(body.contains("\"client_revision\":$revision"))
        }

    @Test
    fun anUploadTheSiteTookIsSent() =
        runTest {
            server.enqueue(MockResponse().setResponseCode(204))
            configureUpload(pointNumber = 0)
            repository.record("11", CutoffEvent.NEXT_LAP)

            networkBack()

            assertEquals(1, server.requestCount)
            assertEquals(UploadStatus.SENT, uploadStatus())
        }

    @Test
    fun aNewCompetitionCancelsTheUploadQueuedOfflineAndSaysNoUpload() =
        runTest {
            configureUpload(pointNumber = 0)
            repository.record("11", CutoffEvent.NEXT_LAP)
            assertEquals(UploadStatus.PENDING, uploadStatus())

            assertTrue(repository.startNewCompetition())
            networkBack()

            assertEquals(listOf(WorkInfo.State.CANCELLED), uploadWork().map { it.state })
            assertEquals(0, server.requestCount)
            assertEquals(UploadStatus.IDLE, uploadStatus())
        }

    @Test
    fun turningSendingOffCancelsTheQueuedUploadAndTurningItOnQueuesTheWholeSnapshot() =
        runTest {
            configureUpload(pointNumber = 0)
            repository.record("11", CutoffEvent.NEXT_LAP)
            assertTrue(uploadStatus().notThrough)
            app.settingsStore.save(app.settingsStore.load().copy(sendEnabled = false))
            // What saving the settings runs.
            repository.uploadPendingCutoffs()

            assertEquals(listOf(WorkInfo.State.CANCELLED), uploadWork().map { it.state })
            assertEquals(UploadStatus.IDLE, uploadStatus())
            // So New competition has no upload to wait for: it asks as when nothing is queued.
            assertFalse(uploadStatus().notThrough)
            networkBack()
            assertEquals(0, server.requestCount)

            // Nothing is lost: sending on again queues the whole snapshot.
            server.enqueue(MockResponse().setResponseCode(204))
            app.settingsStore.save(app.settingsStore.load().copy(sendEnabled = true))
            repository.uploadPendingCutoffs()
            networkBack()
            assertTrue(
                server
                    .takeRequest(5, TimeUnit.SECONDS)!!
                    .body
                    .readUtf8()
                    .contains("11#"),
            )
            assertEquals(UploadStatus.SENT, uploadStatus())
        }

    @Test
    fun workerDoesNotClearTheServerForAFreshEmptyList() =
        runTest {
            configureUpload(pointNumber = 0)
            assertEquals(ListenableWorker.Result.success(), runWorker())
            assertEquals(0, server.requestCount)
        }

    @Test
    fun permanentHttpErrorSurfacesAsFailedStatus() =
        runTest {
            server.enqueue(MockResponse().setResponseCode(400).setBody("Unknown competition token"))
            configureUpload(pointNumber = 0)
            repository.record("11", CutoffEvent.NEXT_LAP)

            assertEquals(ListenableWorker.Result.failure(), runWorker())
            val error = app.uploadErrorStore.error.value!!
            val info = WorkInfo(UUID.fromString(error.workId), WorkInfo.State.FAILED, emptySet())
            // A failed worker maps to the on-screen "Upload: error" status.
            assertEquals(UploadStatus.FAILED, uploadStatusOf(listOf(info)))
            assertTrue(uploadDiagnosticsOf(listOf(info), error).error!!.contains("HTTP 400"))
            assertTrue(error.message.contains("Unknown competition token"))
        }

    @Test
    fun cancelledUploadCannotReplaceTheCurrentDiagnostic() =
        runTest {
            val releaseResponse = CountDownLatch(1)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        releaseResponse.await(5, TimeUnit.SECONDS)
                        return MockResponse().setResponseCode(400).setBody("Old failure")
                    }
                }
            configureUpload(pointNumber = 0)
            repository.record("11", CutoffEvent.NEXT_LAP)
            app.uploadErrorStore.record("current-work", "HTTP 403: Current failure")
            val currentError = app.uploadErrorStore.error.value
            val worker = TestListenableWorkerBuilder<UploadWorker>(app).build()
            val attempt = launch(Dispatchers.IO) { worker.doWork() }
            try {
                assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                attempt.cancel()
                releaseResponse.countDown()
                attempt.join()
                assertTrue(attempt.isCancelled)
                assertEquals(currentError, app.uploadErrorStore.error.value)
            } finally {
                releaseResponse.countDown()
                attempt.cancelAndJoin()
            }
        }

    @Test
    fun transientHttpErrorRetriesAndStaysQueued() =
        runTest {
            server.enqueue(MockResponse().setResponseCode(500))
            configureUpload(pointNumber = 0)
            repository.record("11", CutoffEvent.NEXT_LAP)

            assertEquals(ListenableWorker.Result.retry(), runWorker())
            // WorkManager clears progress when retrying, so the reason is durable.
            val error = UploadErrorStore(app).error.value!!
            val info = WorkInfo(UUID.fromString(error.workId), WorkInfo.State.ENQUEUED, emptySet())
            // A retry goes back to the queue, shown as "Upload: queued".
            assertEquals(UploadStatus.PENDING, uploadStatusOf(listOf(info)))
            assertTrue(uploadDiagnosticsOf(listOf(info), error).error!!.contains("HTTP 500"))
        }

    @Test
    fun aSuccessRecordsThePriorityItCarried() =
        runTest {
            server.enqueue(MockResponse().setResponseCode(200))
            configureUpload(pointNumber = 0)
            repository.record("11", CutoffEvent.NEXT_LAP)
            app.settingsStore.save(app.settingsStore.load().copy(priority = 2))

            assertEquals(snapshotSent, runWorker())

            assertTrue(
                server
                    .takeRequest(5, TimeUnit.SECONDS)!!
                    .body
                    .readUtf8()
                    .contains("\"priority\":2"),
            )
            assertEquals(2, app.settingsStore.sentPriority())
        }

    @Test
    fun aPriorityChangedWhileAnUploadFlewFollowsItWithANewRevision() =
        runTest {
            configureUpload(pointNumber = 0)
            repository.record("11", CutoffEvent.NEXT_LAP)
            app.settingsStore.save(app.settingsStore.load().copy(priority = 2))
            val revision = app.settingsStore.clientRevision()
            val queued = uploadWork().map { it.id }.toSet()

            app.cutoffRepository.uploadTook(PRIORITY_DEFAULT) // the upload carried the old number

            assertEquals(PRIORITY_DEFAULT, app.settingsStore.sentPriority())
            assertEquals(revision + 1, app.settingsStore.clientRevision())
            assertTrue(uploadWork().any { it.id !in queued && it.state == WorkInfo.State.ENQUEUED })
        }

    @Test
    fun aFollowUpRefusedForGoodIsShownFailedNotHiddenBehindTheUploadBeforeIt() =
        runTest {
            configureUpload(pointNumber = 0)
            // The first upload's answer finds the priority changed while it flew -- a save whose own
            // upload missed it --, and the follow-up it leaves is refused for good.
            server.dispatcher =
                object : Dispatcher() {
                    private var answered = 0

                    override fun dispatch(request: RecordedRequest): MockResponse =
                        if (answered++ == 0) {
                            app.settingsStore.save(app.settingsStore.load().copy(priority = 2))
                            MockResponse().setResponseCode(200)
                        } else {
                            MockResponse().setResponseCode(403)
                        }
                }
            repository.record("11", CutoffEvent.NEXT_LAP)

            networkBackThroughTheChain()

            assertEquals(2, server.requestCount)
            assertEquals(UploadStatus.FAILED, uploadStatus())
        }

    @Test
    fun aTryPastTheGrowingPausesEndsAndTheNextWaitsFiveMinutes() =
        runTest {
            server.enqueue(MockResponse().setResponseCode(503))
            configureUpload(pointNumber = 0)
            repository.record("11", CutoffEvent.NEXT_LAP)
            // The cutoff's own upload goes: only what the try past the growing pauses leaves is looked at.
            WorkManager
                .getInstance(app)
                .cancelAllWork()
                .result
                .get()
            val worker =
                TestListenableWorkerBuilder<UploadWorker>(app)
                    .setRunAttemptCount(UploadWorker.LAST_GROWING_TRY)
                    .build()

            assertEquals(ListenableWorker.Result.success(), worker.doWork())

            val waiting = uploadWork().filter { it.state == WorkInfo.State.ENQUEUED }
            assertEquals(listOf(TimeUnit.MINUTES.toMillis(5)), waiting.map { it.initialDelayMillis })
        }

    @Test
    fun aTryFiveMinutesOnThatFailsLeavesTheNextFiveMinutesOnNotThirtySeconds() =
        runTest {
            server.enqueue(MockResponse().setResponseCode(503))
            configureUpload(pointNumber = 0)
            repository.record("11", CutoffEvent.NEXT_LAP)
            WorkManager
                .getInstance(app)
                .cancelAllWork()
                .result
                .get()
            val worker =
                TestListenableWorkerBuilder<UploadWorker>(app)
                    .setInputData(workDataOf(UploadWorker.LATER to true))
                    .build()

            assertEquals(ListenableWorker.Result.success(), worker.doWork())

            val waiting = uploadWork().filter { it.state == WorkInfo.State.ENQUEUED }
            assertEquals(listOf(TimeUnit.MINUTES.toMillis(5)), waiting.map { it.initialDelayMillis })
            assertTrue(waiting.single().id != worker.id)
        }

    @Test
    fun aFiveMinuteTryThatFailsEndsAsItsOwnWorkAndTheNextWaitsBehindItFiveMinutesOn() =
        runTest {
            server.enqueue(MockResponse().setResponseCode(503))
            configureUpload(pointNumber = 0)
            repository.record("11", CutoffEvent.NEXT_LAP)
            val manager = WorkManager.getInstance(app)
            manager.cancelAllWork().result.get()
            val first = checkNotNull(app.cutoffRepository.uploadLater())

            // Run by WorkManager itself: the next try is queued while this one still runs.
            val driver = checkNotNull(WorkManagerTestInitHelper.getTestDriver(app))
            driver.setInitialDelayMet(first)
            driver.setAllConstraintsMet(first)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (manager
                    .getWorkInfoById(first)
                    .get()
                    ?.state
                    ?.isFinished != true
            ) {
                check(System.nanoTime() < deadline) { "still ${uploadWork().map { it.state }}" }
                Thread.sleep(10)
            }

            val works = uploadWork()
            assertEquals(WorkInfo.State.SUCCEEDED, works.single { it.id == first }.state)
            val next = works.single { it.id != first }
            assertEquals(WorkInfo.State.ENQUEUED, next.state)
            assertEquals(TimeUnit.MINUTES.toMillis(5), next.initialDelayMillis)
            assertTrue(uploadDiagnosticsOf(works, app.uploadErrorStore.error.value).error!!.contains("HTTP 503"))
        }

    @Test
    fun theReasonOfTheLastFailureStaysShownWhileTheNextTryWaitsFiveMinutes() =
        runTest {
            server.enqueue(MockResponse().setResponseCode(503))
            configureUpload(pointNumber = 0)
            repository.record("11", CutoffEvent.NEXT_LAP)
            WorkManager
                .getInstance(app)
                .cancelAllWork()
                .result
                .get()
            TestListenableWorkerBuilder<UploadWorker>(app)
                .setRunAttemptCount(UploadWorker.LAST_GROWING_TRY)
                .build()
                .doWork()

            val shown = uploadDiagnosticsOf(uploadWork(), app.uploadErrorStore.error.value)
            assertEquals(UploadStatus.PENDING, shown.status)
            assertTrue(shown.error.toString(), shown.error!!.contains("HTTP 503"))
        }

    @Test
    fun aPriorityTheSiteLacksIsSentAtStartAndOneNeverSentWaits() =
        runTest {
            configureUpload(pointNumber = 0)
            repository.record("11", CutoffEvent.NEXT_LAP)
            WorkManager
                .getInstance(app)
                .cancelAllWork()
                .result
                .get()
            val revision = app.settingsStore.clientRevision()

            repository.sendAPriorityTheSiteLacks() // never sent since this version: waits
            assertEquals(revision, app.settingsStore.clientRevision())

            app.settingsStore.recordSentPriority(PRIORITY_DEFAULT)
            app.settingsStore.save(app.settingsStore.load().copy(priority = 2)) // then the app was killed
            repository.sendAPriorityTheSiteLacks()

            assertEquals(revision + 2, app.settingsStore.clientRevision()) // the save's, and the start's
            assertTrue(uploadWork().any { it.state == WorkInfo.State.ENQUEUED })
        }
}
