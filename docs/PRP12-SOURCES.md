# PRP-12: what the public catalogue actually declares

## Baseline (main `1ee2edca`)

The owner saw programme names but only some Wiernik episodes could be played.
The exact installed APK hash, local index state, unavailable article IDs and player
errors were not captured, so this is a **code-level reproduction**, not a device trace.
On an empty database, one discovery tap could fetch Trójka's directory followed by
only seven Wiernik pages. Recognizing a programme in local search said nothing
about its episode listing. Non-imported directory entries had no direct fetch
action. A locally absent episode never reached the resolver, transport or decoder.
This explains a sufficient cause of the symptom; it does not prove all non-playing
episodes failed for the same reason.

## First-party metadata sample, 2026-11-29 UTC

Manual HTTPS **catalogue HTML** GETs (no login or audio requests). For each
modern listing below, inspect the ordinary page's inline
`self.__next_f.push` data, match `urlParts` to the path (including `?page=N`),
and match `antenna` and `categoryId` before counting `showEpisodes`.
Reported totals refer to articles across that programme at observation time,
not the number of unique or playable recordings. The observed page size is ten.
The sample below is not an exhaustive crawl.

| Station / programme (category) | Sample | Reported rows / expected pages | Rows on sampled page / MP3 candidates | Article IDs, dates (first and last sampled) |
|---|---|---:|---:|---|
| Trójka, [Rocka klasyka według Wiernika (9101)](https://www.polskieradio.pl/trojka/audycje/rocka-klasyka-wedlug-wiernika,9101?page=32) | p32 | 312 / 32 | 2 / 2 | 2680114, 2680113 (2021-02-12) |
| Trójka, [Strefa Dread (11445)](https://www.polskieradio.pl/trojka/audycje/strefa-dread,11445?page=10) | p10 | 91 / 10 | 1 / 1 | 3494553 (2025-03-05); initial metadata request timed out, later explicit check succeeded |
| Trójka, [Rock’n’roll – historia powszechna (8685)](https://www.polskieradio.pl/trojka/audycje/rocknroll-historia-powszechna,8685) | p1 | 61 / 7 | 10 / 10 | 3756199 (2026-11-22), 3730061 (2026-09-13) |
| Dwójka, [Głosy z przeszłości (755)](https://www.polskieradio.pl/dwojka/audycje/glosy-z-przeszlosci,755) | p1 | 235 / 24 | 10 / 10 | 3750046 (2026-11-05), 3720050 (2026-08-14) |
| Czwórka, [12 cali na godzinę (6327)](https://www.polskieradio.pl/czworka/audycje/12-cali-na-godzine-12h-audycja-archiwalna,6327) | p1 | 424 / 43 | 10 / 10 | 3703215 (2026-06-26), 3672334 (2026-04-10) |
| Jedynka, [100 sekund polszczyzny (4417)](https://www.polskieradio.pl/jedynka/audycje/100-sekund-polszczyzny,4417) | p1 | 510 / 51 | 10 / 10 | 3757978 (2026-11-28), 3735827 (2026-09-26); initial metadata timeout, retry succeeded |
| Polskie Radio 24, [24 pytania (5553)](https://www.polskieradio.pl/pr24/audycje/24-pytania-,5553) | p1 | 3657 / 366 | 10 / 10 | 3757727 (2026-11-27), 3753726 (2026-11-17) |
| Dzieciom, [Bajkowe granie (9427)](https://www.polskieradio.pl/dzieci/audycje/bajkowe-granie-audycja-archiwalna,9427) | p1 | unknown | unknown | Directory linked programme; received HTML included a placeholder without a final `showEpisodes` + `total` record; **gap, not zero episodes** |
| Chopin, [Chopin live (6938)](https://www.polskieradio.pl/chopin/audycje/chopin-live,6938) | p1 | unknown | unknown | Same unresolved shape; not evidence of a withdrawn or empty archive |

The table covers a sample on each modern antenna. **53/53** parsed listing rows
in this sample had one supported MP3 declaration, two programme metadata pages
were unresolved, and **zero audio files were requested**. This is not a playback
success rate, nor a report that every page in these programmes was fetched.

On the first pages of 8685 and 755, the publisher's episode cards link to
[3756199](https://www.polskieradio.pl/trojka/audycje/rocknroll-historia-powszechna,8685/odcinek/rocknroll-historia-powszechna-rok-2010,793c709c-52e4-4d75-a8dc-c1ed3ad6aa05)
and [3750046](https://www.polskieradio.pl/dwojka/audycje/glosy-z-przeszlosci,755/odcinek/michal-urbaniak-4-nowy-jork,188c6e86-327b-4dec-b5b9-fc9a79558d99).
The detail declares an old HTTP static.prsa.pl MP3 locator, article ID and durations
of 2,778 and 762 seconds respectively. The corresponding listings declare HTTPS.
These are source properties, **not** transport measurements, decoded samples,
or proof that each second is playable.

The [legacy Czwórka archive](https://www.polskieradio.pl/10,Czworka/10318,Audycje-archiwalne)
is a different document format. Its historical Dread programme is not Trójka 11445:
do not merge them by title or infer any CDN files from the old page. The [earlier
audit](ARCHIVE_PUBLIC.md) records the seven modern directories and the historical
Wiernik directory omission. Neither the website nor its CDN provides a proven
all-time denominator.

## Resolution and gaps

- Listing path, title and article ID alone do **not** prove audio availability.
  Only an explicit allowlisted `sounds` declaration is a candidate. Each accepted
  sample was a single string in an array. Identical declarations in one article
  collapse; distinct episodes sharing a file remain distinct articles.
- No additional origin, extension, credentials, query-bearing path, redirect, or
  CDN enumeration is justified by this evidence. Retain the original strict
  HTTPS MP3 transport. A matching legacy HTTP declaration on an exact detail is
  normalized to its HTTPS counterpart; the app never fetches cleartext audio.
- No observed sample established semantics for multiple distinct recordings in a
  single article. Do not select a first recording arbitrarily or invent episode
  IDs/part numbers. Such declarations are a typed unsupported gap pending evidence
  for recording selection and resume semantics.
- A missing declaration is different from a nonempty unsupported declaration.
  A unique same-programme, title-matching card may identify an ordinary **metadata**
  route for a fallback check. Repeated titles, multiple matching routes, or absent
  cards provide no unambiguous route. Do not synthesize a URL from a file ID, or
  turn the UUID in a permalink directly into an MP3. Require the same stable
  article ID on the fetched detail before accepting any result.
- Source HTML, artwork, recordings, private URLs and request headers are not
  distributed as fixtures. Synthetic tests are separate from opt-in broadcaster
  checks. No live Media3 playback or physical validation is asserted by this
  report. PRP-8 remains blocked on representative playback and owner acceptance.
