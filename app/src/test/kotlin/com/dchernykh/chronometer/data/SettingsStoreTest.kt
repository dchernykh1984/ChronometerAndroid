package com.dchernykh.chronometer.data

import android.content.Context
import com.dchernykh.chronometer.source.DeviceId
import com.dchernykh.chronometer.source.SourceKind
import com.dchernykh.chronometer.source.board.BoardLink
import com.dchernykh.chronometer.source.board.BoardPick
import com.dchernykh.chronometer.source.board.USB_KEY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class SettingsStoreTest {
    private val store = SettingsStore(RuntimeEnvironment.getApplication())

    @Test
    fun generatesDeviceUuidOnFirstLoad() {
        assertTrue(store.load().deviceUuid.isNotBlank())
    }

    @Test
    fun deviceUuidIsStableAcrossLoads() {
        assertEquals(store.load().deviceUuid, store.load().deviceUuid)
    }

    @Test
    fun savesAndReloadsSettings() {
        val uuid = store.load().deviceUuid
        store.save(
            Settings(
                siteUrl = "http://site",
                token = "tok",
                pointNumber = 3,
                deviceUuid = uuid,
                folderPath = "/folder",
                sendEnabled = true,
            ),
        )
        val loaded = store.load()
        assertEquals("http://site", loaded.siteUrl)
        assertEquals("tok", loaded.token)
        assertEquals(3, loaded.pointNumber)
        assertEquals("/folder", loaded.folderPath)
        assertTrue(loaded.sendEnabled)
    }

    @Test
    fun numericInputDefaultsToTrue() {
        assertTrue(store.load().numericInput)
    }

    @Test
    fun persistsNumericInputAcrossRestart() {
        store.save(store.load().copy(numericInput = false))
        // A fresh store reads the same SharedPreferences, i.e. survives a restart.
        assertFalse(SettingsStore(RuntimeEnvironment.getApplication()).load().numericInput)
    }

    @Test
    fun finishModeDefaultsToFalse() {
        assertFalse(store.load().finishMode)
    }

    @Test
    fun persistsFinishModeAcrossRestart() {
        store.save(store.load().copy(finishMode = true))
        assertTrue(SettingsStore(RuntimeEnvironment.getApplication()).load().finishMode)
    }

    @Test
    fun themeModeDefaultsToSystem() {
        assertEquals(ThemeMode.SYSTEM, store.load().themeMode)
    }

    @Test
    fun persistsThemeModeAcrossRestart() {
        store.save(store.load().copy(themeMode = ThemeMode.DARK))
        assertEquals(ThemeMode.DARK, SettingsStore(RuntimeEnvironment.getApplication()).load().themeMode)
    }

    @Test
    fun newCompetitionClearsTokenAndPointAndKeepsRest() {
        store.save(
            store.load().copy(
                siteUrl = "http://s",
                token = "tok",
                pointNumber = 5,
                numericInput = false,
            ),
        )

        store.resetForNewCompetition()

        val loaded = store.load()
        assertEquals("", loaded.token)
        assertEquals(0, loaded.pointNumber)
        // Unrelated preferences are preserved.
        assertEquals("http://s", loaded.siteUrl)
        assertFalse(loaded.numericInput)
    }

    @Test
    fun languageDefaultsToSystem() {
        assertEquals(AppLanguage.SYSTEM, store.load().language)
    }

    @Test
    fun persistsLanguageAcrossRestart() {
        store.save(store.load().copy(language = AppLanguage.KK))
        assertEquals(AppLanguage.KK, SettingsStore(RuntimeEnvironment.getApplication()).load().language)
    }

    @Test
    fun clientRevisionIncrementsAndPersists() {
        val start = store.clientRevision()
        assertEquals(start + 1, store.nextClientRevision())
        assertEquals(start + 2, store.nextClientRevision())
        assertEquals(start + 2, store.clientRevision())
    }

    @Test
    fun revisionStoredAsIntByAnOlderVersionCarriesOn() {
        RuntimeEnvironment
            .getApplication()
            .getSharedPreferences("chronometer_settings", Context.MODE_PRIVATE)
            .edit()
            .putInt("client_revision", 41)
            .commit()

        assertEquals(41L, store.clientRevision())
        assertEquals(42L, store.nextClientRevision())
        assertEquals(42L, SettingsStore(RuntimeEnvironment.getApplication()).clientRevision())
    }

    @Test
    fun revisionCountsPastTheIntRange() {
        RuntimeEnvironment
            .getApplication()
            .getSharedPreferences("chronometer_settings", Context.MODE_PRIVATE)
            .edit()
            .putInt("client_revision", Int.MAX_VALUE)
            .commit()

        assertEquals(Int.MAX_VALUE.toLong() + 1, store.nextClientRevision())
    }

    @Test
    fun newCompetitionKeepsCountingRevisions() {
        // The same competition's token may be entered again after a reset: a counter
        // restarted from 1 would sit below the revision the server already holds for
        // this device and every upload would be refused with HTTP 409.
        store.nextClientRevision()
        val beforeReset = store.nextClientRevision()

        store.resetForNewCompetition()

        assertEquals(beforeReset, store.clientRevision())
        assertEquals(beforeReset + 1, store.nextClientRevision())
    }

    @Test
    fun theCutoffSourceIsByHandWithTheTestDevicesAnd5SecondsByDefault() {
        val loaded = store.load()
        assertEquals(SourceKind.HAND, loaded.cutoffSource)
        assertEquals(DeviceId.BOARDS, loaded.beamDevice) // the boards first (spec 003)
        assertEquals(emptyList<BoardPick>(), loaded.beamBoards)
        assertEquals(DeviceId.TEST_CHIPS, loaded.chipsDevice)
        assertEquals(5, loaded.deadTimeS)
    }

    @Test
    fun theCutoffSourceItsDevicesAndTheDeadTimeSurviveARestartAndANewCompetition() {
        store.save(
            store.load().copy(
                cutoffSource = SourceKind.CHIPS,
                beamDevice = DeviceId.TEST_BEAM,
                beamBoards = listOf(USB, RADIO),
                chipsDevice = DeviceId.LLRP,
                deadTimeS = 8,
            ),
        )
        store.resetForNewCompetition()
        val loaded = SettingsStore(RuntimeEnvironment.getApplication()).load()
        assertEquals(SourceKind.CHIPS, loaded.cutoffSource)
        assertEquals(DeviceId.TEST_BEAM, loaded.beamDevice)
        assertEquals(listOf(USB, RADIO), loaded.beamBoards)
        assertEquals(DeviceId.LLRP, loaded.chipsDevice)
        assertEquals(8, loaded.deadTimeS)
    }

    @Test
    fun aDeadTimeOutOfRangeLeavesTheStoredOne() {
        store.save(store.load().copy(deadTimeS = 8))
        store.save(store.load().copy(deadTimeS = 0))
        assertEquals(8, store.load().deadTimeS)
        store.save(store.load().copy(deadTimeS = 500))
        assertEquals(8, store.load().deadTimeS)
    }

    @Test
    fun aStoredDeviceOfTheWrongKindFallsBackToTheTestDevice() {
        RuntimeEnvironment
            .getApplication()
            .getSharedPreferences("chronometer_settings", Context.MODE_PRIVATE)
            .edit()
            .putString("beam_device", "LLRP")
            .commit()
        assertEquals(DeviceId.BOARDS, store.load().beamDevice)
    }

    @Test
    fun aBoardReadByAnOlderVersionIsThatBoardPicked() {
        val prefs =
            RuntimeEnvironment.getApplication().getSharedPreferences(
                "chronometer_settings",
                Context.MODE_PRIVATE,
            )
        prefs
            .edit()
            .putString("beam_device", "BLE_BEAM")
            .putString("beam_board_name", " beam-4103 ")
            .commit()
        val bluetooth = store.load()
        assertEquals(DeviceId.BOARDS, bluetooth.beamDevice)
        assertEquals(listOf(BoardPick(BoardLink.BLE, "beam-4103", "beam-4103")), bluetooth.beamBoards)
        prefs.edit().putString("beam_device", "USB_BEAM").commit()
        assertEquals(listOf(BoardPick(BoardLink.USB, USB_KEY, "USB")), store.load().beamBoards)
        prefs
            .edit()
            .putString("beam_device", "BLE_BEAM")
            .putString("beam_board_name", "")
            .commit()
        assertEquals(emptyList<BoardPick>(), store.load().beamBoards) // none named: none picked
        store.save(store.load().copy(beamBoards = listOf(RADIO)))
        assertEquals(listOf(RADIO), store.load().beamBoards) // saved once: the pick, not the old name
    }

    @Test
    fun aFreshInstallReadsPriority50AndKeepsOneSetThroughARestartAndANewCompetition() {
        assertEquals(PRIORITY_DEFAULT, store.load().priority)
        store.save(store.load().copy(priority = 2))
        assertEquals(2, SettingsStore(RuntimeEnvironment.getApplication()).load().priority)
        store.resetForNewCompetition()
        assertEquals(2, store.load().priority)
    }

    @Test
    fun aStoredPriorityOutOfRangeReadsAs50AndOneOutOfRangeIsNeverSaved() {
        settingsPrefs().edit().putInt("priority", 0).commit()
        assertEquals(PRIORITY_DEFAULT, store.load().priority)
        store.save(store.load().copy(priority = 7))
        store.save(store.load().copy(priority = 100))
        assertEquals(7, store.load().priority)
    }

    @Test
    fun aChangedPriorityRaisesTheRevisionAndMakesWhatTheSiteHoldsUnknownInOneSave() {
        store.recordSentPriority(50)
        val revision = store.clientRevision()
        store.save(store.load().copy(priority = 2))
        assertEquals(revision + 1, store.clientRevision())
        assertEquals(SENT_PRIORITY_UNKNOWN, store.sentPriority())
        val (settings, read) = store.loadWithRevision()
        assertEquals(2 to revision + 1, settings.priority to read)
    }

    @Test
    fun aSaveLeavingThePriorityChangesNoRevisionAndKeepsWhatTheSiteHolds() {
        store.recordSentPriority(50)
        val revision = store.clientRevision()
        store.save(store.load().copy(token = "another"))
        assertEquals(revision, store.clientRevision())
        assertEquals(50, store.sentPriority())
    }

    @Test
    fun aPriorityNeverSentStaysNoneWhenChanged() {
        assertEquals(null, store.sentPriority())
        store.save(store.load().copy(priority = 2))
        assertEquals(null, store.sentPriority())
    }

    @Test
    fun aNewCompetitionForgetsWhatTheLastEventsSiteTook() {
        store.recordSentPriority(2)
        store.resetForNewCompetition()
        assertEquals(null, store.sentPriority())
    }

    private fun settingsPrefs() =
        RuntimeEnvironment
            .getApplication()
            .getSharedPreferences("chronometer_settings", Context.MODE_PRIVATE)

    @Test
    fun aNewPrioritySavedWhileABatchTakesItsRevisionLosesNeitherStep() {
        val start = store.clientRevision()
        val rounds = 1_000
        // Each save changes the priority, so each raises the revision, as each batch does.
        val saves = thread { repeat(rounds) { store.save(store.load().copy(priority = 2 + it % 2)) } }
        val batches = thread { repeat(rounds) { store.nextClientRevision() } }
        saves.join()
        batches.join()
        assertEquals(start + 2 * rounds, store.clientRevision())
    }
}

private val USB = BoardPick(BoardLink.USB, USB_KEY, "beam-rp2040")
private val RADIO = BoardPick(BoardLink.BLE, "AA:BB:CC:DD:EE:FF", "beam-7c1c")
