# Testing and CI plan

Status: the Android scaffold includes JVM and device smoke tests. See [Android setup](ANDROID_SETUP.md) for local commands. The CI workflow and diagnostics below are still proposed for PRP-3.

## Required PR checks

Use GitHub Actions Linux runners (ubuntu-24.04 candidate, verify actual supported environment) with the pinned JDK, Android SDK, Gradle Wrapper and dependency versions. The IDE is not needed. Prefer KVM-backed emulator or Gradle Managed Devices, chosen based on demonstrated compatibility. Pin actions to reviewed immutable SHAs, set minimal token permissions, concurrency cancellation and finite timeouts.

| Job | Proposed commands / work | Required evidence |
| --- | --- | --- |
| android-build | ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug | APK, unit reports, lint results, build log |
| android-instrumentation | ./gradlew :app:connectedDebugAndroidTest (or documented managed-device equivalent) | Instrumentation report, emulator/API/ABI, logcat and failure screenshots where available |

Run on pull_request, push to main and manual dispatch. For Gradle Managed Devices, document the exact replacement task. Use explicit emulator readiness, test exit status and cleanup; don't suppress failures. Never execute untrusted PR code using pull_request_target. Avoid secrets in fork PR jobs. Configure required check names in branch protection when verified; if the API lacks permission, provide exact owner instructions. No claim that protection is active until verified.

## Test strategy

- Unit: metadata mapping, nullable fields, identity/deduplication, pagination termination, global search with Polish case/diacritics and title variants, index coverage/status, sorting/filtering, retry/error classification, time zone and resume behavior.
- Integration: local HTTP/MockWebServer with synthetic catalog and original/synthetic short audio fixtures; range/non-range requests, redirects, failures, disconnects, malformed payloads, interrupted/resumed full archive enumeration, incremental refresh/removals, offline index queries and cache behavior.
- Instrumented: real app launch, Compose navigation/search/error flows (global search before selecting a station, both reference programmes plus unrelated synthetic programmes beyond the first page, incomplete index state), real player decoding and seek/state transitions, background/service/notification behaviors where testable, local persistence across restart.
- Physical: actual audible output, Bluetooth, interruptions, screen lock, battery and long-session behavior, ergonomics and supported devices. Document device/Android version and observed results. Emulator alone cannot establish these.
- Live-source probes: separate optional PRP-9 workflow; limited authorized sample including both references, classify upstream outages/drift and catalogue coverage signals; never required for PR build/test gates.
- MVP acceptance: verify both Rocka klasyka według Wiernika and Strefa Dread through the real authorized index and playback path, along with unrelated programmes. Compare index coverage to PRP-1/PRP-4 enumeration evidence and disclose gaps. Use synthetic metadata/audio fixtures for deterministic CI, not copied broadcasts.

Do not require production endpoints, private credentials or copyrighted audio for deterministic tests.

## Failure diagnostics and review

Upload APK and reports whenever available, including failed jobs. Record exact commit/run, test class/method, assertion/stack trace, Gradle log, JUnit XML/HTML, lint report, logcat, emulator configuration and screenshot at failure when possible. Distinguish provisioning/emulator failures, test failures and upstream incidents. Avoid sensitive headers, signed URLs and user data; use bounded artifact retention.

PRP-3 must show actual successful emulator execution and a controlled failing test demonstrating artifacts and gate failure; revert the intentional failure and show green. Document commands, setup and artifact links. Reviewers must see actual evidence, not merely a workflow YAML file. Local limitations must be disclosed.
