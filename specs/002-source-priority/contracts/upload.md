# Contract: the priority in the upload

The site's side: cycling-site `specs/447-online-judge/contracts/timing-streams.md`.

```json
{"competition_token": "...", "device_id": "device-uuid", "items": ["70123#19700 12:34:56.789#nextLap#"],
 "client_revision": 42, "priority": 50}
```

- With `point_number` for a remote point, as today.
- A change of the priority: a new revision, the same items. A priority the site has not taken (`sentPriority`
  differs) is sent again at start and after each answer.
- A change of the point or the device id: carried by the next upload, as today.
- A site that does not know the field ignores it.
