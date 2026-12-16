# Contract: what the app writes beside results.txt

`<folder>/results.source.txt`, written atomically by one writer, one request at a time with the values current when
it writes, apart from the press and never under its lock: at start when it
is missing or out of date, with the first snapshot of a run or of a folder that lacks it, after a change of the
priority, the point, the device id or the folder, and after "New competition" --
in the format of FinishProtocolGeneratorPython `specs/002-source-priorities/contracts/local-sources.md`:

```text
device_id=6f0e...
priority=50
stream=crossings
point=0
```

The device id is written trimmed, without `#` and line breaks, and cut to 64 characters -- counted as the generator
and the site count them, so a character of two UTF-16 units is never cut in two; one with nothing left is not written,
and the generator names the device by its folder. The app writes no groups file, so it writes no groups sidecar.
