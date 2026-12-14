# Quickstart: how to prove it works

`./gradlew testDebugUnitTest` and the instrumented tests, as the repository runs them.

1. **The setting** (US1): a fresh install reads 50; set 2: it survives a restart, an update and "New
   competition"; 0 and 100 are refused with the reason in each of the three languages.
2. **The upload** (US1): the payload carries `"priority"`; change it with no cutoff: an upload is enqueued with a
   new revision and the same items.
3. **The sidecar** (FR-007): after a press, `results.source.txt` beside `results.txt` names the device, the
   priority, the stream and the point; after "New competition" and the next press it is back; with the folder
   unwritable the cutoff is still in Room and the diagnostic shows.
4. **Nothing else changes** (SC-002): `results.txt` and the backups are byte for byte as before.
