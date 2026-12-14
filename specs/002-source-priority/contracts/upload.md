# Contract: the priority in the upload

The site's side: cycling-site `specs/447-online-judge/contracts/timing-streams.md`.

```json
{"competition_token": "...", "device_id": "device-uuid", "items": ["70123#19700 12:34:56.789#nextLap#"],
 "client_revision": 42, "priority": 50}
```

- With `point_number` for a remote point, as today.
- A change of the priority: a new revision, raised with the priority's save, and the same items. A priority the
  site has not taken (`sentPriority` set and different) is sent again at start and after a success, never after a
  failure; with no cutoffs nothing is sent, as today.
- A change of the point or the device id: carried by the next upload, as today.
- A site that does not know the field ignores it.
