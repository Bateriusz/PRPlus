# PRPlus requirements

Status: initial product baseline; source access not yet verified.

## Product goal

Provide a familiar Polish-language Android interface dedicated to listening to archived Polish Radio broadcasts. The initial focus is archival music programmes (notably Rocka klasyka według Wiernika), but the catalog should cover supported stations and programme types rather than hardcoding one show. The project is complementary to the official app and independent from it.

## MVP functional requirements

| ID | Requirement |
| --- | --- |
| FR-01 | Browse supported stations, programmes and episodes in chronological order. |
| FR-02 | Search/filter by programme, presenter and broadcast date when source data supports it. Missing metadata must not be fabricated. |
| FR-03 | Display episode details, source attribution and media availability; handle unavailable items explicitly. |
| FR-04 | Stream permitted archived audio from the source; play/pause, elapsed time, duration and seek if supported. |
| FR-05 | Play in the background with standard media notification, lock-screen and headset controls; handle audio focus/interruption. |
| FR-06 | Persist favourite programmes, listening history and resume positions locally across app restarts. Allow clearing history and removing favourites. |
| FR-07 | Show loading, empty, offline/cache, unavailable audio and recoverable error states; support retry. |
| FR-08 | Use Polish strings, accessible labels/touch targets, font scaling and light/dark themes. |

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

PRP-1 establishes the catalog/media contract, historical coverage (sampled, with limits), technical feasibility, permitted access and source/branding restrictions. If no authorized source is identified, do not implement production access until resolved. A neutral mock-backed app may be developed only with explicit coordination. PRP-8 requires physical acceptance and source-use/branding review before public distribution. A public code repository is not permission to redistribute any third-party content.
