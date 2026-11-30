# PRPlus — Polskie Radio Plus

The [artwork-led archive interface](docs/UI_DESIGN.md) adds Home, Audycje, Favourites and History tabs, global search, dark/light/system appearance and a persistent player with real playback time. Home shows programmes immediately after the directory splash; [programme images](docs/ARTWORK.md) are shared by all episodes with offline original-cover fallbacks.

PRPlus is an independent, unofficial native Android application intended to restore convenient access to archived Polish Radio broadcasts. It was inspired by archived music programmes, especially Trójka's *Rocka klasyka według Wiernika* and *Strefa Dread*, and complements the Rolls & Rocks project.

## MVP

- Automatically index all archived programmes and episodes discoverable through the authorized archive infrastructure identified using both reference programmes, not just Trójka or music shows.
- Browse stations, archived programmes and episodes.
- Search indexed programmes across all stations by programme title or presenter. Open a programme to browse its episodes. Global catalogue freshness, progress and recovery are available under Settings → Stan katalogu → Wyświetl; station surfaces display official logos with local fallbacks.
- Play authorized archived audio directly from its source, including background playback, seeking and media controls.
- Keep favourites, listening history and resume positions locally.

PRPlus does not cover live radio, audio rehosting, mandatory accounts, music recognition or Rolls & Rocks integration in its first release. It is not an official Polish Radio app.

## Project status

The [public catalogue pilot](docs/ARCHIVE_PUBLIC.md) observes official programme pages and verifies sampled public MP3 file paths for both reference programmes. It is opt-in, does not play or save recordings, and cannot prove exhaustive archive coverage. The [foreground catalogue](docs/ARCHIVE_SYNC.md) automatically refreshes station and programme directories on ordinary launch, then indexes episode metadata while you browse. [Shared links](docs/ARCHIVE_BROWSER.md) still require explicit import confirmation. The [archive player](docs/PLAYBACK.md) streams a selected indexed MP3 directly from the public HTTPS media host after an explicit Play action. Deterministic CI uses synthetic fixtures.

The app uses Kotlin, Jetpack Compose, Material 3 and Gradle Kotlin DSL. The metadata catalogue uses SQLite FTS and OkHttp (HTTPS only). Media3 owns audio playback, the media session and the foreground notification. Android CI builds the app and runs tests on a pinned Android emulator.

## Development

- [Requirements](docs/REQUIREMENTS.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Archive storage and search](docs/ARCHIVE_OFFLINE.md)
- [Foreground catalogue sync, coverage report and playback acceptance](docs/ARCHIVE_SYNC.md)
- [Public archive metadata pilot and coverage evidence](docs/ARCHIVE_PUBLIC.md)
- [Private Android tester preparation and acceptance](docs/TESTER_PREPARATION.md)
- [Roadmap and backlog](docs/ROADMAP.md)
- [Archived MP3 playback](docs/PLAYBACK.md)
- [Testing and CI](docs/TESTING.md)
- [Contributor and agent instructions](AGENTS.md)
- [Open issues](https://github.com/Bateriusz/PRPlus/issues)

See [Android build, tests and Android Studio setup](docs/ANDROID_SETUP.md) for the current pinned toolchain and Windows/Linux commands.

## License and third-party rights

Project code is licensed under [Apache License 2.0](LICENSE). That license does not apply to third-party broadcasts, programme metadata, artwork, logos or trademarks. Public accessibility is not by itself authorization to reuse or distribute content. The project name is provisional for distribution; the app must clearly disclose its unofficial status. Public release depends on the source-use and branding review in PRP-1 and PRP-8.
