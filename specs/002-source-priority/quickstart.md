# Quickstart: how to prove it works

`./gradlew testDebugUnitTest` and the instrumented tests, as the repository runs them.

1. **The setting** (US1): a fresh install reads 50; set 2: it survives a restart, an update and "New competition";
   0 and 100 keep Save off with the reason in each of the three languages; a stored 0 reads as 50.
2. **The upload** (US1): the payload carries `"priority"`; change it with no cutoff: one upload with a new revision
   and the same items, and no new file in `backup/`; kill the app right after the save: at the next start the
   upload goes.
3. **The sidecar** (FR-007): it appears at start beside an existing `results.txt` of an older version; it follows a
   change of the point; after "New competition" it names point 0; a press does not write it; with the folder
   unwritable the cutoff is still in Room and the diagnostic shows.
4. **Nothing else changes** (SC-002): `results.txt` and the backups are byte for byte as before.
