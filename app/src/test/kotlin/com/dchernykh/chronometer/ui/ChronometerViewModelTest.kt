package com.dchernykh.chronometer.ui

import android.os.Looper
import androidx.work.testing.WorkManagerTestInitHelper
import com.dchernykh.chronometer.ChronometerApp
import com.dchernykh.chronometer.data.CutoffEntity
import com.dchernykh.chronometer.data.CutoffEvent
import com.dchernykh.chronometer.data.CutoffRepository
import com.dchernykh.chronometer.data.PRIORITY_DEFAULT
import com.dchernykh.chronometer.io.Sidecar
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File

/** What the model asks of the repository at start and on a save (spec 002, R2 and R3). */
@RunWith(RobolectricTestRunner::class)
class ChronometerViewModelTest {
    private lateinit var app: ChronometerApp
    private lateinit var folder: File

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as ChronometerApp
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        runBlocking { app.database.cutoffDao().deleteAll() }
        // A results.txt of an older version, with no sidecar beside it.
        folder = File(app.cacheDir, "model-${System.nanoTime()}").apply { mkdirs() }
        File(folder, "results.txt").writeText("")
    }

    /**
     * The model's start checks run to their end: one left waiting for the main thread would hold
     * the lock every repository of the process shares, and the next test would wait on it.
     */
    @After
    fun tearDown() {
        assertTrue(waitFor { !CutoffRepository.mutationMutex.isLocked })
    }

    /** True once [done] holds, the main thread's work run meanwhile; false after five seconds. */
    private fun waitFor(done: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return true
            Thread.sleep(POLL_MS)
        }
        return false
    }

    private fun sidecarHolds(text: String): Boolean =
        waitFor { File(folder, Sidecar.NAME).let { it.isFile && it.readText().contains(text) } }

    @Test
    fun theStartWritesTheSidecarBesideAResultsFile() {
        app.settingsStore.save(app.settingsStore.load().copy(folderPath = folder.path, priority = 12))

        ChronometerViewModel(app)

        assertTrue(sidecarHolds("priority=12\n"))
    }

    @Test
    fun aSaveOfTheSettingsPutsItsValuesIntoTheSidecar() {
        app.settingsStore.save(app.settingsStore.load().copy(folderPath = folder.path))
        val model = ChronometerViewModel(app)

        model.saveSettings(model.loadSettings().copy(priority = 13, pointNumber = 2))

        assertTrue(sidecarHolds("priority=13\nstream=crossings\npoint=2\n"))
    }

    @Test
    fun theStartSendsAPriorityTheSiteLacks() {
        app.settingsStore.save(
            app.settingsStore.load().copy(
                siteUrl = "http://site",
                token = "tok",
                folderPath = folder.path,
                sendEnabled = true,
            ),
        )
        runBlocking {
            app.database.cutoffDao().insert(
                CutoffEntity(number = "11", timeStr = "0 10:00:00.000", event = CutoffEvent.NEXT_LAP, createdAt = 1),
            )
        }
        app.settingsStore.recordSentPriority(PRIORITY_DEFAULT)
        app.settingsStore.save(app.settingsStore.load().copy(priority = 2)) // and then the app was killed
        val revision = app.settingsStore.clientRevision()

        ChronometerViewModel(app)

        assertTrue(waitFor { app.settingsStore.clientRevision() == revision + 1 })
    }

    private companion object {
        const val WAIT_MS = 5_000L
        const val POLL_MS = 20L
    }
}
