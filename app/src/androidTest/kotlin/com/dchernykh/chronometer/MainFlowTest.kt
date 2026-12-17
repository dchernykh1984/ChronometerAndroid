package com.dchernykh.chronometer

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.dchernykh.chronometer.data.AppLanguage
import com.dchernykh.chronometer.data.CutoffEvent
import com.dchernykh.chronometer.data.CutoffRepository
import com.dchernykh.chronometer.data.PRIORITY_DEFAULT
import com.dchernykh.chronometer.data.SettingsStore
import com.dchernykh.chronometer.data.ThemeMode
import com.dchernykh.chronometer.io.Sidecar
import com.dchernykh.chronometer.service.RaceService
import com.dchernykh.chronometer.source.BoardTrouble
import com.dchernykh.chronometer.source.CutoffSource
import com.dchernykh.chronometer.source.DeviceId
import com.dchernykh.chronometer.source.SourceEvent
import com.dchernykh.chronometer.source.SourceKind
import com.dchernykh.chronometer.source.SourceState
import com.dchernykh.chronometer.ui.timeOfDay
import com.dchernykh.chronometer.util.LocaleContext
import com.dchernykh.chronometer.util.TimeFormatter
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * End-to-end UI smoke tests. They are layout-agnostic on purpose so the same
 * suite runs unchanged on both a phone and a tablet emulator profile
 * (`connectedAndroidTest` against each AVD). Recording is async (Room insert ->
 * Flow -> recomposition), so we wait until the row appears rather than relying on
 * waitForIdle, and check existence (the soft keyboard can cover the list).
 *
 * The soft keyboard / auto-focus can swallow the first input on the slower
 * tablet AVD, so [recordAndAwait] re-types the number until the field actually
 * holds it before pressing a record button. Settings (theme, finish mode, input
 * type, folder) apply reactively via the settings flow, so those tests avoid an
 * `Activity.recreate()` and run reliably on both profiles; only the language test
 * relies on the recreate the locale change itself triggers.
 */
@RunWith(AndroidJUnit4::class)
class MainFlowTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun resetBeforeTest() {
        clearAppData()
        resetStoredSettings()
        recreateAndSettle()
    }

    @After
    fun resetAfterTest() {
        RaceService.stop(appContext())
        clearAppData()
        resetStoredSettings()
    }

    /** Remove work history too, so a prior failure cannot leak diagnostics into another test. */
    private fun clearAppData() {
        val app = appContext() as ChronometerApp
        runBlocking {
            app.database.cutoffDao().deleteAll()
            // A waiting beam break would take the next test's Cutoff.
            app.database.beamDao().clearBreaks()
            app.database.chipDao().clearReads()
            app.database.passDao().clearPasses()
        }
        val workManager = WorkManager.getInstance(appContext())
        workManager.cancelAllWork().result.get()
        workManager.pruneWork().result.get()
    }

    /** Recreate the activity and wait until the fresh main screen is interactive. */
    private fun recreateAndSettle() {
        composeRule.activityRule.scenario.recreate()
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule.onAllNodesWithTag("numberField").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun numberFieldText(): String? = editableTextOf("numberField")

    private fun dsqReasonFieldText(): String? = editableTextOf("dsqReasonField")

    private fun editableTextOf(tag: String): String? =
        composeRule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.EditableText)
            ?.text

    /** Type into the number field and wait until it actually holds it, without recording. */
    private fun typePendingNumber(number: String) {
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule.onNodeWithTag("numberField").performTextReplacement(number)
            numberFieldText() == number
        }
    }

    private fun recordAndAwait(
        tag: String,
        number: String,
    ) {
        // Auto-focus / IME can swallow the first input on the slow tablet, which
        // would record an empty number; re-type until the field actually holds it.
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule.onNodeWithTag("numberField").performTextReplacement(number)
            numberFieldText() == number
        }
        // Likewise the record tap can be dropped; press until the row appears. Once
        // the press takes, the field is cleared so any extra tap is a no-op.
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule.onNodeWithTag(tag).performClick()
            composeRule.onAllNodesWithText(number).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun resetStoredSettings() {
        val store = SettingsStore(appContext())
        store.resetForNewCompetition()
        store.save(
            store.load().copy(
                token = "",
                pointNumber = 0,
                sendEnabled = false,
                numericInput = true,
                finishMode = false,
                themeMode = ThemeMode.SYSTEM,
                language = AppLanguage.EN,
                cutoffSource = SourceKind.HAND,
                beamDevice = DeviceId.TEST_BEAM,
                chipsDevice = DeviceId.TEST_CHIPS,
                deadTimeS = 5,
                // A test that saves its own leaves it for the next test and the next run otherwise.
                priority = PRIORITY_DEFAULT,
            ),
        )
    }

    private fun openSettings() {
        // A single tap can be dropped on the slow tablet: tapped until Settings is open.
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            val open = composeRule.onAllNodesWithTag("siteUrlField").fetchSemanticsNodes().isNotEmpty()
            if (!open) composeRule.onNodeWithTag("settingsButton").performClick()
            open
        }
        composeRule.onNodeWithTag("siteUrlField").assertIsDisplayed()
    }

    /**
     * Timing mode started, its Do Not Disturb hint shown: the toggle tapped until it shows, as a
     * single tap can be dropped on the slow tablet. Each tap is waited on before the next look,
     * so a tap that took is never followed by one that would stop it again.
     */
    private fun startTimingMode() {
        val hint = localizedString(AppLanguage.EN, R.string.timing_dnd_title)
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            val shown = composeRule.onAllNodesWithText(hint).fetchSemanticsNodes().isNotEmpty()
            if (!shown && !RaceService.runningState.value) {
                composeRule.onNodeWithTag("timingModeToggle").performClick()
            }
            shown
        }
    }

    /**
     * Tap Save until it took: the stored settings changed, or the screen closed (a save of no
     * change). A single tap can be dropped on the slow tablet, the settings then unsaved and the
     * test waiting for a screen that never comes; a language change keeps the screen, recreated.
     */
    private fun saveSettings() {
        val before = SettingsStore(appContext()).load()
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            // The store first: a saved language recreates the activity, and the screen is
            // looked at only while nothing is saved yet.
            val took =
                SettingsStore(appContext()).load() != before ||
                    composeRule.onAllNodesWithTag("saveButton").fetchSemanticsNodes().isEmpty()
            if (!took) composeRule.onNodeWithTag("saveButton").performScrollTo().performClick()
            took
        }
        composeRule.waitForIdle()
    }

    private fun replaceSettingsText(
        tag: String,
        text: String,
    ) {
        composeRule.onNodeWithTag(tag).performScrollTo().performTextReplacement(text)
    }

    private fun setToggle(
        tag: String,
        enabled: Boolean,
    ) {
        val target = if (enabled) ToggleableState.On else ToggleableState.Off
        // A single tap can be dropped on the slow tablet, leaving the setting
        // unchanged; keep tapping until the control actually reaches the target.
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            val node = composeRule.onNodeWithTag(tag).performScrollTo()
            if (node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState) == target) {
                true
            } else {
                node.performClick()
                false
            }
        }
    }

    private fun selectRadio(tag: String) {
        // A single tap can be dropped on the slow tablet, leaving the option
        // unselected; keep tapping until it actually reports itself selected.
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            val node = composeRule.onNodeWithTag(tag).performScrollTo()
            if (node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected) == true) {
                true
            } else {
                node.performClick()
                false
            }
        }
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitUntilGone(tag: String) {
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForTag(tag: String) {
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Wait until the tagged node reports itself selected (survives recompositions). */
    private fun waitUntilSelected(tag: String) {
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule
                .onNodeWithTag(tag)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Selected) == true
        }
    }

    private fun localizedString(
        language: AppLanguage,
        @StringRes stringRes: Int,
        vararg args: Any,
    ): String = LocaleContext.wrap(appContext(), language).getString(stringRes, *args)

    @Test
    fun recordingCutoffShowsItInLog() {
        recordAndAwait("cutoffButton", "70123")
        composeRule.onNodeWithText("70123").assertExists()
    }

    // The tap's moment is the cutoff's time: a store that waits delays the row, never its time.
    @Test
    fun aCutoffIsTimedAtTheTapThoughItIsStoredLater() {
        assertTimedAtTheTap("70777", tapWhileTheStoreWaits("70777"))
    }

    // A break the button showed, gone before the tap's store could give it the number: the
    // cutoff falls back to the tap's moment, not the break's and not the store's.
    @Test
    fun aCutoffWhoseBreakWentMeanwhileIsTimedAtTheTap() {
        val app = appContext() as ChronometerApp
        val breakMs = System.currentTimeMillis() - BREAK_AGO_MS
        runBlocking { app.beamRepository.add(listOf(SourceEvent.BeamBreak(1, breakMs))) }
        waitForText(
            localizedString(AppLanguage.EN, R.string.cutoff_at, timeOfDay(TimeFormatter.currentTimeString(breakMs))),
        )
        val tap =
            tapWhileTheStoreWaits("70778") {
                // The referee's Discard, while the store waits: gone before the store looks.
                runBlocking {
                    val shown = checkNotNull(app.database.beamDao().oldestBreakFrom(0))
                    app.beamRepository.discard(shown.id)
                }
            }
        assertTimedAtTheTap("70778", tap)
        // And the break stays gone, in Room and on the button: no later tap is timed at it.
        assertNull(runBlocking { app.database.beamDao().oldestBreakFrom(0) })
        waitUntilGone("pendingBreaks")
    }

    /**
     * Tap Cutoff for [number] while this test holds [CutoffRepository.mutationMutex], which a
     * source batch or a beam assignment holds in a race, so the tap's store waits for it; then
     * [inTheHold] runs, and the store goes on once the test lets go. The tap's moments on the
     * line's own scale, as the formatter writes them: just before it, and once it was seen.
     * [inTheHold] must not take the lock itself: it is not reentrant.
     */
    private fun tapWhileTheStoreWaits(
        number: String,
        inTheHold: () -> Unit = {},
    ): LongRange {
        typePendingNumber(number) // before the hold: only the tap and its store are held
        // Within a time: a lock some app work never lets go fails the test, not the whole run.
        runBlocking { withTimeout(AWAIT_MS) { CutoffRepository.mutationMutex.lock() } }
        try {
            val before = lineNow()
            // A press clears the field at once; one dropped is pressed again. A number the
            // keyboard changed or cleared is typed again, as recordAndAwait does, but only
            // before a press: that press may have taken, and typing and pressing again would be
            // another cutoff. An empty field is a press taken only once there was a press.
            var pressed = false
            composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
                if (numberFieldText() == number) {
                    composeRule.onNodeWithTag("cutoffButton").performClick()
                    pressed = true
                } else if (!pressed) {
                    composeRule.onNodeWithTag("numberField").performTextReplacement(number)
                }
                pressed && numberFieldText() == ""
            }
            val seen = lineNow()
            Thread.sleep(STORE_LATE_MS)
            // In Room, not on screen, which may lag: nothing stored yet, or the store was never
            // held up and the test would prove nothing.
            assertTrue("stored while the store was held", storedCutoffs().isEmpty())
            inTheHold()
            return before..seen
        } finally {
            // Let go whatever the test met: a failure must not hold up the next test.
            CutoffRepository.mutationMutex.unlock()
        }
    }

    /**
     * The time of the break waiting, as the app stored it: a source's break is moved onto the
     * clock the app keeps to world time (spec 003), which NTP may have set off the emulator's own.
     */
    private fun storedBreakTime(): String {
        val beams = (appContext() as ChronometerApp).database.beamDao()
        var stored: String? = null
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            stored = runBlocking { beams.oldestBreakFrom(0) }?.timeStr
            stored != null
        }
        return checkNotNull(stored)
    }

    /** The cutoffs in Room, which the hold's check and the final one both read. */
    private fun storedCutoffs() = runBlocking { (appContext() as ChronometerApp).database.cutoffDao().getAll() }

    /**
     * Now on the line's own scale, as the formatter writes a tap's moment: on the clock the app
     * keeps to world time (spec 003), which NTP may have moved off the emulator's own.
     */
    private fun lineNow(): Long {
        val kept = (appContext() as ChronometerApp).clockKeeper.clock.nowMs()
        return checkNotNull(TimeFormatter.millisOf(TimeFormatter.currentTimeString(kept)))
    }

    /** The one cutoff stored is [number]'s, timed within the moments of [tap]. */
    private fun assertTimedAtTheTap(
        number: String,
        tap: LongRange,
    ) {
        // No cutoff after the hold: a dropped press the field's clearing passed off as taken,
        // or a store that failed or never went on. Said as such, not left to a bare timeout.
        runCatching { waitForText(number) }.onFailure {
            throw AssertionError("no cutoff $number shown: its press was dropped, or its store failed", it)
        }
        val all = storedCutoffs()
        assertEquals("the cutoffs stored", listOf(number), all.map { it.number }) // one tap, one cutoff
        val stored = all.single()
        val at = checkNotNull(TimeFormatter.millisOf(stored.timeStr))
        val between = "${TimeFormatter.localTimeString(tap.first)} and ${TimeFormatter.localTimeString(tap.last)}"
        // A few tens of ms each side, for a clock corrected meanwhile: a time read once the
        // store goes on comes STORE_LATE_MS after the tap, far outside them.
        val within = tap.first - CLOCK_SLACK_MS..tap.last + CLOCK_SLACK_MS
        assertTrue("timed ${stored.timeStr}, tapped between $between", at in within)
    }

    @Test
    fun disqualificationShowsMarker() {
        recordAndAwait("dsqButton", "80123")
        composeRule.onNodeWithText("80123").assertExists()
        // Hermetic start means exactly one DSQ row - the one we just recorded.
        composeRule.onAllNodesWithText("DSQ").assertCountEquals(1)
    }

    @Test
    fun disqualificationWithReasonShowsReasonInLog() {
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule.onNodeWithTag("numberField").performTextReplacement("80124")
            numberFieldText() == "80124"
        }
        composeRule.onNodeWithTag("dsqReasonField").performTextReplacement("cut the course")
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule.onNodeWithTag("dsqButton").performClick()
            composeRule.onAllNodesWithText("80124").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("DSQ: cut the course").assertExists()
    }

    @Test
    fun theNumberTheReasonAndTheEditedNumberStopAt200Characters() {
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule.onNodeWithTag("numberField").performTextReplacement("1".repeat(250))
            numberFieldText() == "1".repeat(200)
        }
        composeRule.onNodeWithTag("dsqReasonField").performTextReplacement("x".repeat(250))
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) { dsqReasonFieldText() == "x".repeat(200) }
        recordAndAwait("cutoffButton", "70800")
        enterEditMode()
        composeRule.onNodeWithTag("editNumberField").performTextReplacement("2".repeat(250))
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) { editableTextOf("editNumberField") == "2".repeat(200) }
    }

    @Test
    fun opensSettingsScreen() {
        openSettings()
    }

    @Test
    fun backWithUnsavedChangesPromptsThenDiscards() {
        openSettings()
        replaceSettingsText("tokenField", "unsaved-token")
        composeRule.onNodeWithTag("backButton").performClick()

        waitForTag("unsavedChangesDialog")
        composeRule.onNodeWithTag("discardChangesButton").performClick()

        // Back on the main screen and the edit was NOT persisted.
        waitForTag("cutoffButton")
        assertEquals("", SettingsStore(appContext()).load().token)
    }

    @Test
    fun backWithUnsavedChangesCanSave() {
        openSettings()
        replaceSettingsText("tokenField", "saved-token")
        composeRule.onNodeWithTag("backButton").performClick()

        waitForTag("unsavedChangesDialog")
        composeRule.onNodeWithTag("saveChangesButton").performClick()

        waitForTag("cutoffButton")
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            SettingsStore(appContext()).load().token == "saved-token"
        }
    }

    @Test
    fun backWithoutChangesReturnsWithoutDialog() {
        openSettings()
        composeRule.onNodeWithTag("backButton").performClick()

        waitForTag("cutoffButton")
        assertTrue(composeRule.onAllNodesWithTag("unsavedChangesDialog").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun pendingNumberAndReasonSurviveSettingsBack() {
        typePendingNumber("70200")
        composeRule.onNodeWithTag("dsqReasonField").performTextReplacement("cut the course")
        openSettings()
        composeRule.onNodeWithTag("backButton").performClick()
        waitForTag("numberField")
        assertEquals("70200", numberFieldText())
        assertEquals("cut the course", dsqReasonFieldText())
    }

    @Test
    fun pendingNumberAndReasonSurviveSettingsSave() {
        typePendingNumber("70201")
        composeRule.onNodeWithTag("dsqReasonField").performTextReplacement("false start")
        openSettings()
        saveSettings()
        waitForTag("numberField")
        assertEquals("70201", numberFieldText())
        assertEquals("false start", dsqReasonFieldText())
    }

    @Test
    fun textNumberKeptVerbatimWhenInputSwitchedToNumeric() {
        // Text mode accepts letters, so enter an alphanumeric bib.
        openSettings()
        setToggle("numericInputSwitch", enabled = false)
        saveSettings()
        waitForTag("numberField")
        typePendingNumber("A12")
        // Switching the input type to numeric must not rewrite the pending value (A1).
        openSettings()
        setToggle("numericInputSwitch", enabled = true)
        saveSettings()
        waitForTag("numberField")
        assertEquals("A12", numberFieldText())
    }

    @Test
    fun logScrollsToTopAfterNewCutoff() {
        // Fill the log so it scrolls, then move away from the top.
        repeat(LOG_FILL) { i -> recordAndAwait("cutoffButton", (10_000 + i).toString()) }
        composeRule.onNodeWithTag("cutoffLog").performScrollToIndex(LOG_FILL - 1)
        composeRule.waitForIdle()

        // A new cutoff must bring the log back to the top so the latest is visible.
        recordAndAwait("cutoffButton", "55555")
        composeRule.onNodeWithText("55555").assertIsDisplayed()
    }

    @Test
    fun languageChoiceChangesSettingsText() {
        openSettings()
        selectRadio("langKk")

        // Saving a language change recreates the activity and stays on Settings.
        saveSettings()

        waitForText(localizedString(AppLanguage.KK, R.string.settings))
        waitUntilSelected("langKk")
        composeRule.onNodeWithTag("langKk").performScrollTo().assertIsSelected()
    }

    @Test
    fun aLanguageSavedByTheDownloadButtonIsApplied() {
        openSettings()
        selectRadio("langKk")
        selectRadio("sourceChips")
        // No site set: the download changes nothing and says so, in the language just saved.
        composeRule.onNodeWithTag("downloadStartProtocol").performScrollTo().performClick()
        waitForText(localizedString(AppLanguage.KK, R.string.settings))
        val noSite = localizedString(AppLanguage.KK, R.string.download_no_site)
        waitForText(localizedString(AppLanguage.KK, R.string.download_failed, noSite))
        assertEquals(AppLanguage.KK, SettingsStore(appContext()).load().language)
    }

    @Test
    fun themeChoiceIsAppliedAndReflectedInSettings() {
        openSettings()
        selectRadio("themeDark") // a single tap can be dropped on the slow tablet
        saveSettings()

        // The theme is reactive (no recreate); reopening shows it selected + stored.
        openSettings()
        waitUntilSelected("themeDark")
        composeRule.onNodeWithTag("themeDark").performScrollTo().assertIsSelected()
        assertEquals(ThemeMode.DARK, SettingsStore(appContext()).load().themeMode)
    }

    @Test
    fun theCutoffSourceItsDeviceAndTheDeadTimeAreChosenInTheSettings() {
        openSettings()
        selectRadio("sourceChips")
        composeRule.onNodeWithTag("deviceLLRP").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("deviceTEST_CHIPS").performScrollTo().assertIsSelected()
        waitForText(localizedString(AppLanguage.EN, R.string.dead_time, 1, 120))
        // A cleared field reads 0, out of range: nothing can be saved until it is fixed.
        replaceSettingsText("deadTimeField", "")
        composeRule.onNodeWithTag("saveButton").performScrollTo().assertIsNotEnabled()
        // What is typed next is the dead time, not ten times it.
        composeRule.onNodeWithTag("deadTimeField").performTextInput("3")
        assertEquals("3", editableTextOf("deadTimeField"))
        replaceSettingsText("deadTimeField", "")
        composeRule.onNodeWithTag("downloadStartProtocol").performScrollTo().assertIsNotEnabled()
        // Out of chips the field is hidden and holds Save back no more.
        selectRadio("sourceHand")
        composeRule.onNodeWithTag("saveButton").performScrollTo().assertIsEnabled()
        selectRadio("sourceChips")
        replaceSettingsText("deadTimeField", "8")
        saveSettings()

        val saved = SettingsStore(appContext()).load()
        assertEquals(SourceKind.CHIPS, saved.cutoffSource)
        assertEquals(DeviceId.TEST_CHIPS, saved.chipsDevice)
        assertEquals(8, saved.deadTimeS)
    }

    @Test
    fun aPriorityOutOfItsRangeHoldsTheUnsavedChangesDialogsSaveBackToo() {
        openSettings()
        replaceSettingsText("priorityField", "")
        composeRule.onNodeWithTag("backButton").performClick()

        waitForTag("unsavedChangesDialog")
        composeRule.onNodeWithTag("saveChangesButton").assertIsNotEnabled()
        composeRule.onNodeWithTag("discardChangesButton").performClick()

        waitForTag("cutoffButton")
        assertEquals(PRIORITY_DEFAULT, SettingsStore(appContext()).load().priority)
    }

    @Test
    fun aSidecarThatCannotBeWrittenIsWarnedOfApartFromTheFileWarningUntilItIs() {
        val app = appContext() as ChronometerApp
        val folder = File(app.cacheDir, "ui-sidecar-${System.nanoTime()}")
        app.settingsStore.save(app.settingsStore.load().copy(folderPath = folder.path))
        // A folder in its place, not empty, which no write replaces.
        val inTheWay = File(folder, Sidecar.NAME).apply { mkdirs() }
        File(inTheWay, "x").writeText("x")
        recreateAndSettle()

        recordAndAwait("cutoffButton", "70801")
        waitForTag("sidecarWarning")
        composeRule.onNodeWithTag("backupWarning").assertDoesNotExist()

        inTheWay.deleteRecursively()
        recordAndAwait("cutoffButton", "70802")
        waitUntilGone("sidecarWarning")
        assertTrue(File(folder, Sidecar.NAME).isFile)
    }

    @Test
    fun thePriorityIsAWholeNumberOfItsRangeAndARefusalSaysWhy() {
        openSettings()
        waitForText(localizedString(AppLanguage.EN, R.string.priority, 1, 99))
        assertEquals("50", editableTextOf("priorityField"))
        // Cleared, it reads 0: refused aloud, and nothing can be saved until it is fixed.
        replaceSettingsText("priorityField", "")
        waitForText(localizedString(AppLanguage.EN, R.string.priority_refused, 1, 99))
        composeRule.onNodeWithTag("saveButton").performScrollTo().assertIsNotEnabled()
        // A third digit is kept and refused, not cut to the first two.
        replaceSettingsText("priorityField", "100")
        assertEquals("100", editableTextOf("priorityField"))
        composeRule.onNodeWithTag("saveButton").performScrollTo().assertIsNotEnabled()
        // A point or a minus is kept as typed and refused, not dropped: "1.5" never reads 15, nor "-5" 5.
        for (typed in listOf("1.5", "-5")) {
            replaceSettingsText("priorityField", typed)
            assertEquals(typed, editableTextOf("priorityField"))
            waitForText(localizedString(AppLanguage.EN, R.string.priority_refused, 1, 99))
            composeRule.onNodeWithTag("saveButton").performScrollTo().assertIsNotEnabled()
        }
        replaceSettingsText("priorityField", "7")
        waitForText(localizedString(AppLanguage.EN, R.string.priority_hint))
        saveSettings()

        assertEquals(7, SettingsStore(appContext()).load().priority)
    }

    @Test
    fun finishModeRecordsFinish() {
        openSettings()
        setToggle("finishModeCheckbox", enabled = true)
        saveSettings()

        recordAndAwait("cutoffButton", "93123")
        composeRule.onNodeWithText(CutoffEvent.FINISH).assertExists()
    }

    @Test
    fun textNumberInputAllowsLetters() {
        openSettings()
        setToggle("numericInputSwitch", enabled = false)
        saveSettings()

        recordAndAwait("cutoffButton", "A12")
        composeRule.onNodeWithText("A12").assertExists()
    }

    @Test
    fun newCompetitionClearsStateAndKeepsBackups() {
        val context = appContext()
        val number = "99123"
        val folder = File(context.cacheDir, "ui-competition-${System.nanoTime()}").apply { mkdirs() }
        val resultsFile = File(folder, "results.txt")
        val backupDir = File(folder, "backup")

        openSettings()
        replaceSettingsText("folderField", folder.absolutePath)
        replaceSettingsText("tokenField", "ui-token")
        replaceSettingsText("pointField", "7")
        saveSettings()
        recordAndAwait("cutoffButton", number)
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            backupDir.listFiles()?.isNotEmpty() == true
        }

        openSettings()
        composeRule.onNodeWithTag("newCompetitionButton").performScrollTo().performClick()
        // Nothing waits to be sent: the confirmation as it always was.
        waitForText(localizedString(AppLanguage.EN, R.string.new_competition_confirm))
        composeRule.onNodeWithTag("confirmNewCompetition").performClick()
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            val settings = SettingsStore(context).load()
            settings.token.isEmpty() &&
                settings.pointNumber == 0 &&
                resultsFile.exists() &&
                resultsFile.readText() == ""
        }

        assertEquals("", resultsFile.readText())
        assertTrue(backupDir.listFiles()?.isNotEmpty() == true)
        composeRule.onNodeWithTag("backButton").performClick()
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule.onAllNodesWithText(number).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun uploadWork(): List<WorkInfo> =
        WorkManager.getInstance(appContext()).getWorkInfosForUniqueWork("chronometer_upload").get()

    /** New competition tapped until its dialog shows [text]: a single tap can be dropped on the slow tablet. */
    private fun openNewCompetitionDialog(text: String) {
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            val open = composeRule.onAllNodesWithTag("newCompetitionDialog").fetchSemanticsNodes().isNotEmpty()
            if (!open) composeRule.onNodeWithTag("newCompetitionButton").performScrollTo().performClick()
            open
        }
        waitForText(text)
    }

    /** A button of the New competition dialog tapped until the dialog is gone. */
    private fun closeNewCompetitionDialogWith(buttonTag: String) {
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            val open = composeRule.onAllNodesWithTag("newCompetitionDialog").fetchSemanticsNodes().isNotEmpty()
            // A tap as the dialog closes finds no window to go to: a try, not a failure.
            if (open) runCatching { composeRule.onNodeWithTag(buttonTag).performClick() }
            !open
        }
    }

    @Test
    fun newCompetitionWithAnUploadNotThroughAsksToWaitOrReset() {
        // A refused connection: the upload waits to retry, not through.
        configureTestUpload("http://127.0.0.1:1")
        recordAndAwait("cutoffButton", "70700")
        waitForTag("uploadError")
        openSettings()
        val notThrough = localizedString(AppLanguage.EN, R.string.new_competition_upload_not_through)

        openNewCompetitionDialog(notThrough)
        composeRule
            .onNodeWithTag("dismissNewCompetition")
            .assertTextContains(localizedString(AppLanguage.EN, R.string.new_competition_wait))
        composeRule
            .onNodeWithTag("confirmNewCompetition")
            .assertTextContains(localizedString(AppLanguage.EN, R.string.new_competition_reset))
        closeNewCompetitionDialogWith("dismissNewCompetition")
        // Wait changes nothing: the token, the cutoff and its upload stay.
        assertEquals("ui-secret", SettingsStore(appContext()).load().token)
        assertEquals(listOf("70700"), storedCutoffs().map { it.number })
        assertTrue(uploadWork().none { it.state.isFinished })

        openNewCompetitionDialog(notThrough)
        closeNewCompetitionDialogWith("confirmNewCompetition")
        // Reset drops the upload and starts the new competition.
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            SettingsStore(appContext()).load().token.isEmpty() &&
                uploadWork().all { it.state == WorkInfo.State.CANCELLED }
        }
        assertTrue(storedCutoffs().isEmpty())
        composeRule.onNodeWithTag("backButton").performClick()
        val idle = localizedString(AppLanguage.EN, R.string.diag_upload_idle)
        waitForText(idle)
        composeRule.onNodeWithTag("uploadStatus").assertTextContains(idle)
    }

    @Test
    fun recordingWorksWhileEventServiceActive() {
        // Start the foreground service directly (no permission dialog), then record.
        val context = ApplicationProvider.getApplicationContext<Context>()
        RaceService.start(context)
        try {
            recordAndAwait("cutoffButton", "90123")
            composeRule.onNodeWithText("90123").assertExists()
        } finally {
            RaceService.stop(context)
        }
    }

    @Test
    fun timingButtonReflectsServiceStateAcrossRecreate() {
        val stopLabel = localizedString(AppLanguage.EN, R.string.timing_mode_stop)
        RaceService.start(appContext())
        try {
            // The real service state drives the button, not a local UI flag.
            waitForText(stopLabel)
            recreateAndSettle()
            waitForText(stopLabel)
        } finally {
            RaceService.stop(appContext())
        }
    }

    @Test
    fun aHandCutoffRecordsWhileAFailingSourceRestarts() {
        val controller = (appContext() as ChronometerApp).sourceController
        val builtIn = controller.sourceFor
        controller.sourceFor = { CutoffSource { flow { error("no beam") } } }
        openSettings()
        selectRadio("sourceBeam")
        saveSettings()
        grantTimingLeave()
        startTimingMode()
        try {
            composeRule.onNodeWithTag("timingOnDialogOk").performClick()
            composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
                controller.status.value.state is SourceState.Restarting
            }
            recordAndAwait("cutoffButton", "77")
            composeRule.onNodeWithText("77").assertExists()
            composeRule.onNodeWithTag("sourceLine").assertExists()
        } finally {
            RaceService.stop(appContext())
            controller.sourceFor = builtIn
        }
    }

    @Test
    fun aBeamBoardsTroubleIsSaidOnTheMainScreenAndAHandCutoffStillRecords() {
        val controller = (appContext() as ChronometerApp).sourceController
        val builtIn = controller.sourceFor
        controller.sourceFor = {
            CutoffSource {
                flow {
                    emit(SourceEvent.Board(BoardTrouble.NotFound))
                    awaitCancellation()
                }
            }
        }
        openSettings()
        selectRadio("sourceBeam")
        saveSettings()
        grantTimingLeave()
        startTimingMode()
        try {
            composeRule.onNodeWithTag("timingOnDialogOk").performClick()
            waitForText(localizedString(AppLanguage.EN, R.string.source_board_not_found))
            recordAndAwait("cutoffButton", "88")
            composeRule.onNodeWithText("88").assertExists()
        } finally {
            RaceService.stop(appContext())
            controller.sourceFor = builtIn
        }
    }

    @Test
    fun aBeamBreakWaitsForTheNumberAndTheCutoffTakesItsTime() {
        val controller = (appContext() as ChronometerApp).sourceController
        val builtIn = controller.sourceFor
        val breakMs = System.currentTimeMillis() - BREAK_AGO_MS
        controller.sourceFor = {
            CutoffSource {
                flow {
                    emit(SourceEvent.BeamBreak(1, breakMs))
                    awaitCancellation()
                }
            }
        }
        openSettings()
        selectRadio("sourceBeam")
        saveSettings()
        grantTimingLeave()
        startTimingMode()
        try {
            composeRule.onNodeWithTag("timingOnDialogOk").performClick()
            val breakTime = storedBreakTime()
            waitForText(localizedString(AppLanguage.EN, R.string.cutoff_at, timeOfDay(breakTime)))
            typePendingNumber("15")
            // The log shows the break's full time once the tap has taken; a repeat tap
            // finds the field empty and records nothing.
            composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
                composeRule.onNodeWithTag("cutoffButton").performClick()
                composeRule.onAllNodesWithText(breakTime).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("15").assertExists()
            waitUntilGone("pendingBreaks")
            composeRule.onNodeWithText(localizedString(AppLanguage.EN, R.string.cutoff)).assertExists()
        } finally {
            RaceService.stop(appContext())
            controller.sourceFor = builtIn
        }
    }

    @Test
    fun aDsqKeepsTheTapTimeAndADiscardedBreakLeavesTheQueue() {
        val breakMs = System.currentTimeMillis() - BREAK_AGO_MS
        val breakTime = TimeFormatter.currentTimeString(breakMs)
        runBlocking { (appContext() as ChronometerApp).beamRepository.add(listOf(SourceEvent.BeamBreak(1, breakMs))) }
        val label = localizedString(AppLanguage.EN, R.string.cutoff_at, timeOfDay(breakTime))
        waitForText(label)
        recordAndAwait("dsqButton", "81")
        waitForText("DSQ")
        composeRule.onAllNodesWithText(breakTime).assertCountEquals(0)
        composeRule.onNodeWithText(label).assertExists()
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            val asked = composeRule.onAllNodesWithTag("confirmDiscardBreak").fetchSemanticsNodes().isNotEmpty()
            if (!asked) composeRule.onNodeWithTag("discardBreak").performClick()
            asked
        }
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            if (composeRule.onAllNodesWithTag("confirmDiscardBreak").fetchSemanticsNodes().isNotEmpty()) {
                composeRule.onNodeWithTag("confirmDiscardBreak").performClick()
            }
            composeRule.onAllNodesWithTag("pendingBreaks").fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithText(localizedString(AppLanguage.EN, R.string.cutoff)).assertExists()
    }

    @Test
    fun theChipsLineOpensTheMapAndReloadReadsANewStartTxt() {
        val app = appContext() as ChronometerApp
        val folder = File(app.cacheDir, "ui-chips-${System.nanoTime()}").apply { mkdirs() }
        val start = File(folder, "start.txt")

        fun line(
            bib: String,
            chips: String,
        ) = "$bib#R#M#3#1#1990#T#C##0 0:0:0.000#r#$chips#\n"
        start.writeText(line("15", "A1,X9") + line("16", "B1,x9"))
        // Another folder in the settings makes the app read its start.txt.
        app.settingsStore.save(app.settingsStore.load().copy(folderPath = folder.path))
        openSettings()
        selectRadio("sourceChips")
        saveSettings()
        waitForText(localizedString(AppLanguage.EN, R.string.chips_map_summary, 2, 2, 1))
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            if (composeRule.onAllNodesWithTag("chipsSummary").fetchSemanticsNodes().isEmpty()) {
                composeRule.onNodeWithTag("chipsOpen").performClick()
            }
            composeRule.onAllNodesWithTag("chipsSummary").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("X9: 15, 16").assertExists()
        start.writeText(line("15", "A1"))
        val noConflicts = localizedString(AppLanguage.EN, R.string.chips_no_conflicts)
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule.onNodeWithTag("reloadStartProtocol").performClick()
            composeRule.onAllNodesWithText(noConflicts).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("chipsBackButton").performClick()
        waitForTag("numberField")
    }

    @Test
    fun anUnknownChipIsListedUntilANewStartTxtTimesIt() {
        val app = appContext() as ChronometerApp
        val folder = File(app.cacheDir, "ui-unknown-${System.nanoTime()}").apply { mkdirs() }
        val start = File(folder, "start.txt")

        fun line(
            bib: String,
            chips: String,
        ) = "$bib#R#M#3#1#1990#T#C##0 0:0:0.000#r#$chips#\n"
        start.writeText(line("15", "A1"))
        app.settingsStore.save(app.settingsStore.load().copy(folderPath = folder.path))
        openSettings()
        selectRadio("sourceChips")
        saveSettings()
        waitForText(localizedString(AppLanguage.EN, R.string.chips_map_summary, 1, 1, 0))
        runBlocking { app.chipRepository.apply(listOf(SourceEvent.ChipRead("x-9", System.currentTimeMillis()))) }
        waitForText(localizedString(AppLanguage.EN, R.string.chips_unknown_count, 1))
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            if (composeRule.onAllNodesWithTag("unknownChip").fetchSemanticsNodes().isEmpty()) {
                composeRule.onNodeWithTag("chipsLine").performClick()
            }
            composeRule.onAllNodesWithTag("unknownChip").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("unknownChip").assertTextContains("X9", substring = true)
        start.writeText(line("15", "A1") + line("22", "X9"))
        val noneUnknown = localizedString(AppLanguage.EN, R.string.chips_no_unknown)
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule.onNodeWithTag("reloadStartProtocol").performClick()
            composeRule.onAllNodesWithText(noneUnknown).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("chipsBackButton").performClick()
        waitForText("22")
    }

    @Test
    fun theDownloadButtonSavesThenFetchesStartTxtAndSaysWhatItLoaded() {
        val app = appContext() as ChronometerApp
        val folder = File(app.cacheDir, "ui-download-${System.nanoTime()}").apply { mkdirs() }
        File(folder, "start.txt").writeText("old#line#\n")
        val asked = AtomicReference<String>()
        val lines = listOf("15#R#M#3#1#1990#T#C##0 0:0:0.000#r#A1,X9#", "16#R#M#3#1#1990#T#C##0 0:0:0.000#r#B1,X9#")
        val body = """{"devices":[{"items":["${lines[0]}","${lines[1]}"]}]}""".toByteArray()
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = AWAIT_MS.toInt()
            thread(name = "start-list", isDaemon = true) {
                server.accept().use { socket ->
                    socket.soTimeout = AWAIT_MS.toInt()
                    val reader = socket.getInputStream().bufferedReader()
                    asked.set(reader.readLine())
                    while (!reader.readLine().isNullOrEmpty()) {
                        // the request's headers
                    }
                    socket.getOutputStream().write(
                        (
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                        ).toByteArray() + body,
                    )
                }
            }
            app.settingsStore.save(
                app.settingsStore.load().copy(
                    folderPath = folder.path,
                    siteUrl = "http://127.0.0.1:${server.localPort}",
                    token = "ui-secret",
                ),
            )
            openSettings()
            selectRadio("sourceChips")
            composeRule.onNodeWithTag("downloadStartProtocol").performScrollTo().performClick()
            val done = localizedString(AppLanguage.EN, R.string.download_done, 2, 2, 2, 1)
            composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
                composeRule
                    .onAllNodes(hasTestTag("downloadState") and hasText(done, substring = true))
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeRule.onNodeWithTag("downloadState").assertTextContains("X9 (15, 16)", substring = true)
            assertEquals("GET /api/v1/start-list/?competition_token=ui-secret HTTP/1.1", asked.get())
            assertEquals(lines, File(folder, "start.txt").readLines())
            val kept = File(folder, "backup").listFiles().orEmpty().filter { it.name.startsWith("start-") }
            assertEquals(listOf("old#line#\n"), kept.map { it.readText() })
            // The press saved the form: chips are the source now.
            assertEquals(SourceKind.CHIPS, app.settingsStore.load().cutoffSource)
        }
    }

    @Test
    fun enablingTimingModeShowsDoNotDisturbHint() {
        grantTimingLeave()
        startTimingMode()
        try {
            composeRule.onNodeWithTag("timingOnDialogOk").performClick()
        } finally {
            RaceService.stop(appContext())
        }
    }

    private fun tapLogButton(tag: String) {
        // In landscape the soft keyboard from an edited field can push a log button
        // below the fold. Scrolling it into the log's viewport (which sits above the
        // keyboard thanks to adjustResize) makes it tappable without Espresso, whose
        // root-focus wait is itself flaky on a busy emulator.
        composeRule.onNodeWithTag("cutoffLog").performScrollToNode(hasTestTag(tag))
        composeRule.onNodeWithTag(tag).performClick()
    }

    private fun enterEditMode() {
        // Tap the row's Edit button until the edit controls appear (a single tap can
        // be dropped on the slow tablet, and the button is gone once editing starts).
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            val inEdit = composeRule.onAllNodesWithTag("editSaveButton").fetchSemanticsNodes().isNotEmpty()
            if (!inEdit && composeRule.onAllNodesWithTag("editButton").fetchSemanticsNodes().isNotEmpty()) {
                tapLogButton("editButton")
            }
            inEdit
        }
    }

    private fun tapUntilEditClosed(buttonTag: String) {
        // Tap an edit-row exit button (Save/Discard) until the row leaves edit mode;
        // a single tap can be dropped on the slow tablet, and the button is gone once
        // editing ends.
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            val editing = composeRule.onAllNodesWithTag("editSaveButton").fetchSemanticsNodes().isNotEmpty()
            if (editing && composeRule.onAllNodesWithTag(buttonTag).fetchSemanticsNodes().isNotEmpty()) {
                tapLogButton(buttonTag)
            }
            !editing
        }
    }

    @Test
    fun uploadFailureShowsServerReasonAfterActivityRecreation() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = AWAIT_MS.toInt()
            thread(name = "upload-error-response", isDaemon = true) {
                server.accept().use { socket ->
                    socket.soTimeout = AWAIT_MS.toInt()
                    val reader = socket.getInputStream().bufferedReader()
                    var contentLength = 0
                    var line = reader.readLine()
                    while (!line.isNullOrEmpty()) {
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = line.substringAfter(':').trim().toInt()
                        }
                        line = reader.readLine()
                    }
                    repeat(contentLength) { reader.read() }
                    val body = "Unknown competition token"
                    socket.getOutputStream().write(
                        (
                            "HTTP/1.1 400 Bad Request\r\nContent-Length: ${body.length}\r\n" +
                                "Connection: close\r\n\r\n$body"
                        ).toByteArray(),
                    )
                }
            }
            configureTestUpload("http://127.0.0.1:${server.localPort}")
            recordAndAwait("cutoffButton", "70400")
            waitForTag("uploadError")
            composeRule.onNodeWithTag("uploadError").assertTextContains("HTTP 400", substring = true)
            composeRule.onNodeWithTag("uploadError").assertTextContains("Unknown competition token", substring = true)
            recreateAndSettle()
            waitForTag("uploadError")
            composeRule.onNodeWithTag("uploadError").assertIsDisplayed()
            composeRule.onNodeWithTag("uploadStatus").assertTextContains("Upload: error")
        }
    }

    @Test
    fun networkErrorShowsTheReasonWhileWaitingForRetry() {
        configureTestUpload("http://127.0.0.1:1")
        recordAndAwait("cutoffButton", "70500")
        waitForTag("uploadError")
        composeRule.onNodeWithTag("uploadError").assertTextContains("ConnectException", substring = true)
        composeRule.onNodeWithTag("uploadStatus").assertTextContains("Upload: queued")
    }

    private fun configureTestUpload(siteUrl: String) {
        val app = appContext() as ChronometerApp
        app.settingsStore.save(
            app.settingsStore.load().copy(siteUrl = siteUrl, token = "ui-secret", sendEnabled = true),
        )
        recreateAndSettle()
    }

    private fun openDeleteDialog() {
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            val open = composeRule.onAllNodesWithTag("deleteCutoffDialog").fetchSemanticsNodes().isNotEmpty()
            if (!open) tapLogButton("editDeleteButton")
            open
        }
    }

    @Test
    fun deleteIsHiddenUntilEditingAndCancellationKeepsTheSavedCutoffAndDraft() {
        recordAndAwait("cutoffButton", "70600")
        composeRule.onAllNodesWithTag("editDeleteButton").assertCountEquals(0)
        val app = appContext() as ChronometerApp
        val original =
            runBlocking {
                app.database
                    .cutoffDao()
                    .getAll()
                    .single()
            }
        enterEditMode()
        composeRule.onNodeWithTag("editNumberField").performTextReplacement("70699")
        openDeleteDialog()
        composeRule
            .onNodeWithText(
                LocaleContext.wrap(app, AppLanguage.EN).getString(
                    R.string.delete_cutoff_confirm,
                    original.number,
                    original.timeStr,
                ),
            ).assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            val open = composeRule.onAllNodesWithTag("cancelDeleteCutoff").fetchSemanticsNodes().isNotEmpty()
            if (open) composeRule.onNodeWithTag("cancelDeleteCutoff").performClick()
            !open
        }
        assertEquals(listOf(original), runBlocking { app.database.cutoffDao().getAll() })
        composeRule.onNodeWithTag("editNumberField").assertTextContains("70699")
        tapUntilEditClosed("editDiscardButton")
        waitForText("70600")
    }

    @Test
    fun confirmedDeletionOfTheLastCutoffWritesBeforeAndAfterBackups() {
        val app = appContext() as ChronometerApp
        val folder = File(app.cacheDir, "ui-delete-${System.nanoTime()}")
        app.settingsStore.save(app.settingsStore.load().copy(folderPath = folder.path))
        recreateAndSettle()
        recordAndAwait("cutoffButton", "70610")
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            File(folder, "backup").listFiles()?.size == 1
        }
        val row =
            runBlocking {
                app.database
                    .cutoffDao()
                    .getAll()
                    .single()
            }
        enterEditMode()
        openDeleteDialog()
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            val open = composeRule.onAllNodesWithTag("confirmDeleteCutoff").fetchSemanticsNodes().isNotEmpty()
            // A tap as the dialog closes finds no window to go to: a try, not a failure.
            if (open) runCatching { composeRule.onNodeWithTag("confirmDeleteCutoff").performClick() }
            !open
        }
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            File(folder, "backup").listFiles()?.size == 3
        }
        assertTrue(
            runBlocking {
                app.database
                    .cutoffDao()
                    .getAll()
                    .isEmpty()
            },
        )
        assertEquals("", File(folder, "results.txt").readText())
        assertTrue(File(folder, "backup/${row.id}-1.txt").readText().contains("70610#"))
        assertEquals("", File(folder, "backup/${row.id}-2.txt").readText())
        waitForText(localizedString(AppLanguage.EN, R.string.log_empty))
    }

    @Test
    fun failedPreDeleteBackupShowsAnErrorAndKeepsTheCutoff() {
        val app = appContext() as ChronometerApp
        val folder = File(app.cacheDir, "ui-delete-blocked-${System.nanoTime()}")
        folder.writeText("blocked")
        app.settingsStore.save(app.settingsStore.load().copy(folderPath = folder.path))
        recreateAndSettle()
        recordAndAwait("cutoffButton", "70620")
        val original =
            runBlocking {
                app.database
                    .cutoffDao()
                    .getAll()
                    .single()
            }
        enterEditMode()
        openDeleteDialog()
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            val failed = composeRule.onAllNodesWithTag("deleteCutoffError").fetchSemanticsNodes().isNotEmpty()
            if (!failed) composeRule.onNodeWithTag("confirmDeleteCutoff").performClick()
            failed
        }
        composeRule.onNodeWithTag("deleteCutoffError").assertIsDisplayed()
        assertEquals(listOf(original), runBlocking { app.database.cutoffDao().getAll() })
    }

    @Test
    fun editingACutoffSavesNewNumberAndTime() {
        recordAndAwait("cutoffButton", "70300")
        enterEditMode()
        composeRule.onNodeWithTag("editNumberField").performTextReplacement("70301")
        composeRule.onNodeWithTag("editTimeField").performTextReplacement("1 2:3:4.005")
        tapUntilEditClosed("editSaveButton")

        waitForText("70301")
        composeRule.onNodeWithText("70301").assertExists()
        composeRule.onNodeWithText("1 2:3:4.005").assertExists()
        composeRule.onAllNodesWithText("70300").assertCountEquals(0)
    }

    @Test
    fun discardingAnEditKeepsTheOriginalValues() {
        recordAndAwait("cutoffButton", "70310")
        enterEditMode()
        composeRule.onNodeWithTag("editNumberField").performTextReplacement("70399")
        tapUntilEditClosed("editDiscardButton")

        waitForText("70310")
        composeRule.onNodeWithText("70310").assertExists()
        composeRule.onAllNodesWithText("70399").assertCountEquals(0)
    }

    @Test
    fun editWithInvalidTimeCannotBeSaved() {
        recordAndAwait("cutoffButton", "70320")
        enterEditMode()
        composeRule.onNodeWithTag("editTimeField").performTextReplacement("bad time")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editSaveButton").assertIsNotEnabled()
    }

    @Test
    fun editWithALoneLineBreakCannotBeSaved() {
        // Digits-only input drops U+0085 before the check: text input lets it through.
        openSettings()
        setToggle("numericInputSwitch", enabled = false)
        saveSettings()
        recordAndAwait("cutoffButton", "A1")
        enterEditMode()
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule.onNodeWithTag("editNumberField").performTextReplacement("\u0085")
            editableTextOf("editNumberField") == "\u0085"
        }
        composeRule.onNodeWithTag("editSaveButton").assertIsNotEnabled()
        composeRule.waitUntil(timeoutMillis = AWAIT_MS) {
            composeRule.onNodeWithTag("editNumberField").performTextReplacement("7")
            editableTextOf("editNumberField") == "7"
        }
        composeRule.onNodeWithTag("editSaveButton").assertIsEnabled()
    }

    @Test
    fun newCutoffsCanBeRecordedWhileAnotherRowIsBeingEdited() {
        recordAndAwait("cutoffButton", "70330")
        enterEditMode()
        composeRule.onNodeWithTag("editNumberField").performTextReplacement("70331")

        // A new cutoff can still be recorded while the earlier row is mid-edit.
        recordAndAwait("cutoffButton", "70340")

        composeRule.onNodeWithText("70340").assertExists()
        // The earlier row is still being edited (it just slid down under the new one).
        composeRule.onNodeWithTag("cutoffLog").performScrollToNode(hasTestTag("editSaveButton"))
        composeRule.onNodeWithTag("editSaveButton").assertExists()
    }

    /** What timing mode asks leave for, given: its notification, and the location for GNSS's time. */
    private fun grantTimingLeave() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val leave =
            listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION) +
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    listOf(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    emptyList()
                }
        leave.forEach { automation.grantRuntimePermission(appContext().packageName, it) }
    }

    private companion object {
        // The tablet AVD is markedly slower; give the async record -> Room -> Flow
        // pipeline and recompositions generous headroom.
        const val AWAIT_MS = 20_000L

        /** A break this long ago has a time no tap during the test can have. */
        const val BREAK_AGO_MS = 60_000L

        /**
         * How long a store is held up after its tap: an unheld one is in Room well before, and
         * a time read once the store goes on comes out this much after the tap was seen.
         */
        const val STORE_LATE_MS = 500L

        /** Allowed around a tap's moments for the wall clock set meanwhile: far less than [STORE_LATE_MS]. */
        const val CLOCK_SLACK_MS = 50L

        // Enough rows to make the log scrollable on either profile.
        const val LOG_FILL = 12
    }
}
