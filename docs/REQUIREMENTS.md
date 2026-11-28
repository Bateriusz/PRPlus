# PRPlus requirements

Status: initial product baseline; source access not yet verified.

## Product goal

Provide a familiar Polish-language Android interface dedicated to listening to archived Polish Radio broadcasts. The mandatory discovery references are Rocka klasyka według Wiernika (also written Rocka klasyka wg Wiernika) and Strefa Dread. Identify their catalogue and media hosts and the logical archive(s) serving them. The target is all archived programmes and episodes discoverable through that authorized infrastructure, regardless of station, genre or presenter, not merely music or those two programmes. A shared media/CDN hostname does not by itself establish the catalogue boundary; if the references use separate archives, document the evidence and justified scope in PRP-1. The project is complementary to the official app and independent from it.

## MVP functional requirements

| ID | Requirement |
| --- | --- |
| FR-01 | Browse supported stations, programmes and episodes in chronological order. |
| FR-02 | Global search across all indexed programmes and episodes from the home screen without station preselection. Match programme/episode titles, presenter and broadcast date when available; distinguish programme/episode results, support Polish case/diacritic-insensitive matching and common title variants. Station/date filters refine results. Missing metadata must not be fabricated. |
| FR-03 | Display episode details, source attribution and media availability; handle unavailable items explicitly. |
| FR-04 | Stream permitted archived audio from the source; play/pause, elapsed time, duration and seek if supported. |
| FR-05 | Play in the background with standard media notification, lock-screen and headset controls; handle audio focus/interruption. |
| FR-06 | Persist favourite programmes, listening history and resume positions locally across app restarts. Allow clearing history and removing favourites. |
| FR-07 | Show loading, empty, offline/cache, unavailable audio and recoverable error states; support retry. |
| FR-08 | Use Polish strings, accessible labels/touch targets, font scaling and light/dark themes. |
| FR-09 | Automatically enumerate and index all discoverable programme/episode metadata across the identified archive, with stable IDs, deduplication, resumable initial indexing and incremental refresh. No hardcoded reference-only list or bulk audio retrieval. |
| FR-10 | Expose index progress, freshness, known coverage and incomplete/offline status; distinguish empty search from not-yet-indexed data. Verify completeness against enumeration evidence and available source totals; disclose gaps. |

## Non-functional requirements

- Native Android Studio project at root, importable on Windows and Linux; reproducible Gradle wrapper and pinned toolchain.
- GitHub Actions required checks for debug build, unit tests, Android lint and emulator instrumentation; actionable diagnostic artifacts on failure.
- Production source availability is not a dependency of required PR tests.
- Prefer direct HTTPS streaming and local metadata persistence; minimize network traffic and sensitive data collection. No mandatory account, analytics or remote history storage.
- No persistent copies of broadcasts; only ordinary transient playback buffering. Do not assume rights to metadata, media or artwork. Use original assets and transparent unofficial attribution.
- Validate physical-device audio, interruption handling and Bluetooth before release, not just emulator functionality.

## Out of scope for MVP

Live radio, music fingerprinting, Rolls & Rocks and playlist integrations, other broadcasters, cloud sync, Android Auto, persistent audio download and public store distribution without separate owner approval. A backend is not part of the baseline unless research establishes a need and authorized design.

## Research and release gates

PRP-1 independently verifies the catalogue-to-media paths for both mandatory references, identifies shared or separate infrastructure, establishes archive-wide enumeration/indexing feasibility and coverage (verified totals where available, sampled evidence and limitations otherwise), the catalog/media contract, permitted access and source/branding restrictions. If complete enumeration is not possible through permitted mechanisms, report an explicit scope blocker and propose an authorized alternative. PRP-4 implements the production index and PRP-8 validates global search, playback of both references and coverage evidence. If no authorized source is identified, do not implement production access until resolved. A neutral mock-backed app may be developed only with explicit coordination. PRP-8 requires physical acceptance and source-use/branding review before public distribution. A public code repository is not permission to redistribute any third-party content.
