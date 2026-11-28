# Architecture — initial direction

This is a proposal, not a description of implemented code. Finalize the source decision in PRP-1 and toolchain in PRP-2.

## System boundary

Prefer a self-contained Android client with direct authorized access to Polish Radio's public catalog and media infrastructure. The actual endpoints, stable identifiers, metadata coverage, seek support and permission are unknown. Do not hardcode assumptions before the research.

```mermaid
flowchart TD
    UI[Compose archive UI] --> VM[ViewModels and UI state]
    VM --> Catalog[Catalog repository]
    Catalog --> Adapter[Authorized source adapter]
    Adapter --> PR[Polish Radio catalog]
    Catalog --> DB[(Room metadata cache)]
    VM --> Library[Local library repository]
    Library --> DB2[(Room favourites and history)]
    UI --> Controller[Media3 controller]
    Controller --> Service[MediaSessionService / ExoPlayer]
    Service --> Media[Authorized archive media URL]
    Service --> Library
```

Arrows to source systems are conditional on research/authorization. Local repositories expose interfaces with fake implementations for tests; avoid coupling UI models to the upstream schema.

## Proposed components

- **UI:** Compose, Material 3, navigation, ViewModels with immutable observable state; station/programme/episode screens, player, personal library.
- **Data:** OkHttp and explicit source adapter, normalized station/programme/episode models, paging and error classification. Retain source IDs, timestamps, provenance and explicit media-unavailable state. Avoid speculative API details.
- **Persistence:** Room for metadata cache, favourites and listening history. Distinct retention policies. Migrations when schemas change. No persistent audio storage.
- **Playback:** AndroidX Media3 ExoPlayer hosted in MediaSessionService, controlled through MediaController; audio focus, media notification, lifecycle, interruptions and resume handled centrally.
- **Test seams:** Injectable source/repository/clock where appropriate; synthetic fixtures, local HTTP/MockWebServer, fake catalog for UI and real playback instrumentation.

Start with a single app Gradle module and logical packages; split only when justified. Select compatible stable SDK/JDK/AGP/Kotlin/Compose/Gradle versions in PRP-2, record rationale and pin versions including wrapper checksum. Keep application ID provisional until release decisions.

## Backend decision

Do not deploy a backend by default. PRP-1 must document direct client feasibility and alternatives, with rights and operational costs. If a custom backend is genuinely required (e.g. authorized indexing), propose an explicit architecture decision and obtain approval before implementation; do not use it to bypass restrictions or mirror media.

## Security and privacy

HTTPS, bounded request timeouts and retry/backoff, respect source limits; no credentials embedded in app or repo. Redact sensitive network metadata. Validate untrusted source data and handle malformed/removed episodes. Local-only listening data with clear/remove controls. No official marks or claims of affiliation. No production signing keys in GitHub or source control.
