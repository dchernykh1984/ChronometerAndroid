# Contract: the priority in the upload

The site's side: cycling-site `specs/447-online-judge/contracts/timing-streams.md`.

```json
{"competition_token": "...", "device_id": "device-uuid", "items": ["70123#19700 12:34:56.789#nextLap#"],
 "client_revision": 42, "priority": 50}
```

- With `point_number` for a remote point, as today.
- A change of the priority, the point or the device id: a new revision, the same items.
- A site that does not know the field ignores it.
