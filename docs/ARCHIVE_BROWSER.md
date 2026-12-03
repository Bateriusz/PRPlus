# Browsing the archive (PRP-5)

The [artwork-led shell](UI_DESIGN.md) provides independent Home, Audycje, Favourites and History tabs. Top-bar Search covers programmes across all indexed stations; the new shelves are bounded previews, not catalogue limits.

On an ordinary launcher start the app shows the bounded directory refresh
described in [Archive sync](ARCHIVE_SYNC.md), then browses its local snapshot
while the same foreground session indexes episode metadata. Home displays programme cards without waiting for any episode. A full station view presents a two-column cover grid; a programme opens its own hero and episode list. Episode art uses its own declaration when known, with the programme cover as fallback. Home does not
have a routine start button or a global status card. Settings → Stan katalogu → Wyświetl shows global status and recovery without replacing cached rows. Receiving or previewing a link is not the
ordinary launcher path and never imports it. Slate/earth colours and branding
come from the existing original theme and icon.

- **Browse:** select an antenna, programme and episode. Episode pages put
  newest known local broadcast times first, then entries without a known
  broadcast time. Previous/next pages are selectable for long collections.
- **Search:** use *Szukaj w całym archiwum* from the start screen before
  selecting an antenna. Results are indexed locally across all saved
  stations; only programme title and presenter matches appear, with the
  kind and source filters applied in SQL before the first 50 results.
  SQLite handles Polish case/diacritics and the Wiernik abbreviation.
  Open the selected programme to browse episodes; the underlying repository
  still supports all-entry/date queries for non-UI callers.
- **Add a public link:** use *Dodaj audycję z linku* from home or search,
  including when no stored result is found. Paste the exact public programme
  or episode link, see its validated source/type and confirm *Dodaj do
  katalogu*. Android’s Sharesheet accepts plain-text links and opens the
  same preview. Receiving an intent is not confirmation. The preview
  does not load a title or audio. After an import commits, navigation uses the
  returned stable catalogue identity, never a guessed slug or CDN ID. Newly
  saved episodes appear while the confirmed programme continues importing.
  If interrupted, use *Kontynuuj pobieranie odcinków*; it resumes the saved
  checkpoint. Even a programme link with a last-page parameter imports from
  the first page, and separately published parts remain separate episodes.
  Programme entry shows existing episodes immediately and requests missing
  pages once per visit using the existing indexed continuation, without a
  manual start button. It does not automatically retry a known failure or
  pending source backoff. Leaving cancels the automatic priority request
  without undoing committed rows or unrelated discovery. Programme-specific
  counts and gaps are available under *Szczegóły listy odcinków*; a simple
  completion or incomplete indicator stays visible. Completion is
  independent of partial coverage across the whole archive. The last
  programme link that successfully committed a page is stored separately
  from the catalogue's mutable programme URL; a failed alias cannot replace
  its checkpoint or completion. See [public source boundaries](ARCHIVE_PUBLIC.md).
- **Partial/offline:** the dedicated catalogue-status screen in Settings displays
  index coverage, last successful observation, gaps, saved counts, live progress,
  typed errors and retry/continue/stop actions. A programme detail shows progress
  and Stop only for its own outstanding fetch. A priority fetch can be stopped
  without interrupting an unrelated catalogue pass; its last failure remains
  visible after its own progress disappears. The normal browsing screens stay clean. An empty local result
  does not prove an episode is absent online. Refresh/import retries are
  explicit and preserve saved data and source backoff. Leaving the app
  cancels network work, leaving committed checkpoints intact.
- **Details/player:** show source metadata, optional expandable publisher
  descriptions, and whether a public MP3 locator was declared. Programme
  play selects the newest playable stored episode; episode details remain
  separate and honour the current player's actual play/pause state.
  Tapping *Odtwórz* starts the [archive player](PLAYBACK.md).
  Browsing, preview, and import never request audio; playback is direct
  HTTPS streaming without recording storage or rehosting.
- **Navigation and accessibility:** system Back and labelled on-screen Back
  retain query, page and per-screen scroll. One bottom navigation bar remains
  available across the browser, its overlays, and the full player. Screen headings, text labels,
  48dp+ touch targets, UI that wraps with font size and system colour schemes
  support accessible viewing. The home screen discloses independence.

## Validation

Deterministic Compose instrumentation uses fixture metadata, including
canonical Wiernik and Strefa Dread, an unrelated programme beyond the first
antenna page, an initially unlisted programme, an exact episode link,
an unavailable locator and offline retry. Launcher instrumentation tests
real Android intent preview and recreation without confirming it.
No public network service is needed by the required CI jobs. The existing
`android-instrumentation-evidence` artifact also collects actual emulator
screenshots of the home, unconfirmed link preview and complete 312-episode
synthetic programme. No broadcaster webpage is captured.
