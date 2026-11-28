# Archive catalogue storage and search (PRP-4)

The metadata repository supports both deterministic synthetic catalogues and
the opt-in [public Polish Radio pilot](ARCHIVE_PUBLIC.md). The public source
is observational: it never certifies exhaustive archive coverage or removes
entries by omission. No UI, background job or audio cache is wired here.

## Stable data and search

- A source maps each station, programme and episode to an opaque ID. Storage
  identity is **namespace + entity kind + source ID**. A programme depends on
  its station ID and an episode on its programme ID. Names are not identities:
  the synthetic historical Czwórka and later Trójka records for *Strefa Dread*
  remain separate. Programme and episode results are different concrete types.
- Episode parts have independent episode IDs plus an optional shared broadcast
  group and positive part number. A local broadcast time without a known
  offset stays local; a source-supplied offset is retained, not inferred.
  Absent presenters, artwork, duration or timing remain absent. Opaque
  provenance and media references are not prepared request URLs. Unknown
  media is distinct from explicitly unavailable media.
- A single private SQLite database stores metadata, progress and a real
  FTS4 external-content index. FTS4 is supported by Android's SQLite at the
  project's API 26 minimum. This is a small single-module schema with raw SQL
  and versioned migrations, not an added Room/KSP toolchain. Transactions
  enforce foreign keys; SQLite triggers add/update/delete index entries,
  including on cascade removals. No copied media.
- Global `MATCH` queries search titles, presenters and broadcast date tokens
  across all stored programmes and episodes, without choosing a station or
  loading candidate rows into memory first. For both query and index keys,
  normalize case and combining marks, explicitly transliterate Polish `ł`
  to `l`, and fold the **standalone token** `wg` to `wedlug`. Thus one
  stored canonical title *Rocka klasyka według Wiernika* matches both
  `ROCKA KLASYKA WG WIERNIKA` and `rocka klasyka wedlug wiernika` without
  an alternate row or changing display spelling. Input is bounded and
  tokenized before bound-parameter FTS prefix matching. Whitespace implies
  conjunction, which works with Android's standard FTS4 parser. Full ISO dates
  (`YYYY-MM-DD`) and ISO months (`YYYY-MM`) match exact atoms in a separate
  indexed column, alone or combined with free text; a year alone is also a
  text token. Invalid complete dates yield no hits. This is not a date range API.

## Import and refresh contract

`ArchiveSource.fetch(ArchiveRequest)` takes an opaque cursor, initially null.
For an incremental import the request also contains the last completed
revision. A page supplies that traversal's stable revision, changed records,
an optional next cursor, and exact final post-sync counts only on the last
page. Parent records must precede their children across pages; records in the
same page may arrive in any order. Identical overlapping entries are
idempotent and conflicting duplicates, repeated cursors, changed revisions,
invalid references and invalid metadata stop an attempt. The authoritative
full/delta contract is tested with synthetic inputs; the public SSR data uses
a non-authoritative mode instead.

Each page and its cursor commit atomically. Valid upserts are searchable
before completion. Existing records are retained during an interrupted import;
the visible partial index can contain old and newly observed metadata.
`IndexStatus` exposes available row counts, unindexed/partial/complete
coverage, last completed revision/time, checkpoint, and typed source failure
or cooldown. Observational passes keep a distinct latest successful
observation timestamp and a count of skipped individual listings. If coverage is partial, an empty search is not evidence of
absence. Local reads require no attached source.

- **Full**: observed keys are marked with the current generation. Absence is
  treated as removal only after the terminal page and reconciliation of exact
  counts. Changes, missing parents, unexpected cascades and a count mismatch
  roll back the terminal page instead of deleting records.
- **Incremental**: starts only after a completed index. Explicit tombstones
  are staged across pages and applied only on reconciled completion. Every
  currently stored descendant of a removed parent must have its own explicit
  tombstone; matching totals cannot authorize implicit cascade deletion.
  There is no inference from omissions. An interrupted
  attempt can resume at the same cursor and revision. If an attempt must be
  abandoned, restart as a full refresh instead of applying a new delta over
  the incomplete dataset.
- **Observational**: bounded reads of a mutable public listing may end with
  no authoritative final totals. Committed data remains searchable, coverage
  remains partial (including at end of the discovered listing), no
  tombstones are allowed, and older entries are never pruned. Do not use
  this mode's parser version as an upstream dataset revision.
- **Failures**: transport timeout/unavailability and quota cooldown stop
  the bounded operation and keep committed pages. Calls before the persisted
  retry deadline perform no fetch; there is no automatic/background retry.
  Authorization, invalid content, revision changes, cursor cycles and
  reconciliation failures are terminal until explicit restart. Coroutine
  cancellation propagates separately, preserving the last committed cursor.
  Source calls must be cancellation-cooperative. Each invocation bounds both
  source waits and traversed pages; an unfinished attempt remains resumable.
  A transaction also checks its expected generation and cursor state so a
  stale concurrent fetch cannot overwrite a committed page.

## Verification and remaining gate

See [Android CI](TESTING.md) for JVM/lint and the actual Android database
instrumentation runner. The synthetic tests cover canonical aliases/parts,
both reference series titles on separate IDs, an unrelated programme beyond
page one, persisted resume after closing the database, global search while
offline, incremental updates/removals, failed or cancelled imports, repeated
cursors and quota backoff. No programme URL or broadcaster asset is in those
fixtures.

The [public pilot](ARCHIVE_PUBLIC.md) documents actual sampled programme
pages and MP3 transport evidence, the unenumerated archive-wide remainder,
and separate release limits. Full/authoritative coverage is not claimed.
