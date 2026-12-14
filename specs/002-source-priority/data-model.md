# Data model

## Settings

| Field | Type | Rule |
| --- | --- | --- |
| priority | Int 1-99 | 50 by default; kept through restart, update and "New competition" |

## Sidecar (`<folder>/results.source.txt`)

```text
device_id=<deviceUuid>
priority=<priority>
stream=crossings
point=<pointNumber>
```

The format is FinishProtocolGeneratorPython's `specs/002-source-priorities/contracts/local-sources.md`.
