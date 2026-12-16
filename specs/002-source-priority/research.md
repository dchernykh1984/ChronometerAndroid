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

- **Decision**: `SettingsStore.save` raises `client_revision` in the same `prefs.edit` when the priority changes, so
  no upload carries the new number at an old revision (the site keeps its stored priority for a repeat at the same
  revision). Then `ChronometerViewModel.saveSettings`, as today:
  - **the upload**: `uploadPendingCutoffs` enqueues one, the items the same, so the site takes the new number with
    the larger revision. No snapshot and no backup file are written: no cutoff changed, and `backup/<id>-N.txt`
    names an edit of a cutoff (README);
  - **the sidecar**: every save asks its writer, which writes only what differs from the file (R3), so a new
    priority, point, device id or folder reaches it and a save of nothing new writes nothing. No comparison of the
    settings before and after is needed: the file is what is compared.
- **The save itself** goes on sending the snapshot as today (`uploadPendingCutoffs`, at the revision it holds),
  which carries the point and the device id; they get no new revision of their own.
- **What the site took**: `sentPriority`, a key of its own in the preferences -- not a field of `Settings`, whose
  draft on the settings screen would write a stale one back --, set by `UploadWorker` after a success to the
  priority that upload carried (from its payload), through the repository. The worker takes the settings and the
  revision from one read of the preferences (`prefs.all`), so a save landing between two reads never sends the old
  number at the new revision.
- **After a success only**: when the setting differs from what that upload carried, the worker raises the revision
  and enqueues the next upload in place of its own work, whose job is done (`ExistingWorkPolicy.REPLACE`, as every
  upload): a chain never keeps the sent upload ahead of the next, where the main screen would say "sent" over the
  next one's refusal (code review, cycle 2). The five-minute try below is appended instead: it must wait for the
  work running and never cancel an upload a press queued meanwhile.
  A failure retries with a linear backoff from 30 s (set on the work, where today WorkManager's default doubles to
  five hours), and from the tenth try the worker ends and enqueues the next with a five-minute delay, as each try
  so queued does in its turn, so no pause is longer than the desktop's five minutes, nor shorter once it is
  reached; the failure's reason goes with the next try, so the main screen still says it. A refusal keeps today's
  stop: nothing loops.
- **At start** (the view model's `init`, beside `chips.ensureMap()`): a configured upload that would send a
  snapshot, whose `sentPriority` differs from the setting or is unknown, enqueues one with the next revision -- a
  priority saved just before the app was killed still reaches the site. A save that changes the priority marks
  `sentPriority` unknown in the same edit, as the desktop chronometer clears its own; a value never set (no upload
  since the update) sends nothing by itself, the first cutoff carrying the number.
- **The empty-snapshot rule stands**: with no cutoffs and no deletion nothing is sent; the priority goes with the
  first cutoff, and the start's check does nothing.
- **Why**: FR-003, FR-004; the revision never goes back (`docs/server-protocol.md`), so a new one carries a change of
  the priority alone.

## R3. The sidecar

- **Decision**: `<folder>/results.source.txt` -- `device_id` (trimmed, `#` and line breaks dropped, as the contract
  asks), `priority`, `stream=crossings`, `point` -- written atomically by `BackupWriter` through one writer of its
  own: a coroutine in a scope of the repository's own (as `ClockKeeper` and `SourceController` keep theirs), never
  under `mutationMutex`, taking requests one at a time and writing the values current when it writes -- two writes
  never share `BackupWriter`'s temporary file, and an older one never lands last. It writes only where `results.txt`
  is in the folder it writes to, judged when it writes, so a folder changed while a request waits gets no lone
  sidecar. It is asked:
  - at start, when `results.txt` is in the folder and the sidecar is missing or names other values;
  - after every snapshot: the press only asks, never waits, and the writer compares the current values with what
    the file holds, so it writes nothing more while they agree; the first `results.txt` of a fresh folder or of a
    new one gets its sidecar with its first snapshot, and a sidecar deleted by hand comes back with the next one
    (the desktop chronometer's first code review found a writer that trusted its memory left a deleted one gone);
  - at once after a change of the priority, the point, the device id or the folder (R2), when `results.txt` is in
    the folder; else with the first snapshot there;
  - after "New competition", which empties `results.txt` in place (`resetResults`) and resets the point to 0
    (`resetForNewCompetition`): the sidecar is not set aside with `start.txt` and the raw files (`SET_ASIDE`) and
    names the new point.
- **A failure** to write it is a warning of its own on the main screen, in the three languages, not the backup's
  (`backupFailed`, which the next press clears, and whose words say a cutoff was not saved): it stays until a write
  succeeds, and the write is tried again with the next snapshot and at start. The cutoff is already in Room.
- **Why**: FR-007, at the moments the generator's contract and the desktop chronometer name.

## R4. The time of a cutoff

Unchanged (FR-008): local standard time, `D H:M:S.mmm`, as today; no zone is added.
