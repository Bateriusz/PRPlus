# PRPlus artwork-led archive UI

PRPlus is an independent archive listener, not an official Polish Radio app. The
brief uses the owner's described information hierarchy (rounded charcoal home,
artwork shelves, a global search screen and a persistent player strip). The
wordmark, icon and fallback graphics are PRPlus's own. The owner's reference
screenshots are not included here; runtime screenshots are for owner comparison.
[Programme artwork](ARTWORK.md) now uses the broadcaster's published programme image when available, with the original PRP-11 local cover as fallback.

## Navigation and layout

- **Główna** uses the local station and programme index and personal shelves.
  Its generic programme rail is populated immediately after the directory splash,
  even with zero indexed episodes. Selecting a programme opens its episode list.
  Personal listening/resume entries remain separate from catalogue cards.
- **Audycje** offers station chips as filters and a bounded, swipeable programme
  sample. The complete paginated station and programme routes remain accessible
  independently of those samples. Search queries saved programmes across every station. The full image is fitted to a transparent square; official station logos have their own stable identity. Global catalogue status and retry/stop controls live in Settings → Stan katalogu → Wyświetl, not the browsing screens.
- **Ulubione** and **Historia** use the PRP-7 Room stores and existing
  add/remove/clear/continue behavior. Each tab keeps its own detail stack and
  scroll state; Back pops its local route, or returns from a tab root to Home.
  A reopened lazy list waits for a real catalogue page and restores the first
  visible item's stable key and pixel offset. Home can stay usable while Room
  shelves are still pending without moving a restored catalogue row. Touch,
  wheel, keyboard and accessible scroll take ownership over a delayed restore. Separate 64-entry budgets limit
  retained route/page scroll positions and nonzero catalogue page offsets.
  Artwork and station rails save their horizontal viewports alongside the
  route, independent of whether the vertical list has currently laid them out.
- Search opens from the top bar regardless of station; its rounded input
  uses the Android IME search action. Search, import and settings overlay the
  current tab. Those overlays hide the tabs and their nested routes keep the
  same Back destination. Search's native edit menu is scoped to the focused
  editor and closes on IME Search or when leaving the route. With the
  keyboard present, the mini-player stays
  above it. Its body alone opens the full player; a separate circular control
  pauses, plays or retries. Closing the full player returns to the same route
  and does not stop, seek or restart the session.
- One lower shell owns the maximum of the system navigation and keyboard
  insets for both tabs and player. Content receives the measured shell height
  rather than separately adding an inset. The detail player is independently
  scrollable. Buttons, tiles and tabs retain accessible labels, 48 dp or
  larger useful targets, and layouts that permit wrapped/scalable text.
- Settings stores the visual mode on this device, with default charcoal/dark,
  a dedicated light palette, and a third option to follow the system. It
  sets matching system-bar icon contrast. Android 8/9 use a matching opaque
  navbar scrim; Android 10+ keeps the platform contrast handling. No dynamic
  palette or remote config.

## Data, art and audio

Artwork is drawn locally from flat geometric radio waves, gradients and optional
initials from existing real display titles. A deterministic palette makes
programmes and their episodes look related. The compact version swaps the glyph
for nonverbal pattern so it fits. The original PRPlus icon paths are bundled.
A typed, validated programme artwork reference may resolve to an approved publisher
image URL. Visible cards load it asynchronously after the splash; the shared memory
cache and original fallback keep the same layout without blocking catalogue or playback.

Featured and shelf queries are bounded SQLite index and Room reads. Catalogue
schema v4 adds ordered partial indexes for global and parent programme/episode
lists without replacing catalogue rows, FTS data or checkpoints. Room updates
refresh Home's personal shelves without re-reading catalogue status or sorting
the archive again. The programme rail does not derive membership from episode dates or playback; no timestamps or popularity are manufactured. Shelf membership cannot exclude an item from
global indexed search. Missing/stale media, partial catalogue, index freshness,
local errors, manual refresh/retry and explicit one-link import remain visible.
Selecting a card, opening a tab, previewing a link and typing a query never
start an audio transfer. Only explicit Play for an indexed episode uses its
existing validated MP3 locator and playback service. The only time source for
both players is the existing controller's Media3 state. Unknown totals remain
unknown (not fake zero duration); indeterminate motion requires real buffering.
Seeking remains in the full player when available, with the same range policy.

## Evidence

The pinned Android emulator scenario uses synthetic catalogue records, original
generated waveform artwork, and the existing loopback original MP3. The Android
instrumentation artifact retains existing screenshots and the named redesign
screenshots for home with an active selection, catalogue, its restored swiped viewport, initial search,
search results, programme, favourites, history, full player, partial catalogue,
and light Home. Real text-entry, long-press and dismissal checks prevent
the platform edit toolbar from leaking into the results or later captures.
The Android test observes the same native floating action-mode identity from
start to finish, actual search focus and keyboard state, and a fresh
accessibility window tree. An assertion failure includes this evidence and a
point-of-failure synthetic screenshot, separate from the 16 required images.
The device tests cover actual screen swipes, system Back,
tap targets and navigation/IME bounds, including the pinned emulator's navigation
modes and larger font. Check artifact provenance for the exact tested SHA,
device log for API and resolution, and the individual JUnit outcome; these
screenshots do not prove physical-device ergonomics.

## PRP-14 cover geometry

Regular programme and episode covers share an inset-adjusted viewport token:
`(viewport * .43).coerceIn(118.dp, 180.dp) - 16.dp` (the original carousel tile
minus its two 8 dp padding edges). An exceptional narrow-window cap leaves room
for list padding. The programme header, episode rows/details, regular personal
and featured cards, shelves and full player use that same frame. Narrow/large-font
rows stack rather than squeezing the cover and title. Episode detail and full
player covers are horizontally centred. Published images retain Fit and the
original fallback/source policy; station marks and the 43 dp mini-player remain
compact. The published-artwork UI test measures actual reference/row/detail/player
bounds and captures screenshots; a narrow large-font layout test checks stacking.
