# Architecture — initial direction

The app has a Compose catalogue browser, direct archived MP3 playback and a device-only personal library. The [offline catalogue substrate](ARCHIVE_OFFLINE.md) defines metadata storage and search; source coverage remains observational. See the [PRP-1 source decision](research/polish-radio-archive.md) and [pinned Android setup](ANDROID_SETUP.md).

## System boundary

Prefer a self-contained Android client with direct authorized access to Polish Radio's public catalog and media infrastructure. Discover actual catalogue/API and media hosts using both Rocka klasyka według Wiernika and Strefa Dread. The logical archive boundary, shared or separate hosting, stable identifiers, enumeration, metadata coverage, seek support and permission are unknown. A common CDN hostname is not enough to prove a common catalogue. Do not hardcode assumptions before the research.

```mermaid
flowchart TD
    UI[Compose archive UI] --> VM[ViewModels and UI state]
    VM --> Catalog[Catalog repository]
    Catalog --> Adapter[Authorized source adapter]
    Adapter --> PR[Polish Radio catalog]
    Catalog --> Index[Archive enumeration and refresh]
    Index --> Adapter
    Index --> DB[(Searchable metadata index)]
    Catalog --> DB
    VM --> Library[Local library repository]
    Library --> DB2[(Room favourites and history)]
    UI --> Controller[Media3 controller]
    Controller --> Service[MediaSessionService / ExoPlayer]
    Service --> Media[Authorized archive media URL]
    Service --> Library
```

Arrows to source systems are conditional on research/authorization. Local repositories expose interfaces with fake implementations for tests; avoid coupling UI models to the upstream schema.

## Proposed components

- **UI:** Compose, Material 3, navigation, ViewModels with immutable observable state; station/programme/episode screens, global search independent of station selection, player, personal library; expose partial index and freshness states.
- **Data:** An explicit source adapter, normalized station/programme/episode models, paging and error classification. The public pilot uses cancellable OkHttp HTTPS and SQLite FTS; its [observational contract](ARCHIVE_PUBLIC.md) never asserts authoritative completeness. Retain source IDs, timestamps, provenance and uncertainty about media. Avoid speculative API details.
- **Indexing/search:** Enumerate the entire authorized logical archive, not a curated list. Page to completion with checkpoints, deduplicate stable source IDs, resume interrupted imports and refresh changes/removals incrementally. Reconcile source counts or other coverage evidence; report partial coverage rather than assuming completeness. Provide efficient global programme/episode queries (e.g. Room FTS or indexed normalized fields) with Polish text handling and title variants. Do not fetch media solely for metadata indexing.
- **Persistence:** SQLite FTS for the rebuildable catalogue; independent Room database for favourites and listening history. See [personal library](PERSONAL_LIBRARY.md) for schema and privacy. No persistent audio storage.
- **Playback:** AndroidX Media3 ExoPlayer hosted in MediaSessionService, controlled through MediaController; audio focus, media notification, lifecycle and interruptions handled centrally. A private indexed-episode command only admits the public HTTPS MP3 locator; no arbitrary media URI is accepted. See [playback](PLAYBACK.md). The service saves and restores listening progress by the indexed episode identity.
- **Test seams:** Injectable source/repository/clock where appropriate; synthetic fixtures, local HTTP/MockWebServer, fake catalog for UI and real playback instrumentation.

The scaffold starts with one `:app` module: `pl.prplus.archive` is the launcher boundary, `ui` contains the Compose screen and `ui.theme` the visual theme. `catalog` now contains the offline metadata model, source contract and SQLite implementation. The `playback` package owns the media service and `library` owns the separate Room data. Keep source, player and personal storage out of the UI; do not add empty modules or dependencies before they are used. The application ID remains provisional.

## Backend decision

Do not deploy a backend by default. PRP-1 must document direct client feasibility and alternatives, including archive size, enumeration cost, on-device storage, refresh/request load, global search completeness, rights and operational costs. If a custom backend is genuinely required (e.g. authorized indexing), propose an explicit architecture decision and obtain approval before implementation; do not use it to bypass restrictions or mirror media.

## Security and privacy

HTTPS, bounded request timeouts and retry/backoff, respect source limits; no credentials embedded in app or repo. Redact sensitive network metadata. Validate untrusted source data and handle malformed/removed episodes. Local-only listening data with clear/remove controls. No official marks or claims of affiliation. No production signing keys in GitHub or source control.
