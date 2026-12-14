# Research: decisions of the plan and their reasons

Facts about the app are from its code on 2026-12-14 (main 779f19b).

## R1. The setting

- **Decision**: `priority` in `Settings` and `SettingsStore`, 50 by default, 1-99; the settings screen's field
  refuses another value with the reason, in the referee's language. `resetForNewCompetition` keeps it, as it
  keeps the site's address (spec, US1 scenario 5).
- **Why**: FR-001, FR-002, FR-005; the rules are the desktop chronometer's (ChronometerPython
  `specs/004-source-priority/`, R1).

## R2. The upload

- **Decision**: `UploadClient.buildPayload` adds `"priority"`; the worker reads it with the other settings. A
  change of the priority, the point or the device id runs what any change of the list runs
  (`CutoffRepository.afterChange`): the next revision, the snapshot written, an upload enqueued -- the items the
  same, so the site takes the new number with the larger revision.
- **Why**: FR-003; the revision never goes back (`docs/server-protocol.md`), so a new one carries a change of the
  priority alone.

## R3. The sidecar

- **Decision**: `BackupWriter` writes `<folder>/results.source.txt` -- `device_id`, `priority`, `stream=crossings`,
  `point` -- atomically (its own temp-file and rename) after every snapshot of `results.txt`, and after a change
  of those settings. With every snapshot, not only on a change: "New competition" moves the folder's files to
  `backup/`, and a referee may clean the folder by hand; the next press puts the sidecar back beside the next
  `results.txt`.
- **A failure** to write it is the diagnostic a failed file write is today; the cutoff is already in Room.
- **Why**: FR-007; the same file the desktop chronometer writes, read by the generator.

## R4. The time of a cutoff

Unchanged (FR-008): local standard time, `D H:M:S.mmm`, as today; no zone is added.
