# PRPlus programme artwork

Owner decision in PRP-13 / PR #25: use the one image published for each
programme on its Polish Radio page for that programme and every episode.
The original PRP-11 local covers remain fallbacks, not the primary images.
No broadcaster image bytes are included in the repository or APK.

During existing directory HTML parsing, record the programme's scoped image
declaration or exact-title image; if absent, the already-scheduled programme
listing supplies its header image when indexed. No additional image or episode
requests occur during the splash. Only known static.prsa.pl image paths and
bounded numeric format variants (including validated direct URLs embedded
in a Next.js image tag) are admitted. Store an opaque pr-art reference in
the existing programme artwork_ref column; episode records never duplicate it.
A missing image on a later observation does not erase the known reference.
The v8 upgrade reopens only previously observed first pages that lack artwork
once, after the directory phase, to backfill existing indices.

Home, catalogue, favourites, history, programme/episode details and both
player screens resolve the same parent identity. The player service passes
only the opaque reference in its private Media3 item extras. Visible artwork
loads asynchronously through a shared 16 MiB bitmap LRU cache; one in-flight fetch per class (station or programme), cache hits without waiting on HTTP, short failure cooldown, bounded content/decode size, HTTPS,
no cookies, credentials, redirects or persistent image cache. Unavailable
or unrecognized source artwork uses the original local cover. Leaving a screen
or foreground cancels its pending image request. No audio policy changes.

The owner supplied the Wiernik programme HTML on 2026-11-29. Its completed
Flight listing contains antenna trojka, categoryId 9101, showName, total 312,
ten episode rows and a programme-level image:
`https://static.prsa.pl/images/b3753a66-dcc5-4410-8bf9-807c78f078ce.file?format=700`.
The loading placeholder has the same image but no total. Both header images
and og:image agree with the completed listing. Prefer the identity-bound
listing image over title-matched HTML images. A minimized synthetic regression
reproduces this structure without copying the complete publisher HTML or any
image/audio bytes. Verify actual image loading for Wiernik, Dread and other
stations using the reviewed APK before acceptance. The source image's
rights/credits and authorization for public distribution remain a PRP-8
release gate, separate from private owner testing. Public availability alone
does not establish redistribution permission.

## Published image framing and official station logos

Published programme images use ContentScale.Fit, centered inside the existing
square without painting unused space or clipping source pixels. Station marks
use the same full-image fit, with the primary station's actual colored
background for Jedynka, Dwójka, Trójka and Czwórka. The static shared-menu
mark is a fallback on the observed station color; PR24, Chopin and Dzieciom
retain their existing neutral plates. This preserves legibility and the
publisher's glyph colors in both appearances.
Fallback artwork retains its original rounded shape.

Station logos use a separate fixed identity map (PublicStationLogos.kt) as
a fallback. The four primary-header profiles in PublicStationBranding.kt
resolve the real mark from the following station pages, using the supplied
HTML / DevTools evidence from 2026-11-29/30:

| Station | Official page and scoped target | Observed fallback background |
| --- | --- | --- |
| jedynka | https://jedynka.polskieradio.pl/ — header nav li.bg-orange, inline SVG viewBox 0 0 126 43 | #F68E1E |
| dwojka | https://www.polskieradio.pl/8,Dwojka — #onAirModern[data-antenna-id=2] .audition-program .logo, inline CSS background URL b1d62fd1-7370-4c78-8a71-2e2cd153e547.file | #009E61 |
| trojka | https://trojka.polskieradio.pl/ — header nav li.bg-trojka, inline SVG viewBox 0 0 113 40 | #D80372 |
| czworka | https://www.polskieradio.pl/10,Czworka — .sticky-menu-content__logo, linked CSS, logotyp_poziomy.eps.svg | #FFF402 |

Resolve the header's inline SVG, scoped img or CSS background-image, and
its solid background-color (including a simple root CSS variable). Fetch
only the known HTTPS station homepage and up to three admitted stylesheets
from that station or its verified theme path. The parser is deliberately
limited to simple scoped selectors; unknown layouts/styles use the observed
fallback, not an arbitrary picture. Never execute scripts or load a WebView.
HTML and CSS are bounded (4 MiB / 2 MiB), SVG 256 KiB; the existing cancellable
HTTP client disables redirects, cookies and credentials. A station-resolution
attempt has a 12-second budget, with shorter per-page/CSS deadlines. If the
legacy homepage or stylesheet fails, the independently observed primary
asset is tried before the older shared-menu mark. SafeStationSvg renders a bounded, static subset
of SVG paths and common shapes/solid fills with Compose PathParser and Android
Canvas; unsupported markup, external references and active content are
rejected. If a new logo or its format cannot be resolved, use the existing
publisher mark, then the local cover. No SVG is interpreted in a browser.

Compose the resolved logo at its original aspect ratio on the identified
background in a 512x512 bitmap and cache it by station identity, separately
from raw programme images even if their URLs coincide. Cache is process-local
and resolution is lazy on visible station surfaces, never during the splash;
station and programme loads remain independent. No added persistent catalogue
schema or background crawler. The actual Czwórka stylesheet/SVG could not be
downloaded in the authoring environment; its observed exact asset remains a
fallback and live APK verification is required.

The following are the original fallback publisher declarations:

| Station key | Publisher declaration (2026-11-29) |
| --- | --- |
| jedynka | Czwórka shared navigation: 61420846-bf36-42d5-9ebd-bf9ab9a733fb.webp, format 120 |
| dwojka | Czwórka shared navigation: 9a98d97e-ec57-4bf3-bf76-ff9d4fc5830b.webp, format 120 |
| trojka | Czwórka shared navigation: f8229d84-643a-4b18-823f-72cbc5cef0f5.webp, format 120 |
| czworka | Czwórka shared navigation: 4ebc48da-9dda-44b7-9084-5c7554cc09d3.webp, format 120 |
| pr24 | Czwórka shared navigation: 8bd86be6-544b-4be5-8887-1799d950755f.webp, format 200 |
| dzieci | https://www.polskieradio.pl/18/10197 — image explicitly labelled Logo Polskiego Radia Dzieciom: https://static.prsa.pl/6c78ae7c-7fac-4a8e-b2bf-d322c942d39b.file |
| chopin | https://reklama.polskieradio.pl/reklamy — Radio Chopin section: https://reklama.polskieradio.pl/_next/image?q=75&url=%2F_next%2Fstatic%2Fmedia%2Fchopin-c.603f3efe.png&w=256 |

The first five are from the owner-supplied HTML of
https://www.polskieradio.pl/10,Czworka, in station-specific program-bar
anchors. All seven exact URLs are pinned by identity in code, including
the single Chopin publisher image endpoint; no general new image proxy is
accepted. The fallback mapping and resolver work with existing station rows without a database
upgrade or extra splash requests. The same image cache and foreground
cancellation are reused for station chips, rows and detail headers.
The seven pinned assets were available during the R12 review. Instrumentation
uses synthetic assets; live presentation in the APK is an owner smoke check.
The local fallback remains available offline. Rights/branding clearance
remains the PRP-8 release gate.

## Original fallback visual system and identity

- **Rocka klasyka według Wiernika** uses an amber pick, a cut-out signal and
  a warm accent over the grooves of a record.
- **Strefa Dread** uses mint and citrus rings, a speaker cone and an echo
  pulse on a deep teal field. The current Trójka programme and its separately
  indexed legacy Czwórka edition share the illustration, not an archive,
  episode, playback or personal-library key.
- Other programmes receive a deterministic mix of three vector motifs, six
  palettes and a mirrored composition, seeded by both the source namespace
  and stable programme ID. The selection survives a title correction.
  Generic covers remain available even when programme artwork is not
  separately assigned. Station and unavailable legacy placeholders without
  a known programme identity use their display title only for their local
  fallback, never to select a bespoke cover.

The precise public-source keys are `trojka:9101`, `trojka:11445` and
`czworka:3960`. The unrelated `czworka:10542` remains generic. These visual
assignments do not restrict catalogue discovery or search. The rounded
square retains its layout in Light, Dark and System modes. Bold silhouettes
and large colour blocks remain identifiable in the 43 dp mini-player;
adjacent text still names the programme or episode and the pictures are
decorative for assistive technologies.

## Adding an original cover

1. Find the existing catalogue's exact parent programme namespace and ID.
   Add the new selection to
   [ProgrammeCoverDesign.kt](../app/src/main/kotlin/pl/prplus/archive/ui/ProgrammeCoverDesign.kt),
   not to station indexing or a title/episode/MP3 lookup.
2. Add an original motif to
   [ArchiveArtwork.kt](../app/src/main/kotlin/pl/prplus/archive/ui/ArchiveArtwork.kt).
   Draw in the existing 100 × 100 vector viewport. Keep a readable main
   shape at 43 dp and the shared rounded clipping; do not copy a photo,
   brand or station logo.
3. Extend the stable-ID unit tests and inspect the actual emulator pixels
   for the new cover and its generic fallback. All surfaces should use
   the same shared renderer, with no networking or new playback work.

## Verification

JVM tests cover exact source and programme selection (including both Dread
editions), stability under rename and varied generic motifs. The Android
test uses production-rendered vector art with synthetic catalogue data and
the existing original loopback MP3. It exercises the actual app screens,
both appearance choices, real Media3 playback/progress, pause, seek, stop,
activity recreation, switching between episodes that share a cover and
switching between programmes that share the same audio fixture.

The required emulator captures are `artwork-home`, `artwork-catalogue`,
`artwork-mini`, `artwork-full`, `artwork-dread-full`, `artwork-fallback`
and `artwork-light`. Their actual, unmodified screen pixels must show the
expected pigments in the measured target cover, including both bespoke
covers on the catalogue screen. The Light capture also checks its visible
background. None of the archive/playback checks depends on real broadcaster
content or external artwork. Local image drawing does not establish anything
about public distribution of archive audio.
