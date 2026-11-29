# Foreground catalogue sessions and review evidence (PRP-12)

## What changed

[Baseline reproduction and dated first-party samples](PRP12-SOURCES.md) distinguish directory rows,
indexed broadcasts, declared recordings and actual playback. Baseline main was
`1ee2edca3c7e1a54a968dd7bc1bc837e7f9eff54`. The exact installed debug APK and local state
in the owner's original report are unknown. Do not assume the PRP-8 tester build was the one
installed. No verified external decoder trace was available for that report.

1. An ordinary fresh launcher start begins the owner-authorized foreground
   catalogue session (PRP-13). A Compose splash displays live committed
   antenna/programme counts for this directory attempt separately from
   retained rows. It uses the existing serialized, spaced transport and
   only supported station directories, never episode details/listings or
   audio. A 20-second startup budget, **Przejdź do zapisanego katalogu** or
   Android Back moves directly to the browsable cache/fallback. Failed or
   deferred directories remain visible as partial and offer retry. App
   startup does not clear cached rows. Explicit recovery retries failed
   directories and any known episode gaps, even if another directory remains
   unavailable. A structural tail failure revalidates only its own programme's
   first page to detect shrinking totals or changed entry membership, leaving
   unrelated successes untouched. A cold Sharesheet link opens a local
   preview instead; a link delivered during startup is preserved, and the
   episode phase waits until the preview is dismissed/confirmed. Merely
   opening a preview never starts an import or playback.
2. When the normal app shell has been composed with its local snapshot,
   the same foreground session automatically resumes episode metadata.
   First comes page one of each admitted programme, then deeper pages.
   A selected programme can take priority through its existing explicit
   action. The existing Home, tabs, search and playback controls remain
   usable. Episode checkpoints are not reset by automatic directory refresh.
   Previously verified historical programme titles (including Trójka 9101 and 11445)
   are admitted in the directory phase even when the station directory omits them.
   Unknown historical titles remain pending and their first pages are prioritized
   after handoff. Home shows programme cards immediately; it never depends on
   generic episode rows. The same programme image is used by all its episodes. The user can pause or continue;
   no periodic worker or indexing service is installed. Ordinary app
   backgrounding cancels in-flight catalogue work. Rotation retains the
   attempt but pauses transport during handover and resumes from committed
   tickets. Process recreation preserves routes and the launch marker; it
   does not start a second attempt for the same saved task.
3. Local list paging just displays saved rows. Source paging registers fresh stable article IDs and
   search terms atomically with SQLite page receipts. SQLite schema v6 added a station/category ledger
   and per-page outcomes. Schema v7 preserves them and adds the last directory receipt membership for precise launch-attempt counts. Schema v8 reopens completed first-page tickets without artwork once for a non-blocking metadata backfill, preserving deeper receipts and stored entries. Categories, not mutable station array indexes or file UUIDs, are lanes.
   Partial verified v4 direct checkpoints resume at the next page. When the first-page membership is finally bound, already
   observed sibling pages are rechecked once in that programme before showing
   completion; a next-page cursor alone cannot prove one consistent observation. Ambiguous old global positions
   are re-observed rather than guessed. Existing search, personal library, favourites, history and
   listening positions are not rebuilt or removed. An observed page-total shrink retires invalid
   page *tickets*, not archived rows, so retained unique counts can exceed today's published total.
4. A changed listing total or an article appearing across two observed page offsets triggers a bounded
   re-read of that programme, including its earlier pages. Two repairs are allowed per explicit
   attempt; a source that keeps shifting becomes a named REVISION_CHANGED gap, not a success.
   Undetectable reshuffling is still possible without a publisher snapshot.
   Invalid listing/schema pages are quarantined independently; later admitted pages run. A failed
   first page leaves an unknown denominator. A retry revalidates the first page of the affected
   lane and retries its gaps. Recheck a successful session explicitly to observe source changes.
   An authorization denial or offline condition stops the session. A timeout or server outage stops
   automatic work and records backoff; a failing established page does not starve other tickets
   after cooldown. Retry-After (including a 503) gates direct links and catalogue alike. No unbounded
   automatic retries of an error, parallel traffic, guessed IDs or CDN traversal.
5. A missing or ambiguous declaration is not a Play button. When a unique source-published detail
   card exists, the explicit detail action can look up that metadata and must verify the same
   station, programme, article and recording reference. The Media3 service looks up the selected
   stable episode in its own local repository. Its unchanged strict direct-stream policy rejects
   unsafe origins/redirects, lengths/byte ranges and unsuitable representations. Typed failures
   differentiate blocked, unavailable, unsupported MIME, timeout, connectivity and no-seek. On an
   HTTP rejection, the sanitized error includes a numeric status and a fixed content-type bucket;
   it never logs a signed URL, raw header, media or credentials.

## Reproduce the full local coverage report (no network)

The app shows global and selected progress. For a detailed report on an **owned debug device**,
pause the session; stop playback before force-stopping the app. From a POSIX shell, with a local
private empty directory, copy only the catalogue and any SQLite sidecar from the stopped debug app:

```sh
mkdir -m 700 coverage-local
adb shell am force-stop pl.prplus.archive
adb exec-out run-as pl.prplus.archive cat databases/archive.db > coverage-local/archive.db
for suffix in -wal -shm -journal; do
  if adb shell run-as pl.prplus.archive test -f "databases/archive.db$suffix"; then
    adb exec-out run-as pl.prplus.archive cat "databases/archive.db$suffix" > "coverage-local/archive.db$suffix"
  fi
done
python3 tools/archive_coverage.py coverage-local/archive.db > coverage-local/report.json
```

The report is read-only. Do **not** publish the database or personal files. It lists every known
station-directory ticket and observed programme (including migrated, not-yet-scheduled entries),
reported article total when known, expected/observed/pending/failed page numbers with reasons,
retained unique articles, exact admitted HTTPS MP3 candidates, unsupported and missing declarations.
Zero published articles from a verified page is different from an unresolved first page. There is
**no historical denominator** or playback percentage. No audio is requested. A local report reflects
only its captured database; it is not a universal live-server snapshot. Live station samples and
explicitly unresolved shapes are in [the dated sample](PRP12-SOURCES.md).

## Reviewed APK / acceptance

The existing Android build job stages `android-build-evidence/apk/app-debug.apk` and its
`app-debug.apk.sha256`, plus `provenance.txt` (tested checkout/tree and PR event head), JUnit,
lint and Gradle evidence. For a pull-request event the tested checkout may be a synthetic merge;
compare its **tree** with the approved head, or use workflow_dispatch on the approved head if they
differ. Verify `sha256sum -c app-debug.apk.sha256` from the extracted apk directory. Emulator
instrumentation independently runs deterministic, synthetic loopback TLS/Media3 decode, advancing
time, seek/no-seek, redirects and error cases. No live radio traffic belongs in required CI.

**Opt-in live/physical acceptance is separate, not asserted by this change.** On the exact verified
debug APK start with a new test profile (also test an existing v4 profile without clearing data).
Let the launcher directory phase finish, then choose programmes via search/catalogue (Trójka 9101, 11445 and 8685; Dwójka 755;
additional antennas from the source table). Fetch in place, select available newer/older articles
and explicitly Play. Record APK SHA, exact tested commit/tree, UTC/device/OS, stable programme and
article IDs, page counts, resolver state, time advancing e.g. 0→5 s, and sanitized HTTP/MIME/Media3
error for failures. A visited listing, a URL, a visible button or HTTP 200 alone is not playback.
Where no page/MP3 is usable, record the source gap; do not manufacture one. Dzieciom/Chopin samples
and legacy Czwórka remain separately unresolved. PRP-8 and public distribution remain gated by
owner disposition of coverage, physical playback and source-use review, not by synthetic CI.
