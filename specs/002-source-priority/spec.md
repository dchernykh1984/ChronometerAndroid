# Feature Specification: The chronometer says its own priority

**Feature Branch**: `docs/source-priority-spec`

**Created**: 2026-12-14

**Status**: Built in this pull request, at the maintainer's word of 2026-12-16 ("implement the other apps"). The
maintainer, 2026-12-14: "we only analyse, clarify and write the specification now; then a plan, and only then the
building. Do not go on to building without my direct word."

**Input**: The maintainer, 2026-12-14, in cycling-site issue
[#447](https://github.com/dchernykh1984/cycling-site/issues/447) ("Online judge") and their answers of the same
day. The marks of several timing sources meet in FinishProtocolGenerator: a chronometer and its backup, chips, a
light beam, and soon the crossings the site counts from the riders' phone tracks. Each source gets a priority:
with several judges, whom to believe first and who is the backup. Of two marks of one rider's crossing the
generator keeps the more trusted source's.

**Decisions (the maintainer, 2026-12-14)**:

- Every source's priority is set by the organizer or judge, a smaller number the more trusted, with a default.
- The tracks' priority is set on the event's page on the site; every other source's in the program that makes
  its marks -- this app among them.
- Equal priorities work as today. Which source is trusted more is the user's to say.
- Second round, the same day: the default is one number for every timing program, 50; the priorities work
  without the site too, so the files the app mirrors its cutoffs into carry the priority as well.

The rule is shared with the desktop chronometer and specified once, in ChronometerPython's
`specs/004-source-priority/`; this specification says what the phone adds. The site's part is cycling-site
`specs/447-online-judge/`, the generator's FinishProtocolGeneratorPython `specs/002-source-priorities/`.

## User Scenarios & Testing

### User Story 1 - The referee says how far this phone is to be trusted (Priority: P1)

In the settings, beside the site's address, the token and the point's number, the referee sets the phone's
priority, a whole number. The app sends it to the site with every upload, and the site hands it to the
generator with the phone's cutoffs. Left alone, the setting has its default and a meeting timed as today gives
today's results.

**Why this priority**: It is the whole feature on this app's side.

**Independent Test**: Set the priority to 2 and record a cutoff: the upload carries 2; set it to 5 with no
network, then turn the network on: the next upload carries 5 with no new cutoff needed. An app never touched
uploads the default.

**Acceptance Scenarios**:

1. **Given** a priority set, **When** the app uploads the finish's or a remote point's snapshot, **Then** the
   upload carries it.
2. **Given** the priority changed with cutoffs already sent, **Then** the app uploads again when it can, so the
   site holds the new number without waiting for the next cutoff.
3. **Given** a site that does not know the field, **Then** the upload succeeds as today.
4. **Given** the app minimized, restarted or updated, **Then** the priority is the one set.
5. **Given** "New competition", **Then** the priority stays, as the site's address does.

---

### User Story 2 - A backup phone beside the main chronometer (Priority: P2)

A second referee times the same line with a phone as a backup. The main device is set to 1 and the phone to 2:
the generator makes the results from the main device's marks and takes the phone's only where the main one has
none -- where today a backup with the event's token doubles every crossing.

**Why this priority**: It is what the priority is for; it is seen in the generator, not here.

**Independent Test**: With both set and both uploading, the site's answer for the line names each device with
its number.

**Acceptance Scenarios**:

1. **Given** two devices of different priorities on one line, **Then** the site lists each device's marks with
   its priority.

### Edge Cases

- Something that is no whole number of the range typed into the setting.
- The priority changed in the middle of an upload.
- A phone timing by hand and by its beam or chips at once: its cutoffs share its priority.

## Requirements

### Functional Requirements

- **FR-001**: The app MUST have a priority setting -- a whole number from 1 to 99, a smaller one the more trusted
  --, kept through minimizing, a restart, an update and "New competition".
- **FR-002**: The setting's default MUST be 50, as the desktop chronometer's.
- **FR-003**: Every upload MUST carry the priority; a change of it MUST be uploaded when the network allows,
  without waiting for the next cutoff.
- **FR-004**: A site that ignores the priority MUST be served as today.
- **FR-005**: The setting MUST refuse what is no whole number of the range and say why, and its words MUST be
  in English, Russian and Kazakh.
- **FR-006**: All of the phone's cutoffs MUST share its priority, whatever made them -- a hand, a beam, chips.
- **FR-007**: The files the app mirrors its cutoffs into MUST carry its priority, as the desktop chronometer's
  do and in the same way (ChronometerPython `specs/004-source-priority/`, FR-007): a meeting run from files has
  priorities too, and an older protocol generator still reads the files.
- **FR-008**: The times of the cutoffs MUST stay as they are written today: no time zone is added to them and
  they are not written in UTC (the maintainer, 2026-12-14).

### Key Entities

- **Priority**: this phone's number, a setting; a smaller one the more trusted.

## Success Criteria

- **SC-001**: A referee sets the priority in under a minute without reading a manual.
- **SC-002**: A meeting where no device's priority is touched gives the results it gives today.
- **SC-003**: After a change of the priority the site names the new number within a minute of the phone having
  a network.

## Assumptions

Each stands until the maintainer confirms it (asked 2026-12-14).

- A priority is of the device, not of each cutoff: the line `number#time#event#` stays as it is.
