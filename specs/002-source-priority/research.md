# Research: decisions of the plan and their reasons

Facts about the app are from its code on 2026-12-14 (main 779f19b).

## R1. The setting

- **Decision**: `priority` in `Settings` and `SettingsStore`, 50 by default, 1-99. A stored value outside the range
  reads as 50 (as the desktop chronometer reads one); the settings screen's field shows the reason beside it and
  keeps Save off while it holds no whole number of 1-99 (`canBeSaved`, as the dead time does), in the referee's
  language -- so the app never sends a number the site refuses. `resetForNewCompetition` keeps it, as it keeps the
  site's address (spec, US1 scenario 5).
- **Why**: FR-001, FR-002, FR-005; the rules are the desktop chronometer's (ChronometerPython
  `specs/004-source-priority/`, R1).

## R2. Where a change is caught, and what it sends

- **Decision**: `ChronometerViewModel.saveSettings` compares the priority, the point and the device id before and
  after the save, as it compares the folder today, and calls a new repository entry,
  `CutoffRepository.settingsChanged(before, after)`, under `mutationMutex`:
  - **the priority changed**: the next revision and an upload enqueued -- the items the same, so the site takes the
    new number with the larger revision. No snapshot and no backup file are written: no cutoff changed, and
    `backup/<id>-N.txt` names an edit of a cutoff (README);
  - **the priority, the point or the device id changed**: the sidecar is written again (R3).
- **A priority the site has not taken**: the app keeps `sentPriority`, the number of the last upload the site
  answered with success. At start, and after each answer, a configured upload whose `sentPriority` differs from the
  setting enqueues one with the next revision -- a priority saved just before the app was killed, before its
  follow-up ran, still reaches the site, and the app never shows "sent" for a number the site does not have.
- **The point and the device id** reach the site with the next upload, as today; a save does not send them by
  itself (`uploadPendingCutoffs` keeps its revision, as today).
- **Why**: FR-003, FR-004; the revision never goes back (`docs/server-protocol.md`), so a new one carries a change of
  the priority alone.

## R3. The sidecar

- **Decision**: `<folder>/results.source.txt` -- `device_id` (trimmed, `#` and line breaks dropped, as the contract
  asks), `priority`, `stream=crossings`, `point` -- written atomically by `BackupWriter`:
  - at start, when `results.txt` is in the folder and the sidecar is missing or names other values than the
    settings;
  - after a change of the priority, the point or the device id (R2);
  - after the folder's path changes, beside the new `results.txt`;
  - after "New competition", which empties `results.txt` in place (`resetResults`) and resets the point to 0
    (`resetForNewCompetition`): the sidecar is not set aside with `start.txt` and the raw files (`SET_ASIDE`) and
    names the new point.
  Not on every press: a press takes `mutationMutex`, and the next tap's insert waits on it.
- **A failure** to write it is the diagnostic a failed file write is today; the cutoff is already in Room.
- **Why**: FR-007, at the moments the generator's contract and the desktop chronometer name.

## R4. The time of a cutoff

Unchanged (FR-008): local standard time, `D H:M:S.mmm`, as today; no zone is added.
