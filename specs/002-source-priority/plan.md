# Implementation Plan: The chronometer says its own priority

**Branch**: `docs/source-priority-spec` | **Date**: 2026-12-14 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `/specs/002-source-priority/spec.md`

**Status**: Built in this pull request, at the maintainer's word of 2026-12-16 ("implement the other apps"); the
plan, made at their word of 2026-12-14, says what the code does.

## Summary

The app gets one more setting, its priority -- a whole number 1-99, 50 by default, a smaller one the more
trusted --, sends it with every upload of its snapshot, uploads again when it changes until the site has it, and
writes it with its device id and point into `<folder>/results.source.txt` beside `results.txt`, so a meeting run from files has
priorities too. The rules are the desktop chronometer's (ChronometerPython `specs/004-source-priority/`); the
sidecar's format is the protocol generator's contract (FinishProtocolGeneratorPython
`specs/002-source-priorities/contracts/local-sources.md`); the upload's field is the site's (cycling-site
`specs/447-online-judge/contracts/timing-streams.md`). Cutoffs, Room, `results.txt` and the backups do not
change. Decisions in [research.md](research.md), the settings and files in [data-model.md](data-model.md), the
exchanges in [contracts/](contracts/), the proofs in [quickstart.md](quickstart.md).

## Technical Context

**Language/Version**: Kotlin with Jetpack Compose on the pinned toolchain (AGP 8.13, Kotlin 2.2, compileSdk 36),
minSdk 24 -- the app as it is.

**Primary Dependencies**: none new.

**Storage**: the settings' store (`SettingsStore`, shared preferences) gains `priority`; one small file beside
`results.txt` in the data folder (all-files access, `docs/storage-access-decision.md`).

**Testing**: unit tests under `app/src/test` (payload, settings, sidecar text, the writer), a Compose test of the
setting under `app/src/androidTest`; the strings in three languages.

**Target Platform**: Android 7.0 (API 24) and later.

**Project Type**: mobile application.

**Performance Goals**: none new: one field in a request; one small file written by a writer of its own, which a press
never waits for.

**Constraints**: a cutoff is in Room before anything else, and nothing this feature does decides whether a
cutoff exists or slows recording (constitution II, IV).

**Scale/Scope**: one setting, one upload stream, one sidecar.

## Constitution Check

*GATE: passed before Phase 0; re-checked after Phase 1 -- no violations.*

| Principle | How the plan keeps it |
| --- | --- |
| I. Cutoffs only | The app only says how far it is trusted; the choice is the protocol generator's. |
| II. Durable first | The sidecar is written by a writer of its own, apart from the snapshot and never under `mutationMutex`; a press only asks it, and the writer compares with the file. Its failure is a warning of its own, which never says a cutoff was not saved. |
| III. Offline first | The priority is kept on the phone and in the folder; the upload only carries it, when the network allows. |
| IV. Nothing stops the referee | The setting is on the settings screen; a change of it enqueues an upload, never waits for one. |
| V. Formats are a shared contract | `results.txt` and its lines do not change; the sidecar is the shared contract every timing program writes. |
| VI. Three languages | The setting's label, hint and refusal, and the sidecar's warning, in `values`, `values-ru`, `values-kk`. |
| VII. The pinned toolchain stays pinned | No dependency added or bumped. |
| VIII. Proven by tests, plainly recorded | Each part has its test; one-line commits, a pull request, no AI credit. |

## Project Structure

### Documentation (this feature)

```text
specs/002-source-priority/
  spec.md
  plan.md               this file
  research.md
  data-model.md
  quickstart.md
  contracts/
    upload.md           the priority in the upload
    sidecar.md          what the app writes beside results.txt
```

### Source Code

```text
app/src/main/kotlin/com/dchernykh/chronometer/
  data/Settings.kt              + priority, its default and range
  data/SettingsStore.kt         + its key, kept by resetForNewCompetition; the revision raised and sentPriority
                                marked unknown in the same edit as a new priority; sentPriority, a key outside
                                Settings; one read of the settings and the revision together (`prefs.all`) for the
                                worker
  net/UploadClient.kt           + "priority" in buildPayload
  work/UploadWorker.kt          + passes it; after a success, sentPriority and, for a newer setting, the next upload
                                in place of the finished one; past the growing pauses, the next try five minutes
                                on, appended behind the try running
  io/BackupWriter.kt            + results.source.txt, written atomically
  data/CutoffRepository.kt      + the sidecar's writer, its own coroutine apart from the press, asked after every
                                snapshot and a new competition; its warning; a priority the site took or lacks
  ui/ChronometerViewModel.kt    + saveSettings asks the sidecar; init runs the start's checks (the sidecar, a
                                priority the site lacks); the sidecar warning's state for the main screen
  io/Sidecar.kt                 + the sidecar's text
  ui/SettingsScreen.kt          + the "Priority" field with its hint; Save off for a value out of range
  ui/WholeNumberField.kt        + one field for a whole number of a range, the priority's and the dead time's
  ui/SourceSettings.kt          + the dead time on that field, as it was
  ui/MainScreen.kt              + the sidecar's warning, beside the file warning and apart from it
app/src/main/res/values*/strings.xml   + the words, in three languages
docs/server-protocol.md         + the field; the revision rises after a change of the priority too
docs/storage-access-decision.md + the sidecar among the files the app writes in the folder (results, start list,
                                chip reads, beam breaks)
docs/state-persistence.md       + the priority among the settings
README.md                       + the setting and the file
app/src/test, app/src/androidTest     + the tests
```

**Structure Decision**: a field more where the settings, the upload and the files already are; no new module.

## The order of work

One pull request: setting, upload and sidecar together, so the site and the files never disagree. It can be
merged before the site knows the field (the site ignores it) and before the generator reads the sidecar.

## Complexity Tracking

No violations to justify.
