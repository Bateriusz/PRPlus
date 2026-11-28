# PRPlus contributor and agent instructions

## Mission and scope

Build a native Android Studio project for archived Polish Radio broadcasts. Follow the scope in docs/REQUIREMENTS.md and the dependency order in docs/ROADMAP.md. Do not add live radio, music recognition, integration with Rolls & Rocks, user accounts, persistent audio downloads or a custom backend without an approved scope change. Research facts must be verified, not invented. Rocka klasyka według Wiernika (wg Wiernika) and Strefa Dread are mandatory reference programmes for discovering the archive; never hardcode them as the catalog limit. The product must index all programmes and episodes discoverable through the authorized identified logical archive and support global search across it. Document coverage gaps or blockers; do not silently substitute a curated subset or claim a partial index is complete.

## Workflow

1. Read the relevant GitHub issue, this file and applicable docs. Verify the current main branch and open PRs; do not duplicate work. Respect dependencies and record blockers.
2. Use a dedicated branch and PR for each implementation issue. Reference the issue (Closes #N when all acceptance criteria are met). Keep changes narrowly scoped, avoid unrelated refactors, and do not overwrite concurrent work.
3. Include meaningful unit/instrumented regression tests for changed behaviour. Use the Gradle wrapper and documented local/CI commands. Do not claim tests ran unless you have actual execution evidence. Explicitly report tests not run and why.
4. In the PR body describe scope, architecture decisions, acceptance criteria coverage, actual test commands/results, CI links/artifacts, screenshots for UI changes and remaining risks. Update docs alongside behavior changes.
5. Review using P1 (blocking correctness, security, data loss, regressions or unmet essential acceptance criteria) and P2 (material non-blocking defect or maintainability/test concern). Findings must identify file/line where applicable, concrete failure scenario, impact and proposed fix. Do not report style preferences as defects.
6. Address or explicitly disposition review findings, verify the latest head and required CI checks, and obtain owner approval before merging unless the owner explicitly delegates merge. Never bypass a failed required check; don't weaken tests merely to obtain green CI.

## Implementation standards

- Kotlin, Compose, Material 3 and Gradle Kotlin DSL by default. Keep dependencies pinned, wrapper integrity verified and versions compatible. Keep abstractions proportionate; avoid premature modularization.
- Polish user-facing strings in Android resources; English code identifiers, technical docs, issue/PR bodies by default. Design for accessibility and system themes.
- Keep source metadata, network, UI state, playback and personal persistence logically separate. Use stable IDs and explicit error states; account for cancellation and Android lifecycle.
- Use only authorized data sources; no access-control bypass, private credentials, rehosting, bulk audio retrieval or copyrighted broadcast fixtures. Use restrained research requests. Document provenance and uncertainty.
- Never commit secrets, signing material, local.properties, private user data or generated build outputs. Redact sensitive URLs and headers from logs.
- Do not use the official Polish Radio branding or claim affiliation. Preserve existing Apache 2.0 license; do not assume third-party content is licensed by it.

## CI and diagnostic requirements

GitHub Actions is the primary automated validation environment after PRP-3. Deterministic tests must work without the production radio service or private credentials. Separate live upstream checks from required PR gates. Preserve exit codes. On test failure provide test identity, stack trace, JUnit XML/HTML, Gradle output, logcat and device/API details; screenshots where possible. Publish APK/report artifacts. See docs/TESTING.md.

If tools cannot create workflows or configure branch protection, report the exact blocker and minimal owner action; do not bypass permissions. Prior to CI activation record the available local evidence and explicitly state validation gaps.

## Completion

A task is done only when the agreed criteria are met, required tests pass, evidence is recorded, documentation is current and the reviewed PR is merged. Research tasks can conclude with a documented no-go or blocker; downstream tasks must not ignore that decision.
