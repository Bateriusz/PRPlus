# Public archive metadata pilot (PRP-4)

Historical adapter/source evidence. For the current Android synchronization path,
see [foreground sync and coverage](ARCHIVE_SYNC.md) and the [PRP-12 source sample](PRP12-SOURCES.md).

PRPlus can observe metadata published in the ordinary episode pages of Polish
Radio. This is **not a broadcaster-supported API, an exhaustive inventory,
or a public-release decision**. No playback or automatic synchronization is
wired in this PR. Use the public-website source only for an explicit
foreground refresh; issue #6 will own direct on-device streaming.

## Verified public access, 2026-11-28

- The broadcaster's ordinary programme pages for
  [Rocka klasyka według Wiernika](https://www.polskieradio.pl/trojka/audycje/rocka-klasyka-wedlug-wiernika,9101)
  and [Strefa Dread (Trójka)](https://www.polskieradio.pl/trojka/audycje/strefa-dread,11445)
  served HTTPS 200. Both include publisher article IDs, wall times, and an
  episode-to-MP3 relationship in their server-rendered page data.
- Wiernik published 312 listing rows (32 pages): page 1 had 10, [page 31](https://www.polskieradio.pl/trojka/audycje/rocka-klasyka-wedlug-wiernika,9101?page=31) had 10 including
  article 2683117 of 2021-02-19, and page 32 had two, dated 2021-02-12.
  Trójka's Strefa Dread published 91 listing rows (10 pages): page 1 had 10,
  [page 9](https://www.polskieradio.pl/trojka/audycje/strefa-dread,11445?page=9)
  had 10, and page 10 had one. These are source-reported row counts validated
  against sampled pages and the last visible pages, **not** all pages fetched
  nor verified independently as all unique or playable recordings.
- Five sampled files responded HTTP 200 to HTTPS HEAD with `audio/mpeg` and
  `Accept-Ranges: bytes`. Wiernik article IDs 2700589 (2021-03-19) and 2683099
  (2021-02-19), and Strefa Dread IDs 3755618 (2026-11-22), 3519854 (2025-05-07),
  and 3492551 (2025-03-05) passed. A further Wiernik sample (3360356) had a
  connection timeout, not proof of removal. A separate four-byte range at
  the start of one file per reference (2700589 and 3755618) returned HTTP 206
  and `audio/mpeg`. Responses went to a discard sink; no recordings were saved
  and no full download or playback was attempted. On Strefa Dread pages 9
  and 10, distinct articles 3492551 and 3494553 referenced the same MP3.
  Conversely one old browser episode permalink responded 404 while its
  parent listing still declared an available file. Neither a file ID nor a
  browser permalink identifies an episode.
- Independently parsed current directory entries: [Trójka](https://www.polskieradio.pl/trojka/audycje)
  110, [Jedynka](https://www.polskieradio.pl/jedynka/audycje) 87,
  [Dwójka](https://www.polskieradio.pl/dwojka/audycje) 118, and
  [Czwórka](https://www.polskieradio.pl/czworka/audycje) 55,
  [Dzieciom](https://www.polskieradio.pl/dzieci/audycje) 75,
  [Polskie Radio 24](https://www.polskieradio.pl/pr24/audycje) 37 and
  [Chopin](https://www.polskieradio.pl/chopin/audycje) 17. This is 499 published
  station/programme rows. Their SSR `isArchive` flags are false even on titles
  explicitly marked archival; they are not a reliable availability filter.
  Trójka's list includes Strefa Dread, **not** Wiernik despite its public
  catalogue. The broadcaster's [ordinary public search](https://www.polskieradio.pl/szukaj?q=Rocka%20klasyka%20wed%C5%82ug%20Wiernika)
  also returned “Brak wyników” for that exact title. The
  [legacy Czwórka archive](https://www.polskieradio.pl/10,Czworka/10318,Audycje-archiwalne)
  is separate and also includes a Strefa Dread. It uses another page format.
  The official [sitemap](https://www.polskieradio.pl/sitemap.xml) returned ten
  landing-page URLs, not a station/programme/episode inventory. The same
  adapter parsed first pages of two unrelated discovered programmes:
  [Rock’n’roll – historia powszechna](https://www.polskieradio.pl/trojka/audycje/rocknroll-historia-powszechna,8685)
  (61 declared rows) and [Głosy z przeszłości](https://www.polskieradio.pl/dwojka/audycje/glosy-z-przeszlosci,755)
  (235). No reliable MP3 host listing or authoritative website-wide
  catalogue was established.

This supersedes the technical *no verified paths* part of the initial
[PRP-1 research](research/polish-radio-archive.md) for the sampled public
pages only. It does not expand the 499 directory entries into a guarantee
about Polish Radio's historical holdings, other formats, or other websites.
The [current service terms](https://www.polskieradio.pl/13/11807/Artykul/3643432)
distinguish personal use from copying and redistribution. The pilot neither
rehosts nor saves recordings, serves them from a backend, or licenses them.
Check the conditions of any distributed build separately; a browser or
file server response is not permission to use third-party content.

## Data and failure contract

- `PublicRadioArchive.refresh(repository)` is an explicit, cancellable pass
  with a small page budget. It follows the seven verified modern directories
  and their outgoing programme links without guessing slugs or IDs. It also
  prioritises the two public reference links, supplementing known omissions.
  No background worker, scan of the MP3 host, or unrelated station/feed is
  enabled. The catalogue reads `text/html` from exact HTTPS
  `www.polskieradio.pl` only, using an asynchronous OkHttp request without
  redirects, authentication, cookies, HTTP fallback or automatic retry.
  There is one in-flight public listing request per process on the source
  origin, a 1.25-second minimum pause before each request, bounded timeouts
  and at most 2 MB of decoded HTML per page even when transmitted as gzip.
  There is no on-disk HTTP cache. The caller can cancel an in-flight
  request without waiting for its remaining response body.
- `PublicRadioArchive.importLink(repository, url)` supports a known public
  programme page outside the directories and an exact episode permalink on
  the same allowed origin. A programme link, including one with an ordinary
  `?page=N`, canonicalizes to its root and starts/resumes enumeration. An
  episode link reads only that specific page. Percent-encoded comma is
  accepted; other query data, noncanonical paths, credentials and off-host
  redirects are rejected. Article IDs in the response, not pasted slugs or
  CDN IDs, identify items. Each normalized route has independent durable
  progress, and all imports share the directory's searchable rows. A bad
  old permalink cannot prevent using another known path for the same item. No hardcoded programme membership
  is required. #5 will provide the UI for entering a URL; #6 playback.
- The parser assembles the website's public SSR JSON records, binds them
  to the exact station/programme/page requested, and reconciles rows against
  the programme's declared count using the observed ten-row page size. It
  retains broadcaster-provided IDs, titles and time offsets when given; dates
  without offsets stay local, missing fields are unknown. PRP-15 additionally
  retains an optional bounded plain-text description or lead only from
  an already-admitted record bound to the exact programme or episode; it
  does not take generic page marketing text, invent missing descriptions,
  or add requests to collect them. SQLite v9 adds a nullable local column
  without discarding earlier metadata or episode indices. Identified
  artwork references may be resolved by the bounded application image
  cache, not bundled or rehosted. Indexing does not fetch media. Episode identity is scoped
  to station, programme category and article ID. Titles/paths, timestamps
  and shared MP3 locators never merge different episodes.
- Public MP3 references are only opaque IDs from the exact published
  `static.prsa.pl/<id>.mp3` form. An episode detail may designate the same
  host and path with an old HTTP scheme. After validating it against the
  selected permalink, the only candidate is its HTTPS equivalent. The
  resolver returns a candidate file URL and performs no I/O. Non-MP3,
  other origins, query/auth and missing locators do not produce a URL.
  A locator is not a transfer or playback guarantee. Indexing never
  retrieves audio.
- Each accepted observation advances a durable SQLite checkpoint. Pauses,
  transport failures and cancellation leave existing entries searchable.
  Directory identity and reported counts detect some drift. Mutable offset
  pagination is not a consistent snapshot, even when counts agree. A
  terminal pass is still `PARTIAL` and never deletes rows based on omission.
  A local missing/disallowed-redirect/malformed listing counts as a gap;
  the directory pass continues to later programmes and stations. Unknown global shape,
  changed counts, denial or rate limits stop the pass. `lastObservedAt`
  records successful observations, not skips; `skippedListings` is
  per-pass. The public source's quota cooldown gates directory and direct
  imports. There is no scheduled polling or retry.
- A development JVM reached the real public catalogue: the Trójka
  directory returned 111 records (one station and 110 programmes), then
  one Wiernik programme plus ten episode MP3 declarations. One
  [Strefa Dread episode detail](https://www.polskieradio.pl/trojka/audycje/strefa-dread,11445/odcinek/strefa-dread-13-wrzesnia-2026,721ef0b5-3cf6-4b11-b321-1ed3d0af9eef)
  returned article 3730680 and its MP3 declaration independently of the
  directory. Physical Android playback is separate from these checks.
  CI uses authored metadata and a local MockWebServer; no upstream material
  is committed or needed by CI. API 26+ SQLite search retains the separate
  [authoritative fixture contract](ARCHIVE_OFFLINE.md).
