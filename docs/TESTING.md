# Android tests and CI

The [redesign evidence](UI_DESIGN.md#evidence) adds actual runtime screenshots and tests for theme persistence, physical swipes/taps, multi-tab state, compact and enlarged layouts, IME and system navigation bounds, and synchronized player display.

[Android CI](../.github/workflows/android-ci.yml) runs for pull requests targeting
`main` (including drafts), pushes to `main`, and manual dispatch. A newer run
cancels the obsolete run for the same PR or branch/event. The hosted jobs are
read-only, do not persist the checkout token and do not read repository secrets.
They use `pull_request`, never `pull_request_target`, and require no Android
Studio IDE, broadcaster service, accounts or credentials.

## Required check names

| Job / check | Commands and hardware | Actions artifact |
| --- | --- | --- |
| `android-build` | `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` on standard Linux | `android-build-evidence`: debug APK, unit JUnit XML/HTML, lint report and logs |
| `android-instrumentation` | `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest`, boot pinned KVM Android, then `./gradlew :app:connectedDebugAndroidTest` | `android-instrumentation-evidence`: device details, JUnit XML/HTML, logs and failure capture |

Both jobs use standard GitHub-hosted `ubuntu-24.04` x86_64 runners. The
instrumented job requires `/dev/kvm` and passes `-accel on`; it never silently
falls back to slow software emulation. The job grants the current runner user
access only to that device when needed. The Ubuntu-hosted instrumentation job
also ensures that [Noble's `libpulse0`](https://packages.ubuntu.com/en/noble/libs/libpulse0)
client library is present: the pinned emulator links `libpulse.so.0` even
in headless no-audio mode. It installs only that package and its dependencies
from the runner's signed Ubuntu sources when missing, with a five-minute
step cap, and records the installed OS package version in `emulator-runtime.log`.
No audio server is installed by this step. Boot readiness requires Android's
boot-complete property and a responsive package manager; the test suite then
installs the app/test APKs through the Android Gradle Plugin. Provisioning,
boot, Gradle commands, diagnostic reads and both jobs have time bounds. The 35-minute build and
60-minute instrumentation job caps leave time to collect and upload artifacts
even if a phase reaches its own timeout.

### Pinned versions

| Component | Pin |
| --- | --- |
| JDK | Eclipse Temurin Linux x64 21.0.13.1+2 |
| Gradle / AGP / Kotlin | 8.14.8 / 8.13.2 / 2.3.21 (see [Android setup](ANDROID_SETUP.md)) |
| Android platform / Build Tools / Platform Tools | API 36 revision 2 / 35.0.0 / 37.0.3 |
| Emulator and image | Emulator 37.4.2 build 16982698, Android 36 AOSP default x86_64 revision 2 |
| GitHub actions | Checkout v7.0.1 and upload-artifact v7.0.2, pinned to full commit SHAs in the workflow |

The [toolchain script](../ci/android-toolchain.sh) installs the exact Linux
archives under the job's temporary directory, not over the host's existing SDK.
The SDK archive identities were verified against Google's
[toolchain repository](https://dl.google.com/android/repository/repository2-1.xml)
and [default image repository](https://dl.google.com/android/repository/sys-img/android/sys-img2-1.xml)
before fixing their SHA-256 hashes. The JDK uses
[Temurin's release](https://github.com/adoptium/temurin21-binaries/releases/tag/jdk-21.0.13.1%2B2)
and its published hash. The Gradle wrapper JAR and distribution URL/checksum
are checked before use. Update the pins together with version/compatibility
notes; do not substitute preinstalled or moving "latest" versions. The hosted
OS image itself follows GitHub's Ubuntu 24.04 image updates.

### Local reproduction

For normal Linux and Windows development, follow [Android setup](ANDROID_SETUP.md).
On a Linux x86_64 machine with KVM, `curl`, `unzip`, `tar`, Python 3 and the
usual Android emulator runtime libraries, run the same scripted gate from the
repository root. Use a fresh temporary directory for each gate and make sure
the project SDK terms and KVM permissions are appropriate for your machine:

```bash
export RUNNER_TEMP="$(mktemp -d -t prplus-ci.XXXXXX)"
export GITHUB_ENV="$RUNNER_TEMP/toolchain.env"
mode=instrumentation  # use build for the APK / JVM test / lint gate
bash ci/android-toolchain.sh "$mode"
export JAVA_HOME="$RUNNER_TEMP/prplus-toolchain/jdk"
export ANDROID_HOME="$RUNNER_TEMP/prplus-toolchain/sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
bash ci/android-ci.sh "$mode"
```

The instrumentation helper is intended for an isolated runner with emulator
port 5554 available; do not use it to take over an existing local emulator
or change a shared machine's KVM ownership. On regular developer machines
with their own AVD use the Android setup commands. To test evidence handling
without a device, run `python3 -B -m unittest discover -s ci -p 'test_*.py'`.

## Test strategy

- Unit: metadata mapping, nullable fields, identity/deduplication, pagination termination, global programme-only search with Polish case/diacritics and title variants (SQL scope before limit), full-image fit with transparent padding, official station-logo identity and cache reuse, index coverage/status, sorting/filtering, retry/error classification, time zone and resume behavior.
- Integration: local HTTP/MockWebServer with synthetic catalog and original/synthetic short audio fixtures; range/non-range requests, redirects, failures, disconnects, malformed payloads, interrupted/resumed full archive enumeration, incremental refresh/removals, offline index queries and cache behavior.
- Instrumented: real app launch, startup-directory-index.png captures committed directory progress and startup-home-episode-index.png captures usable Home during episode indexing; a synthetic metadata transport isolates these startup assertions. Compose navigation/search/error flows (global search before selecting a station, both reference programmes plus unrelated synthetic programmes beyond the first page, incomplete index state), real player decoding and seek/state transitions, background/service/notification behaviors where testable, local persistence across restart.
- Physical: actual audible output, Bluetooth, interruptions, screen lock, battery and long-session behavior, ergonomics and supported devices. Document device/Android version and observed results. Emulator alone cannot establish these.
- Live-source probes: separate optional PRP-9 workflow; limited authorized sample including both references, classify upstream outages/drift and catalogue coverage signals; never required for PR build/test gates.
- MVP acceptance: verify both Rocka klasyka według Wiernika and Strefa Dread through the real authorized index and playback path, along with unrelated programmes. Compare index coverage to PRP-1/PRP-4 enumeration evidence and disclose gaps. Use synthetic metadata/audio fixtures for deterministic CI, not copied broadcasts.

See [archived playback and physical checklist](PLAYBACK.md) for the original test-only MP3, loopback TLS fixture, and Play/service validation.

The listening-history device test compares the committed Room row with the
raw player's user-pause position, not the controller's extrapolated UI clock.
It also observes an actual automatic seek to each episode's different durable
offset after both the service and Room have reopened. The debug observation seam
does not control playback; commands still go through the actual app and session.
Playback fixtures await each actual Android service destruction before closing
their private Room store or loopback server. A bound-controller regression
exercises the ordering: requesting a stop and waiting for the UI looper to idle
cannot substitute for the service's final recorder flush and release. Fixture
controllers own and release the Media3 future even if connection acquisition
times out; a replacement fixture cannot overwrite another owner's configuration.

The [programme cover checks](ARTWORK.md#verification) use production-drawn
original vectors, synthetic index rows and the existing local MP3 fixture.
The required captures are saved only after the target on-screen cover has
the expected pixels; no external image or image cache is involved.

Do not require production endpoints, private credentials or copyrighted audio for deterministic tests.


## PRP-15 before/after visual evidence

The `android-instrumentation-evidence` artifact contains paired `ui-screenshots/prp15-before-*.png` and `prp15-after-*.png` for Home, Trójka and Czwórka station catalogues, programme and episode details, the full player, and the return to Home with the same paused audio session and warm artwork. Before and after are screenshots from the same Android API 36 emulator using the same real app entry point and deterministic test fixture, not design mockups or the owner's reference images.

The candidate remains subject to the normal complete emulator suite. For the same-repository `dot/prp15-archive-design` pull request only, a separate bounded phase runs the single comparison fixture on a detached checkout of the exact GitHub event base. The base must be the first parent of the tested PR merge tree. Only the two instrumentation fixture files are copied into the base worktree; production code, dependencies and resources are unchanged. `prp15-provenance.txt` records both checkout identities, candidate and baseline APK SHA-256 values, and the fixture hashes. `prp15-before-gradle.log` and `prp15-before-junit/` identify base execution separately from the candidate gate. Missing or invalid required PNGs fail the evidence phase without hiding the application reports.

The fixture seeds metadata through a private Room database, draws original synthetic covers, uses the actual station identity resolver with substitute badge bitmaps, and plays the already-existing repository fixture through TLS loopback only. On the candidate it asserts two equal square covers and correct station badges, fallback text and accessible programme names, centered same-size hero covers, persistent tabs, unchanged selected episode during tab switches, no audio request before an explicit play action, and one shared source request despite Home, catalogue, detail, and playback navigation. Controlled cache and recovery behavior continue to be exercised by their separate instrumentation tests. Emulator evidence does not replace owner validation on a real device.

## Failure diagnostics and review

On each Actions run, open the job summary, then **Artifacts**. The upload steps
run after failure as well as success if the run was not cancelled; artifact
retention is 14 days. If a prerequisite fails before any reports exist, use
`toolchain.log`, `emulator-runtime.log` (for the device job), and the Actions step log. Action links and exact green/red/final
runs belong in the PR verification section. Do not use an old green run to
approve a changed head.

- `provenance.txt` records the tested checkout SHA and the event head/base.
  For a PR, the checkout is GitHub's test merge, not a claim that the PR head
  itself was checked out.
- `result.txt` records the phase, original command exit, exact failing
  application case where reported, and count of non-skipped application
  cases. Before running, the script saves any previous known JUnit/APK/lint
  outputs separately under the runner's temporary directory, outside the
  upload root. A previous green result or zero new cases cannot make a gate green. A device/install/runner
  failure without an application case is reported separately.
- `junit-xml/` and `junit-html/` contain test names, failure details/stack
  traces and reports when generated. The build artifact also includes the
  debug APK and lint output when generated.
- `device.txt` includes emulator/KVM diagnostics, selected serial, Android
  version/API/ABI and fingerprint. On instrumentation failure use the
  Gradle log, limited fresh-emulator `logcat.txt`, and `failure.png` if
  the device still responds. Retrieval issues stay in the evidence and never
  turn a failure into a pass. An offline emulator cannot supply a screenshot.
- Only named reports, build APK and bounded diagnostic output are staged;
  no credentials, keystores, SDK archives, raw radio media or user data.

For PRP-3, run a clean draft build, introduce one deliberate failing assertion
on that draft branch, check its non-green gate and evidence (specific case,
stack trace, JUnit XML/HTML, Gradle log, device information, logcat and screenshot
when available), then revert the temporary commit and require a fresh green
run. Do not merge the deliberate failure or add a permanent failure switch.

## Owner action: require both checks on main

This repository change does not configure or claim protection in GitHub.
After a real successful run, the repository owner should open **Settings →
Rules → Rulesets**, open/create the active branch ruleset for `main`, and
require status checks `android-build` and `android-instrumentation` (source:
GitHub Actions). An equivalent branch protection rule is fine. Save it and
verify a new PR shows both checks as required. Until that is confirmed,
reviewers must check both job results manually and not merge a red run.
