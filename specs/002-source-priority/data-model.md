# Data model

## Settings

| Field | Type | Rule |
| --- | --- | --- |
| priority | Int 1-99 | 50 by default; a stored value outside the range reads as 50; kept through restart, update and "New competition" |
| sentPriority | Int, unknown, none | its own key, not a field of `Settings`: the priority the last successful upload carried; unknown from a save that changes the priority until a success (R2) |

## Sidecar (`<folder>/results.source.txt`)

```text
device_id=<deviceUuid, trimmed, without # and line breaks, at most 64 characters>
priority=<priority>
stream=crossings
point=<pointNumber>
```

The format is FinishProtocolGeneratorPython's `specs/002-source-priorities/contracts/local-sources.md`.
