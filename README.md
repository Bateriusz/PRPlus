# PRPlus — Polskie Radio Plus

PRPlus is an independent, unofficial native Android application intended to restore convenient access to archived Polish Radio broadcasts. It was inspired by archived music programmes, especially Trójka's *Rocka klasyka według Wiernika* and *Strefa Dread*, and complements the Rolls & Rocks project.

## MVP

- Automatically index all archived programmes and episodes discoverable through the authorized archive infrastructure identified using both reference programmes, not just Trójka or music shows.
- Browse stations, archived programmes and episodes.
- Search the entire indexed archive from the home screen without first choosing a station; search programme/episode titles, presenter and broadcast date where source metadata permits. Show index freshness and incomplete coverage.
- Play authorized archived audio directly from its source, including background playback, seeking and media controls.
- Keep favourites, listening history and resume positions locally.

PRPlus does not cover live radio, audio rehosting, mandatory accounts, music recognition or Rolls & Rocks integration in its first release. It is not an official Polish Radio app.

## Project status

[Archive research and evidence](docs/research/polish-radio-archive.md): both reference programmes have public episode records, but no verified authorization, full-archive enumeration contract or direct playback path has been established for PRPlus. Production integration is blocked. The neutral Android scaffold and its deterministic CI do not need live radio access.

The scaffold uses Kotlin, Jetpack Compose, Material 3 and Gradle Kotlin DSL. Media3, Room and OkHttp remain planned for the feature tasks, not bundled as unused dependencies. The Android CI workflow builds the app and runs tests on a pinned Android emulator.

## Development

- [Requirements](docs/REQUIREMENTS.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Offline archive data contract](docs/ARCHIVE_OFFLINE.md)
- [Roadmap and backlog](docs/ROADMAP.md)
- [Testing and CI](docs/TESTING.md)
- [Contributor and agent instructions](AGENTS.md)
- [Open issues](https://github.com/Bateriusz/PRPlus/issues)

See [Android build, tests and Android Studio setup](docs/ANDROID_SETUP.md) for the current pinned toolchain and Windows/Linux commands.

## License and third-party rights

Project code is licensed under [Apache License 2.0](LICENSE). That license does not apply to third-party broadcasts, programme metadata, artwork, logos or trademarks. Public accessibility is not by itself authorization to reuse or distribute content. The project name is provisional for distribution; the app must clearly disclose its unofficial status. Public release depends on the source-use and branding review in PRP-1 and PRP-8.
