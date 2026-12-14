# Contract: what the app writes beside results.txt

`<folder>/results.source.txt`, written atomically at start when it is missing or out of date, after a change of the
priority, the point or the device id, after the folder changes, and after "New competition" -- never on a press --,
in the format of FinishProtocolGeneratorPython `specs/002-source-priorities/contracts/local-sources.md`:

```text
device_id=6f0e...
priority=50
stream=crossings
point=0
```

The device id is written trimmed, without `#` and line breaks. The app writes no groups file, so it writes no
groups sidecar.
