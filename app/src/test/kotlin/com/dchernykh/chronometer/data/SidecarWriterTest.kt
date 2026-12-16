package com.dchernykh.chronometer.data

import androidx.room.Room
import androidx.work.testing.WorkManagerTestInitHelper
import com.dchernykh.chronometer.io.BackupWriter
import com.dchernykh.chronometer.io.Sidecar
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/** The sidecar beside results.txt, written by the repository's writer of its own (spec 002, R3). */
@RunWith(RobolectricTestRunner::class)
class SidecarWriterTest {
    private lateinit var db: AppDatabase
    private lateinit var store: SettingsStore
    private lateinit var folder: File

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        store = SettingsStore(context)
        folder = File(context.cacheDir, "sidecar-${System.nanoTime()}")
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun configure(sendEnabled: Boolean) {
        store.save(
            Settings(
                siteUrl = "http://site",
                token = "tok",
                pointNumber = 0,
                deviceUuid = store.load().deviceUuid,
                folderPath = folder.path,
                sendEnabled = sendEnabled,
            ),
        )
    }

    /** A repository whose sidecar writer runs only when the test lets it, as a press never waits for it. */
    private fun TestScope.withSidecarWriter() =
        CutoffRepository(RuntimeEnvironment.getApplication(), db, store, BackupWriter(), sidecarScope = backgroundScope)

    @Test
    fun aPressWaitsForNoSidecarWhichNamesTheValuesCurrentWhenItIsWritten() =
        runTest {
            configure(sendEnabled = false)
            store.save(store.load().copy(priority = 7, pointNumber = 3))
            val repository = withSidecarWriter()
            val sidecar = File(folder, Sidecar.NAME)

            repository.record("42", CutoffEvent.NEXT_LAP)
            assertTrue(File(folder, "results.txt").isFile)
            assertFalse(sidecar.exists())

            store.save(store.load().copy(priority = 9))
            runCurrent()
            val device = store.load().deviceUuid
            assertEquals("device_id=$device\npriority=9\nstream=crossings\npoint=3\n", sidecar.readText())
        }

    @Test
    fun anAskBesideAResultsFileOfAnOlderVersionWritesItsSidecar() =
        runTest {
            configure(sendEnabled = false)
            File(folder.apply { mkdirs() }, "results.txt").writeText("1#0 10:00:00.000#nextLap#\n")
            val repository = withSidecarWriter()

            repository.askSidecar()
            runCurrent()
            assertTrue(File(folder, Sidecar.NAME).readText().contains("priority=50\n"))
        }

    @Test
    fun aNewCompetitionLeavesTheSidecarBesideTheEmptiedResultsNamingPointZero() =
        runTest {
            configure(sendEnabled = false)
            store.save(store.load().copy(pointNumber = 4))
            val repository = withSidecarWriter()
            repository.record("42", CutoffEvent.NEXT_LAP)
            runCurrent()
            assertTrue(File(folder, Sidecar.NAME).readText().endsWith("point=4\n"))

            assertTrue(repository.startNewCompetition())
            runCurrent()
            assertEquals("", File(folder, "results.txt").readText())
            assertTrue(File(folder, Sidecar.NAME).readText().endsWith("point=0\n"))
            val setAside = File(folder, "backup").listFiles().orEmpty().map { it.name }
            assertTrue(setAside.toString(), setAside.none { it.startsWith("results.source") })
        }

    @Test
    fun aSidecarThatCannotBeWrittenWarnsOnItsOwnUntilAWriteSucceeds() =
        runTest {
            configure(sendEnabled = false)
            val repository = withSidecarWriter()
            // A folder in its place, not empty, which no move replaces.
            val inTheWay = File(folder, Sidecar.NAME).apply { mkdirs() }
            File(inTheWay, "x").writeText("x")

            repository.record("42", CutoffEvent.NEXT_LAP)
            runCurrent()
            assertTrue(repository.sidecarFailed.value)
            assertFalse(repository.backupFailed.value)

            repository.record("43", CutoffEvent.NEXT_LAP)
            runCurrent()
            assertTrue(repository.sidecarFailed.value)

            inTheWay.deleteRecursively()
            repository.record("44", CutoffEvent.NEXT_LAP)
            runCurrent()
            assertFalse(repository.sidecarFailed.value)
            assertTrue(File(folder, Sidecar.NAME).isFile)
        }
}
