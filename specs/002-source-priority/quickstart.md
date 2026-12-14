# Quickstart: how to prove it works

`./gradlew testDebugUnitTest` and the instrumented tests, as the repository runs them.

1. **The setting** (US1): a fresh install reads 50; set 2: it survives a restart, an update and "New competition";
   0 and 100 keep Save off with the reason in each of the three languages; a stored 0 reads as 50.
2. **The upload** (US1): the payload carries `"priority"`; change it with cutoffs in Room: one upload with a new
   revision and the same items, and no new file in `backup/`; kill the app right after the save -- on a fresh
   install too --: at the next start the upload goes; a network that is up but fails: no pause over five minutes;
   change it while an upload runs: the running one is replaced, as a save replaces it today, and the replacement
   carries the new number at the new revision; a refused token: no loop; an empty Room: nothing is sent.
3. **The sidecar** (FR-007): it appears at start beside an existing `results.txt` of an older version, and with
   the first snapshot of a fresh install or a new folder; it follows a change of the point; after "New competition"
   it names point 0; a press waits for no write; a chip batch arriving during the start's write
   leaves one sidecar with the current values; with the folder unwritable the cutoff is still in Room, the
   warning stays through the next presses, and the write is tried again.
4. **Nothing else changes** (SC-002): `results.txt` and the backups are byte for byte as before.
