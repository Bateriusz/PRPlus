# PRPlus — Polskie Radio Plus

PRPlus is an independent, unofficial native Android application intended to restore convenient access to archived Polish Radio broadcasts. It was inspired by archived music programmes, especially Trójka's *Rocka klasyka według Wiernika*, and complements the Rolls & Rocks project.

## MVP

- Browse stations, archived programmes and episodes.
- Search by programme, presenter and broadcast date where source metadata permits.
- Play authorized archived audio directly from its source, including background playback, seeking and media controls.
- Keep favourites, listening history and resume positions locally.

PRPlus does not cover live radio, audio rehosting, mandatory accounts, music recognition or Rolls & Rocks integration in its first release. It is not an official Polish Radio app.

## Project status

Planning and research. No Android application or CI workflow has been implemented yet. Start with [PRP-1](https://github.com/Bateriusz/PRPlus/issues/1): establish the actual archive catalog, media availability and permitted access. Do not assume that old public links, an API or a complete archive still work.

The intended stack is Android Studio, Kotlin, Jetpack Compose, Material 3, Gradle Kotlin DSL, AndroidX Media3, Room and OkHttp. GitHub Actions will build and test using the Android SDK and an emulator, without requiring the Android Studio IDE on CI runners. Exact compatible versions will be pinned in PRP-2.

## Development

- [Requirements](docs/REQUIREMENTS.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Roadmap and backlog](docs/ROADMAP.md)
- [Testing and CI](docs/TESTING.md)
- [Contributor and agent instructions](AGENTS.md)
- [Open issues](https://github.com/Bateriusz/PRPlus/issues)

Build and IDE setup instructions will be added when the Android Studio project is bootstrapped.

## License and third-party rights

Project code is licensed under [Apache License 2.0](LICENSE). That license does not apply to third-party broadcasts, programme metadata, artwork, logos or trademarks. Public accessibility is not by itself authorization to reuse or distribute content. The project name is provisional for distribution; the app must clearly disclose its unofficial status. Public release depends on the source-use and branding review in PRP-1 and PRP-8.
