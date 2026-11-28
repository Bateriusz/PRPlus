# PRPlus original programme covers

PRPlus draws its own programme covers on-device. The graphics are original
vector compositions in the app source, not copies, reconstructions or
edits of broadcaster photographs. No photo, logo, font, downloaded image
or image service is bundled or requested by the artwork feature.

## Visual system and identity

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

Home, catalogue shelves, search results, programme/episode details and
the personal library use the same renderer. A Media3 item conveys only its
parent programme ID to the player UI. A new episode from the same programme
keeps its cover; two programmes do not inherit cover identity through a
shared MP3 locator. Rendering does not change player commands, data storage,
network requests, audio data or metadata catalogue behavior. No artwork
permission switch, migration, image cache or backfill is needed. The deployed
catalogue schema remains v4; the supported upgrade is from main, not from
unpublished experimental artwork drafts.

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
