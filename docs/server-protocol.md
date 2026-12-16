# Server protocol

## Status

Accepted. The Android app mirrors the upload contract used by
`WindowsChronometerPython`.

## Start list download

"Download start protocol" in the settings, and nothing else, asks the site for
the start list, with the request FinishProtocolGenerator and the desktop
chronometer make:

`GET <siteUrl>/api/v1/start-list/?competition_token=<token>`

The answer is a JSON object whose `devices` list holds objects whose `items` are
start protocol lines, as each StartProtocolMaker device uploaded them:

```json
{"devices": [{"device_id": "maker-uuid", "items": ["15#Rider#M40#3#1#1990#T#C##0 00:00:00.000#r1#E200A1,E200A2#"]}]}
```

The lines of every device are taken in the order the site returns them, and a
blank line is no rider. The answer is refused when it is not such an object,
when `devices` is not a list, or when a line is anything but text on one line;
a list with no lines is refused as "no start list yet". A refused answer, an
HTTP error or no connection changes nothing. Otherwise the previous `start.txt`
is kept as `backup/start-<millis>.txt`, the new one replaces it in one step and
the chip map is rebuilt from it.

## Endpoints

- Finish point (`pointNumber == 0`):
  `POST <siteUrl>/api/v1/finish-times/`
- Remote point (`pointNumber >= 1`):
  `POST <siteUrl>/api/v1/remote-points/`

Only `http` and `https` site URLs are accepted by the client.

## Authentication

The competition token is sent in the JSON body as `competition_token`.
The client does not use a `Bearer` authorization header.

## Payload

Common fields:

```json
{
  "competition_token": "competition-token",
  "device_id": "device-uuid",
  "items": ["70123#12:34:56.789#nextLap#"],
  "client_revision": 42,
  "priority": 50
}
```

`priority` is how far this chronometer is trusted among the event's timing
sources, 1-99, a smaller number the more, 50 by default as in every timing
program (specs/002-source-priority). A site that does not know the field ignores
it. A failing upload is tried again 30 s later, then 30 s more each try; from the
tenth try every next one waits five minutes, so a network that is up but fails
never leaves the site without a change for longer, and the tries never pile up.

Remote-point uploads also include:

```json
{
  "point_number": 3
}
```

Each item is a protocol line in the existing desktop-tool format:
`number#time#event#`.

The number and a DSQ reason (`DSQ: <reason>`) keep at most 200 characters each:
the app's fields stop there, and every cutoff made or edited is cut to them, an
edit cutting a reason stored before the cap too. An item so stays far below the
2000 characters the site takes; one longer is refused with HTTP 400, and with it
every later upload of the device, as each sends the whole snapshot.

## Idempotency

The client sends the whole current snapshot for the device and point, not
per-cutoff mutations. `client_revision` is incremented after every recorded
cutoff. The server must accept only the newest revision for a
`(competition_token, device_id, point_number)` stream and reject stale
snapshots, so retries or duplicated network deliveries cannot create duplicated
cutoffs. A change of the priority raises it too, in the same save: the items are
the same, and the site, which keeps what it holds for a repeat of a revision,
takes the new number only with a newer one. A priority changed while an upload
runs follows it with the next revision; one the site never took -- the app killed
right after the save -- goes at the next start.

`client_revision` never goes back, not even on "New competition" (settings
screen). A referee may start over and enter the same competition's token again
to overwrite what the device sent: a counter restarted from 1 would sit below
the revision the server already holds for that stream, and every upload would
be refused with HTTP 409 (`UploadResult.GIVE_UP`) until it climbed past it. The
counter is a 64-bit integer, so one device never runs out of revisions.
