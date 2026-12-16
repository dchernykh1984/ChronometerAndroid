package com.dchernykh.chronometer.ui

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dchernykh.chronometer.R
import com.dchernykh.chronometer.data.CUTOFF_TEXT_LIMIT
import com.dchernykh.chronometer.data.CutoffEntity
import com.dchernykh.chronometer.data.CutoffEvent
import com.dchernykh.chronometer.data.keepsANumber
import com.dchernykh.chronometer.service.RaceService
import com.dchernykh.chronometer.util.TimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: ChronometerViewModel,
    onOpenSettings: () -> Unit,
    onOpenChips: () -> Unit,
    number: String,
    onNumberChange: (String) -> Unit,
    dsqReason: String,
    onDsqReasonChange: (String) -> Unit,
) {
    val cutoffs by viewModel.cutoffs.collectAsStateWithLifecycle()
    val uploadDiagnostics by viewModel.uploadDiagnostics.collectAsStateWithLifecycle()
    val backupFailed by viewModel.backupFailed.collectAsStateWithLifecycle()
    val sidecarFailed by viewModel.sidecarFailed.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val sourceStatus by viewModel.sourceStatus.collectAsStateWithLifecycle()
    val pendingBreaks by viewModel.pendingBreaks.collectAsStateWithLifecycle()
    val startProtocol by viewModel.startProtocol.collectAsStateWithLifecycle()
    val unknownChips by viewModel.unknownChips.collectAsStateWithLifecycle()
    val clockNews by viewModel.clockNews.collectAsStateWithLifecycle()
    val focusRequester = remember { FocusRequester() }
    val logState = rememberLazyListState()
    // Landscape has little vertical room, so shrink the input controls to keep the
    // cutoff log on screen.
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    // Keep the newest cutoff in view: jump the log back to the top on each new one.
    LaunchedEffect(cutoffs.firstOrNull()?.id) {
        if (cutoffs.isNotEmpty()) {
            logState.animateScrollToItem(0)
        }
    }

    val context = LocalContext.current
    // Source of truth is the real service, so the button is correct across
    // recompositions, navigation, recreate and START_STICKY restarts.
    val timingModeOn by RaceService.runningState.collectAsStateWithLifecycle()
    var showTimingOnDialog by remember { mutableStateOf(false) }
    var showTimingDoneDialog by remember { mutableStateOf(false) }

    // While timing mode is on and the app is on screen, keep the screen awake so
    // the phone does not dim or auto-lock during the race.
    val view = LocalView.current
    DisposableEffect(timingModeOn) {
        view.keepScreenOn = timingModeOn
        onDispose { view.keepScreenOn = false }
    }

    val leaveLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            // Start regardless: without the notifications' leave the notification is just hidden,
            // without the location's GNSS is not used and the clock line says so.
            RaceService.start(context)
            showTimingOnDialog = true
        }

    fun toggleTimingMode() {
        val missing =
            timingLeave().filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (timingModeOn) {
            RaceService.stop(context)
            showTimingDoneDialog = true
        } else if (missing.isNotEmpty()) {
            // Asked as timing mode starts (spec 003, FR-014), the location for GNSS's time.
            leaveLauncher.launch(missing.toTypedArray())
        } else {
            RaceService.start(context)
            showTimingOnDialog = true
        }
    }

    fun clearAndRefocus() {
        onNumberChange("")
        focusRequester.requestFocus()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.app_name),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    TextButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("settingsButton"),
                    ) { Text(stringResource(R.string.settings)) }
                },
            )
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = if (landscape) 8.dp else 16.dp),
        ) {
            // Session-wide control; full width in the content so its long label is
            // never squeezed by the app-bar title.
            OutlinedButton(
                onClick = ::toggleTimingMode,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .testTag("timingModeToggle"),
            ) {
                Text(
                    stringResource(
                        if (timingModeOn) R.string.timing_mode_stop else R.string.timing_mode_start,
                    ),
                )
            }

            OutlinedTextField(
                value = number,
                onValueChange = { input ->
                    val typed = if (settings.numericInput) input.filter(Char::isDigit) else input
                    onNumberChange(typed.take(CUTOFF_TEXT_LIMIT))
                },
                label = { Text(stringResource(R.string.number)) },
                singleLine = true,
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = if (settings.numericInput) KeyboardType.Number else KeyboardType.Text,
                        imeAction = ImeAction.Done,
                    ),
                keyboardActions =
                    KeyboardActions(
                        onDone = {
                            viewModel.recordCutoff(number)
                            clearAndRefocus()
                        },
                    ),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .testTag("numberField"),
            )

            // The cutoff is the primary, high-frequency action: make it big.
            Button(
                onClick = {
                    viewModel.recordCutoff(number)
                    clearAndRefocus()
                },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(if (landscape) 52.dp else 72.dp)
                        .padding(top = 8.dp)
                        .testTag("cutoffButton"),
            ) {
                Text(cutoffLabel(pendingBreaks.firstOrNull()), style = MaterialTheme.typography.titleLarge)
            }

            // Disqualification is rare: keep it small and secondary to avoid mis-taps.
            // The reason field sits to the left of the button in the otherwise empty row;
            // its placeholder disappears once the referee starts typing.
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = dsqReason,
                    onValueChange = { onDsqReasonChange(it.take(CUTOFF_TEXT_LIMIT)) },
                    placeholder = { Text(stringResource(R.string.dsq_reason_hint)) },
                    singleLine = true,
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag("dsqReasonField"),
                )
                OutlinedButton(
                    onClick = {
                        viewModel.recordDisqualification(number, dsqReason)
                        onDsqReasonChange("")
                        clearAndRefocus()
                    },
                    modifier = Modifier.testTag("dsqButton"),
                ) {
                    Text(
                        stringResource(R.string.disqualify),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            Diagnostics(
                uploadDiagnostics = uploadDiagnostics,
                backupFailed = backupFailed,
                sidecarFailed = sidecarFailed,
                modifier = Modifier.padding(top = 8.dp),
            )
            SourceLine(settings, sourceStatus)
            ClockLine(viewModel::clockReading, clockNews)
            ChipsLine(settings, startProtocol, unknownChips.size, onOpenChips)
            PendingBreaks(pendingBreaks, viewModel::discardBreak)

            HorizontalDivider(modifier = Modifier.padding(vertical = if (landscape) 6.dp else 12.dp))

            if (cutoffs.isEmpty()) {
                Text(stringResource(R.string.log_empty), modifier = Modifier.weight(1f))
            } else {
                LazyColumn(
                    state = logState,
                    modifier = Modifier.weight(1f).testTag("cutoffLog"),
                ) {
                    items(cutoffs, key = { it.id }) { cutoff ->
                        CutoffRow(cutoff, settings.numericInput, viewModel::editCutoff, viewModel::deleteCutoff)
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        // Wait for the number field to attach before focusing it, otherwise
        // FocusRequester.requestFocus() throws "not initialized"; never let an
        // auto-focus race crash the screen.
        withFrameNanos { }
        runCatching { focusRequester.requestFocus() }
    }

    TimingDialogs(
        showTimingOn = showTimingOnDialog,
        showTimingDone = showTimingDoneDialog,
        onDismissOn = { showTimingOnDialog = false },
        onDismissDone = { showTimingDoneDialog = false },
    )
}

@Composable
private fun TimingDialogs(
    showTimingOn: Boolean,
    showTimingDone: Boolean,
    onDismissOn: () -> Unit,
    onDismissDone: () -> Unit,
) {
    if (showTimingOn) {
        InfoDialog(
            titleRes = R.string.timing_dnd_title,
            messageRes = R.string.timing_dnd_message,
            tag = "timingOnDialog",
            onDismiss = onDismissOn,
        )
    }
    if (showTimingDone) {
        InfoDialog(
            titleRes = R.string.timing_done_title,
            messageRes = R.string.timing_done_message,
            tag = "timingDoneDialog",
            onDismiss = onDismissDone,
        )
    }
}

@Composable
private fun InfoDialog(
    @StringRes titleRes: Int,
    @StringRes messageRes: Int,
    tag: String,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(titleRes)) },
        text = { Text(stringResource(messageRes)) },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("${tag}Ok")) {
                Text(stringResource(R.string.dialog_ok))
            }
        },
        modifier = Modifier.testTag(tag),
    )
}

@Composable
private fun cutoffEventColor(event: String) =
    if (event.startsWith(CutoffEvent.DSQ)) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

@Composable
private fun EventLabel(
    event: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = event,
        color = cutoffEventColor(event),
        style = MaterialTheme.typography.labelLarge,
        modifier = modifier,
    )
}

@Composable
private fun CutoffRow(
    cutoff: CutoffEntity,
    numericInput: Boolean,
    onSave: (id: Long, number: String, timeStr: String) -> Unit,
    onDelete: (id: Long, onDone: (Boolean) -> Unit) -> Unit,
) {
    // Kept per row (keyed by id) so several rows can be edited at once and an
    // in-progress edit survives scrolling and rotation. The drafts are refreshed
    // from the current values every time editing starts, so only current values
    // are ever edited.
    var editing by rememberSaveable(cutoff.id) { mutableStateOf(false) }
    var draftNumber by rememberSaveable(cutoff.id) { mutableStateOf(cutoff.number) }
    var draftTime by rememberSaveable(cutoff.id) { mutableStateOf(cutoff.timeStr) }
    var showDeleteDialog by rememberSaveable(cutoff.id) { mutableStateOf(false) }

    fun startEdit() {
        draftNumber = cutoff.number
        draftTime = cutoff.timeStr
        editing = true
    }

    if (!editing) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = cutoff.number,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.width(72.dp),
            )
            Text(text = cutoff.timeStr, modifier = Modifier.weight(1f))
            EventLabel(cutoff.event)
            TextButton(onClick = ::startEdit, modifier = Modifier.testTag("editButton")) {
                Text(stringResource(R.string.edit))
            }
        }
        return
    }

    // Enabled only when something survives the cleaning the repository applies,
    // so Save is never offered for input the save would drop.
    val numberValid = keepsANumber(draftNumber)
    val timeValid = TimeFormatter.isValidTimeString(draftTime.trim())
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = draftNumber,
                onValueChange = { input ->
                    draftNumber = (if (numericInput) input.filter(Char::isDigit) else input).take(CUTOFF_TEXT_LIMIT)
                },
                singleLine = true,
                isError = !numberValid,
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = if (numericInput) KeyboardType.Number else KeyboardType.Text,
                    ),
                modifier = Modifier.width(96.dp).testTag("editNumberField"),
            )
            OutlinedTextField(
                value = draftTime,
                onValueChange = { draftTime = it },
                singleLine = true,
                isError = !timeValid,
                modifier = Modifier.weight(1f).testTag("editTimeField"),
            )
        }
        EventLabel(cutoff.event)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = { showDeleteDialog = true },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("editDeleteButton"),
            ) { Text(stringResource(R.string.delete_cutoff)) }
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = { editing = false },
                modifier = Modifier.testTag("editDiscardButton"),
            ) { Text(stringResource(R.string.discard)) }
            TextButton(
                enabled = numberValid && timeValid,
                onClick = {
                    onSave(cutoff.id, draftNumber.trim(), draftTime.trim())
                    editing = false
                },
                modifier = Modifier.testTag("editSaveButton"),
            ) { Text(stringResource(R.string.save)) }
        }
    }
    if (showDeleteDialog) {
        DeleteCutoffDialog(cutoff, onDelete, onDismiss = { showDeleteDialog = false })
    }
}

@Composable
private fun DeleteCutoffDialog(
    cutoff: CutoffEntity,
    onDelete: (id: Long, onDone: (Boolean) -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    var deleting by remember { mutableStateOf(false) }
    var failed by rememberSaveable(cutoff.id) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!deleting) onDismiss() },
        title = { Text(stringResource(R.string.delete_cutoff_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.delete_cutoff_confirm, cutoff.number, cutoff.timeStr))
                if (failed) {
                    Text(
                        stringResource(R.string.delete_cutoff_failed),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("deleteCutoffError"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !deleting,
                onClick = {
                    deleting = true
                    onDelete(cutoff.id) { success ->
                        deleting = false
                        failed = !success
                        if (success) onDismiss()
                    }
                },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("confirmDeleteCutoff"),
            ) { Text(stringResource(R.string.delete_cutoff)) }
        },
        dismissButton = {
            TextButton(
                enabled = !deleting,
                onClick = onDismiss,
                modifier = Modifier.testTag("cancelDeleteCutoff"),
            ) { Text(stringResource(R.string.cancel)) }
        },
        modifier = Modifier.testTag("deleteCutoffDialog"),
    )
}

@Composable
private fun Diagnostics(
    uploadDiagnostics: UploadDiagnostics,
    backupFailed: Boolean,
    sidecarFailed: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = uploadStatusLabel(uploadDiagnostics.status),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("uploadStatus"),
        )
        uploadDiagnostics.error?.let { error ->
            Text(
                text = stringResource(R.string.diag_upload_reason, error),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("uploadError"),
            )
        }
        if (backupFailed) {
            Text(
                text = stringResource(R.string.diag_backup_failed),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("backupWarning"),
            )
        }
        // Not the cutoffs' file: they are saved, and only the priority's file beside them is not.
        if (sidecarFailed) {
            Text(
                text = stringResource(R.string.diag_sidecar_failed),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("sidecarWarning"),
            )
        }
    }
}

@Composable
private fun uploadStatusLabel(status: UploadStatus): String =
    stringResource(
        when (status) {
            UploadStatus.IDLE -> R.string.diag_upload_idle
            UploadStatus.PENDING -> R.string.diag_upload_pending
            UploadStatus.RUNNING -> R.string.diag_upload_running
            UploadStatus.SENT -> R.string.diag_upload_sent
            UploadStatus.FAILED -> R.string.diag_upload_failed
        },
    )

/** What timing mode asks leave for: its notification, and the location for GNSS's time (spec 003). */
private fun timingLeave(): List<String> {
    val location = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        listOf(Manifest.permission.POST_NOTIFICATIONS) + location
    } else {
        location
    }
}
