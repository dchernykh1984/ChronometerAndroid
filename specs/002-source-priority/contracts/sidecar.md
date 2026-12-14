# Contract: what the app writes beside results.txt

`<folder>/results.source.txt`, written atomically after every snapshot and after a change of the priority, the
point or the device id -- the format of FinishProtocolGeneratorPython
`specs/002-source-priorities/contracts/local-sources.md`:

```text
device_id=6f0e...
priority=50
stream=crossings
point=0
```

The app writes no groups file, so it writes no groups sidecar.
