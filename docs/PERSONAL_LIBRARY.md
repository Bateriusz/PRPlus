# Personal library and playback resume

[The tabbed shell](UI_DESIGN.md) makes Favourites and History separate destinations. Home can show bounded favourite and continue-listening shelves from these same local records; it writes no new library state unless the person acts or genuinely listens.

Ulubione audycje and Historia słuchania are independent of the rebuildable
source catalogue. Add or remove a favourite from the programme screen. Open or
remove a saved entry from its library list; each list can also be cleared after
confirmation. Clearing history removes saved resume positions, not favourites.
An unavailable or removed catalogue entry remains visible using its saved
title, but is not silently replaced or streamed; it can still be removed.

## Identity, storage and schema

The on-device Room file is `personal-library.db`, currently version 1. Its
checked-in, generated schema is in `app/schemas`. There is no prior personal
database to migrate. Future changes must supply a tested Room migration, never
a destructive migration fallback. The separate SQLite FTS catalogue has no
foreign key cascade into personal data and can be rebuilt or removed without
deleting either personal table.

| Table | Primary key | Other kept fields |
| --- | --- | --- |
| `favourite_programme` | source namespace + stable programme key | displayed title snapshot, local save time |
| `listening_history` | source namespace + stable episode key | displayed title snapshot, last recorded position, observed duration when known, completed flag, local listening time |

Two episodes on one source may share a file, such as archive episode IDs
3492551 and 3494553. The stream URL, locator, title and date are never a
personal-data key. No source URL, validator, audio payload, account or analytics
record is stored by the library. The library has no network, sync or export
path. Android backup is disabled and database files are excluded explicitly
from Android 12+ cloud backup and device transfer as well. Removing the app's
local data or uninstalling it removes the DB; ordinary source metadata refresh
does not.

## What is saved and what resumes

- Merely browsing, starting a request or moving the seek control before
  listening does not create a row. The service records once real player
  progress advances at least 250 ms while playing. Background audio is
  recorded by the same owner as foreground audio.
- Progress writes are at most once per 15 seconds during continuous playback,
  with changed snapshots also on pause, app backgrounding, end, item switch,
  stop or service destruction. Equal snapshots are not rewritten. The
  snapshots are taken before a player reset and serialized outside the
  Activity lifetime. An abrupt process kill can lose unsaved seconds since
  the last successful write.
- A save within the final 5% (bounded to 1–30 seconds and at most a third
  of duration), or the player's actual end event, counts as completed.
  Completed entries and positions shorter than one second start from zero.
- No audio starts by itself on launch. An explicitly selected episode resumes
  from its saved sane offset only after the active player's timeline confirms
  a seekable finite duration. Non-seekable/unknown streams start at zero with
  an explicit notice and no nonzero range request. A materially changed
  duration, an invalid position or a saved position now near the end starts
  at zero with its own notice; the threshold for a material change is 5% of
  the old duration bounded to 2–30 seconds.
- Save and erase operations share one ordered local writer. Removing a
  currently playing episode from history or clearing history invalidates
  its old listening lease, so background pause/stop events cannot resurrect
  it and an already prepared, delayed resume cannot seek to the erased
  position. An accepted selection reserves its non-writing ticket before any
  catalogue lookups; a later lookup binds the title and resume snapshot to
  that exact ticket. Erasure revokes even provisional tickets. A new explicit
  selection or Play of an erased, paused episode
  receives a fresh lease with no erased position; audio-focus changes and
  lifecycle callbacks do not. Removing a different episode or clearing
  favourites does not interrupt current history saves.
- Room errors are reported as personal-library errors, not as empty lists or
  catalogue failures. Browsing and explicitly selected audio continue even
  when personal data cannot be read or written.

## Verification

Unit tests cover end thresholds, changed and unknown duration, sequential
fallback and the write cadence. Android tests use generated Room DAO code,
close/reopen the actual on-device file, exercise wipes versus old and new
leases, and run through real Activity/MediaSessionService playback with two
episodes sharing a single synthetic TLS MP3. The app/service/Room reopen
test simulates restart without killing the instrumentation runner. The
sequential test verifies an honest restart notice and no nonzero request;
the cache-loss test verifies a saved title and personal removal after deleting
the separate catalogue. Playback tests clear history while a real selection
is held before the catalogue query and while TLS response headers are held
before READY. Production audio and services are never used by CI.
