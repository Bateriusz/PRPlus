# PRP-11: programme artwork

**Release status: publisher artwork disabled.** The app can discover technically
valid candidates from already user-requested programme HTML, but has no
production display or cache grants. Debug builds behave the same except when the
instrumentation process explicitly installs deterministic, original fixtures.
Neither a publicly accessible URL, an HTTP cache header, a programme logo,
an app opt-in, nor an owner preference is authority to reuse a photograph.
Do not mark the authentic-cover goal delivered or close #19 based on fixture
screenshots. Resolve #19 first through verified asset-specific permission or
explicit owner disposition of the unresolved authentic-cover goal. The later
#8 release gate independently checks precise permitted use, credits, privacy
and owner visual acceptance before distributing any enabled publisher art.

## Public source evidence (2026-11-28 UTC)

Only four canonical programme HTML pages and bounded metadata-only HEAD requests
were examined. No original cover image response body or audio was requested
or copied into the repository. Programme HTML can contain publisher-side inline
blur placeholders. They are never decoded, stored or used as user artwork.

| Official programme | Programme-page evidence | Image headers only |
| --- | --- | --- |
| [Rocka klasyka według Wiernika (Trójka 9101)](https://www.polskieradio.pl/trojka/audycje/rocka-klasyka-wedlug-wiernika,9101) | Programme-specific header: visible title image and blurred background use the same locator; `og:image` matches. The owner's visual reference is the blue-lit guitarist. | HEAD timed out in this environment; bytes, decoded dimensions and comparison against the provided visual were not verified. |
| [Strefa Dread (Trójka 11445)](https://www.polskieradio.pl/trojka/audycje/strefa-dread,11445) | Same mechanism, distinct locator; not the separate Czwórka programme ID. | HTTP 200, WebP, 42,508 bytes declared. |
| [Kronika sportowa (Jedynka 2953)](https://www.polskieradio.pl/jedynka/audycje/kronika-sportowa,2953) | Same programme-specific header and head corroboration, distinct locator. | HTTP 200, WebP, 25,134 bytes declared. |
| [Płytomania (Dwójka 651)](https://www.polskieradio.pl/dwojka/audycje/plytomania,651) | Same programme-specific header and head corroboration, distinct locator. | HTTP 200, WebP, 93,136 bytes declared. |

Each observed programme has a canonical first-page link and the exact image shape
`https://static.prsa.pl/images/<lower-case UUID>.file?format=700`. The repeated
`srcset` entries on these pages use one locator despite their width hints.
The mobile/desktop header uses `img.rounded-xl` for the visible image inside the
programme hero; the matching blurred background is not a second cover.
The head includes a later generic Twitter fallback on another host. Social
metadata alone is not a cover, and conflicting corroboration is rejected.
Hidden, inert, navigational, unfamiliar or wrongly labelled images alone are
not evidence of a visible cover or confirmed absence. Declared foreground
image locators must agree with the verified candidate; lazy attributes cannot
overrule a conflicting real `src` or `srcset`. The accepted candidate list
uses only bare URLs or valid, positive, nonconflicting width/density
descriptors under the [HTML source-set rules](https://html.spec.whatwg.org/multipage/images.html#srcset-attributes).
The recognizer keeps commas inside a URL token distinct from unambiguous
candidate separators; a combined or off-contract URL is rejected.
Inline background placeholders
are always ignored.
Only a programme-specific visible image with matching title on the verified
canonical programme page is a candidate. Supported alternative markup includes
an explicit programme hero header, `picture/source`, and validated lazy
attributes. Resolve relative text against the official page, then apply the
same exact path/origin contract; an official-page relative logo is not allowed.
Never look at media inside episode listings, inline data/style, traffic pixels,
site/station logos, scripts or unrelated pages. Do not infer image media type,
quality or exact dimensions from a `.file` suffix, CSS, or social width hints.
There is no promise this markup covers all stations, styles or historic routes.

The [current Polish Radio terms](https://www.polskieradio.pl/13/11807/Artykul/3643432,Regulamin)
(2026-02-04) restrict service use to personal use (§IV.7) and specify prior
written consent for material copying, storage and distribution (§V.1–3).
Some dedicated materials can have separate terms (§II). The separately
[published older multimedia licensing document](https://static.polskieradio.pl/974aa623-73c2-473f-a7cb-3f96e48f46fc.file)
does not identify these photos or establish coverage for PRPlus. No applicable
asset-specific display, hotlink or offline cache grant, approved credit, or
rights-holder attestation was found for these four images. There has been no
outreach and no assumed licence. These are release findings, not legal advice.
Any future trusted grant must bind the exact programme and image identity,
spell out whether memory/on-device disk caching is permitted, supply the
required credit and be reviewed, not inferred from a self-declared HTML tag
or enabled by a network/config flag. Where per-use display/credit obligations
differ from this UI, implement and review them before granting that asset.

## Metadata and existing installations

Catalogue schema v5 adds `archive_programme_artwork` and a separate
`archive_artwork_scan` checkpoint. The artwork table is a programme-only
sidecar with stable namespace/source ID, validated canonical path, optional
opaque image UUID and credit, and observation time. It contains no image bytes
or executable legacy references. Optional programme-page extraction occurs
only for canonical page one and is committed with accepted catalogue results;
it does not request image bytes or a new episode page. Imported standalone
episodes use the parent programme identity, not an episode photo or a playback
URL. An independently requested programme page supplies the parent candidate.
Directory-only metadata and malformed/transient observations cannot erase a
prior good candidate; only positively recognised, active, complete
programme headers with no picture can confirm a missing observation. Empty
hidden and template headers or an incomplete alternative leave the previous
finding uncertain. Picture source variants may corroborate but cannot
replace a supported source on the visible image itself. A picture without its
image remains unresolved, never an assertion of absence. Replacements change the typed locator. No changes are
made to the FTS, episode pagination, main/scoped import checkpoints or Room
personal library. Deleting a programme cascades to its artwork sidecar only.

When an approved source is actually available, Settings exposes **Zaktualizuj
okładki zapisanych audycji** after opt-in. Each invocation reads at most six
already-indexed programmes by stable keyset, using validated previously
discovered/accepted first-page routes, not a station-directory crawl. It
persists progress with each accepted item, skips individual unusable routes
or malformed admitted programme documents without erasing known art, honours shared transport pacing/429 and a persisted retry window, and can stop
on Background or Cancel and resume after re-opening the app. Complete means
the observed local scan window was exhausted, not that the publisher archive
has been fully indexed. Re-run is explicit; the first re-run after completion
invalidates image cache for a publisher that changes bytes at a stable locator.
Backfill never plays or fetches MP3, does not re-import episode rows and sends
no authenticated requests. Release builds with no approved source do not offer
an enabled switch or start a backfill.

## Loading, privacy and presentation

- A separate, independent TLS-only artwork client accepts only the exact
  reviewed host, path and query above. It has no redirect allowance, cookies,
  auth, automatic retries, general search, proxies implemented by PRPlus or
  connection to the audio transport. HTTPS status alone does not confer a
  grant. HTTP failures use typed fallback without draining rejected bodies.
- Remote loading requires both a trusted asset grant and explicit user opt-in,
  and only runs while the Activity is foreground and an artwork surface is
  at least 20% visible for 90 ms. Loss of interest cancels the last shared
  consumer. Two wire requests and two downsampled decodes can be active;
  starts are spaced by 180 ms, with a 7 s total network cap. Bad responses
  use a short bounded negative cache and service backoff. Only new visibility,
  an explicit retry path or a metadata change triggers another attempt.
- A network response is capped at 1,500,000 bytes. PNG, JPEG and WebP only;
  require the actual decoded type to match the advertised one, max 4,096 px
  per side and 10 MP total, and downsample into the 96/192/384/768 px buckets.
  Decoder, HTTP and disk work are off the main thread. A small decoded LRU
  holds about 8 MiB and the temporary validated wire LRU about 3 MiB.
- For a grant that specifically allows disk, valid images are stored in a
  scoped Android cache directory only: 20 MiB, up to 7 days, with oldest
  writes evicted for space. No media paths, episode records, user account
  or analytics are persisted with the image. Stale/corrupt files are removed.
  Disabling hides both memory and disk art and stops network work; the user
  can clear the dedicated cache without deleting archive/personal data. While
  enabled, a new eligible visible load can refill the cache after a clear.
  An approved cached image can display without network; otherwise use fallback.
  A prepared one-bit consent preference is revoked in the action turn, not
  queued in the disposable Activity scope. Android owns the disk commit during
  the normal lifecycle. Explicit cache removal runs independently of that scope;
  another controller waits for a pending removal before showing disk data.
- A single parent-programme renderer is shared by the home feature, shelves,
  catalogue/search, details, personal rows, mini-player and full player.
  Thumbnails crop, detail/player artwork fits inside a stable rounded frame.
  Playback passes only a stable parent ID through Media3; no artwork URI,
  album download, second player or seek/restart is created. The current
  playhead and permissions aren't dependent on optional images. The app
  is independent and provides the validated official programme link where
  available. A detail credit appears only with its actual rendered publisher
  image; the original fallback is never attributed to a photographer. Real source photos are not bundled or rehosted.

## Verification

Required CI stays entirely on synthetic programme HTML, original raster
art generated in the Android tests and the existing original loopback MP3.
Tests exercise canonical programme focus, relative/lazy/picture metadata,
uncertain/absent observations, migration, cancellation across a bounded local
backfill, playback identity, cache/revocation and the real pinned TLS client
via an isolated loopback. Named captures: `artwork-home`, `artwork-mini`,
`artwork-full` and `artwork-fallback`, alongside all previous required
screens. The Home evidence accepts only an unmodified screen frame whose
measured featured card actually paints the synthetic artwork; the presence
of an image node in Compose semantics alone is not a render fence. These
prove the fixture path only. Running audio in the emulator
is not a statement about physical sound quality or permission to play/display
an actual publisher asset.
