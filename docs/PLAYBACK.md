# Archived MP3 playback (PRP-6)

Both screens use the [original PRPlus artwork and shell](UI_DESIGN.md). The mini-player shows authoritative elapsed/total time, has separate Open and Play/Pause controls and stays above the combined system navigation/IME boundary. It has no seek action; the full player owns supported seeks.

From an indexed episode, tap **Odtwórz**. This includes episodes added through a
public programme or episode link even if the programme is absent from station
directories. Browsing, search, link preview, import and a cold launch do not
request audio. Episodes with no typed playable reference keep a clear “Brak
publicznego linku MP3” label and have no play action. Playing opens the player;
its mini-player stays attached to the catalogue when you go back. Pause, retry,
end playback, and seek when the source offers it. Unknown duration and no
seeking are shown as separate conditions. Select an episode again after restart
to apply its [saved listening position](PERSONAL_LIBRARY.md) if the source
actually permits seeking. The app never automatically plays after a restart.

## Implementation boundaries

- The service, not the activity, owns Media3 1.11.1 ExoPlayer, its
  `MediaSession` and its foreground notification. The activity connects only
  while started and releases its controller on stop. The notification,
  Android's lock-screen media controls and standard Bluetooth commands control
  the current selection through Android's active media session. The service
  itself is private, and platform controls cannot introduce new media. Audio focus and
  noisy-output events use ExoPlayer's built-in handling. Android 15+ focus
  requires a visible app or valid foreground service. Session foreground
  teardown has a short 30-second pause grace; Android/Media3 handles active
  background playback, standard platform transport actions and task removal.
  **Zakończ odtwarzanie** and standard platform Stop both clear the selection
  and stop the started service, which releases resources once the activity
  unbinds. Pause still keeps the current selection.
- The app's private session command carries only a stable indexed episode key.
  The service reloads that episode from local SQLite and resolves its typed
  locator via `PublicRadioArchive.resolveMp3`. A raw URI supplied to the app,
  a share or a remote controller is not accepted as a stream selection.
- One request accepts only the known direct HTTPS MP3 origin, exact host and
  port, canonical pathname, no query, no credentials or fragment. At most two
  checked same-origin redirects with a proven empty body are followed. A
  nonempty or unknown-length redirect body is rejected without reading it.
  HTTP and every different host are blocked before connect. No service credentials, cookies, application
  disk cache, playback file persistence, server relay, TLS bypass or mirrors.
  Player buffers exist transiently in memory. No audio asset is bundled with
  the app or used from a broadcaster in CI.
- The first request opens with a zero-offset Range. Seeking requires actual
  valid 206 support, not merely an `Accept-Ranges` advertisement, plus an
  actual seekable MP3 timeline. A nonzero response that ignores the range,
  starts at the wrong byte, fails to cover the requested span, or has an
  unprovable body length is cancelled before any response draining. A
  zero-offset request must meet the same range checks if it returns 206. Any
  resumed byte-range load must match the resolved URL and representation
  size. The first usable ASCII strong ETag, if supplied on that or a later
  matching 206, also becomes mandatory and is sent as If-Range. Without a
  usable tag, URL and size are the fallback, not proof of byte equality.
  Rejected seeks read no body. Explicit retry offers
  a fresh sequential GET from the beginning for that stream.
- PRP-14: transient open/read failures and selected HTTP 408/429/500/502/503/504
  responses are recovered by one bounded DataSource policy, not by implicit
  OkHttp or Media3 loader retries. A broken response is closed; when bytes have
  already been delivered, a validated Range request resumes the exact remaining
  span on the same representation and extractor. The original buffered audio
  remains available. A sequential/non-range failure after delivered bytes cannot
  safely resume; it exposes explicit restart rather than silently repeating audio.
  Permanent HTTP, TLS/permission, origin, range and media errors are terminal.
- Four reconnect attempts per failure window, 0.5/1/2/4 s backoff plus up to
  250 ms jitter, and a 60 s admission window (in-flight connect/read retain their
  8/12 s timeouts). Respect Retry-After delta-seconds or HTTP-date; a hint beyond
  the remaining window ends automatic recovery. The window resets after at least
  64 KiB of successful delivery and five seconds since the last failure, never
  on a single open or byte. Paused/focus-suppressed playback suspends new reconnects;
  Media3 cancels the load on seek/stop/replacement/release. Recovery never sends
  play/prepare commands and does not create a new listening lease.
- The service uses Media3 occupancy-driven buffering with 60–120 s thresholds,
  1.5 s initial and 3.5 s rebuffer startup thresholds and an 8 MiB target allocator
  budget (not a hard total process RSS cap). A short outage can be masked by buffered
  samples; otherwise the existing buffering UI is nonterminal until retry exhaustion.
  Sanitized `PRPlusPlayback` logcat events distinguish stages, status/issue,
  attempts, byte counts, recovery progress and position/buffer/error code;
  no raw URLs or response headers are logged. No archive import is needed for retry.

## Verification

The required hosted emulator tests use a short synthetic tone over local TLS,
not an internet recording. The in-process debug fixture uses an isolated
SQLite file, a scoped test trust root and a socket factory that only opens
IPv4 loopback; the release variant has no fixture hook. All request paths
still exercise the production origin/range/redirect policy, actual MP3
extractor, decoder and audio timeline. Tests verify audio output advances,
then pauses and seeks, that invalid nonzero responses don't consume the
prefix, sequential playback cannot seek, blocked redirects do not escape,
and permanent typed errors can be explicitly retried. PRP-14 adds controlled
mid-body disconnects, validated increasing resume offsets, Retry-After, retry
exhaustion/manual recovery, non-range refusal, and cancellation on pause/stop.
The service/UI test verifies
the normal episode Play entry, media metadata, notification, HOME, and
platform pause while screen-off/resume on the supported emulator. Independent
in-app End and standard platform Stop scenarios verify actual service
destruction after HOME, before test cleanup. The mini-player test compares the
controls' touchable bounds to the device navigation insets and uses screen-level
touches to pause, resume and open; semantics-only clicks would not catch a
system navigation overlay. The CI
diagnostics carry the synthetic player and mini-player screenshots.

Original fixture reproducibility (FFmpeg with libmp3lame; local test assets
only, never bundled in the app):

```bash
ffmpeg -nostdin -loglevel error -f lavfi \
  -i 'sine=frequency=440:sample_rate=24000:duration=14' \
  -ac 1 -ar 24000 -b:a 24k -codec:a libmp3lame -map_metadata -1 \
  -write_xing 0 -id3v2_version 0 -f mp3 app/src/androidTest/assets/archive-tone.mp3
```

The checked-in original waveform is 42,192 bytes, SHA-256
`2178b299a5a7d227e507adf898e5ce5bba7ead2598f03b04db5af90207eb4e2d`.
Encoder versions may change bytes; keep the deterministic checked-in fixture.

Before release on representative physical Android devices, explicitly test
sound through speakers/headphones, Bluetooth media buttons and disconnection,
a phone call/navigation interruption, lock screen/notification seek, task
dismissal and network change. Record the actual phone, OS and result. An
emulator run, short public byte-range probe or catalogue listing cannot prove
physical audio or that every archived recording is playable. If a separate
live check is agreed, use one explicitly selected indexed reference episode;
report the date and verified behavior without saving or redistributing audio.

API references: [Media3 versions](https://developer.android.com/jetpack/androidx/releases/media3),
[background playback](https://developer.android.com/media/media3/session/background-playback),
[audio focus](https://developer.android.com/media/optimize/audio-focus),
[HTTP Range semantics](https://www.rfc-editor.org/rfc/rfc9110.html#name-range-requests).

PRP-14 owner acceptance: on the exact candidate APK, listen to authorized
archived audio for at least two hours, with foreground and background playback,
and record the environment, duration and sanitized recovery outcomes. The periodic
10–15 minute owner-reported disconnect trigger is not yet confirmed; CI uses
controlled synthetic faults, not real publisher audio or a claim of live acceptance.
