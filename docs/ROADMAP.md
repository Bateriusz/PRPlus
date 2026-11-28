# Implementation roadmap

GitHub Issues are the source of truth for task details and acceptance criteria. IDs PRP-1 through PRP-11 are stable task names; links point to the actual GitHub issues. Check their live status before selecting work.

| Order | Task | Priority | Dependencies | Outcome |
| --- | --- | --- | --- | --- |
| 1 | [PRP-1 / #1 — Archive infrastructure research](https://github.com/Bateriusz/PRPlus/issues/1) | P0 | None | Both reference programmes, archive boundary, full enumeration feasibility, rights, go/no-go |
| 2 | [PRP-2 / #2 — Android Studio scaffold](https://github.com/Bateriusz/PRPlus/issues/2) | P0 | #1 | Importable native project, pinned tools, smoke tests |
| 3 | [PRP-3 / #3 — GitHub Actions and diagnostics](https://github.com/Bateriusz/PRPlus/issues/3) | P0 | #2 | Real build, unit/lint and emulator checks, artifacts |
| 4 | [PRP-4 / #4 — Archive catalog/data](https://github.com/Bateriusz/PRPlus/issues/4) | P1 | #1, #2, #3 | Authorized source adapter, archive-wide metadata index and global search |
| 5 | [PRP-5 / #5 — Archive browsing/search UI](https://github.com/Bateriusz/PRPlus/issues/5) | P1 | #4 | Accessible Polish screens, navigation and archive-wide search |
| 6 | [PRP-6 / #6 — Audio playback](https://github.com/Bateriusz/PRPlus/issues/6) | P1 | #4, #5 | Streaming, seeking, background, media controls |
| 7 | [PRP-7 / #7 — Favourites/history/resume](https://github.com/Bateriusz/PRPlus/issues/7) | P1 | #5, #6 | Local library and playback persistence |
| 8 | [PRP-10 / #17 — Artwork-led archive UI](https://github.com/Bateriusz/PRPlus/issues/17) | P1 | #5, #6, #7 | Original visual system, persistent player, tabbed archive, search and appearance |
| 9 | [PRP-11 / #19 — Authentic programme artwork](https://github.com/Bateriusz/PRPlus/issues/19) | P1 | #4–#7, #17 | Verified source candidates, optional cache and original fallback; production display requires asset-specific approval |
| 10 | [PRP-8 / #8 — MVP validation and APK release](https://github.com/Bateriusz/PRPlus/issues/8) | P1 | #1–#7, #17, #19 | Both reference programmes searchable/playable, coverage evidence, rights review, authorized APK |
| 11 | [PRP-9 / #9 — Upstream monitoring](https://github.com/Bateriusz/PRPlus/issues/9) | P2 | #1, #3, #4 | Independent restrained source/coverage probes including both references |

## Gates

- **Feasibility:** [PRP-1 research](research/polish-radio-archive.md) initially did not verify a complete catalogue or media path. The [PRP-4 public pilot](ARCHIVE_PUBLIC.md) establishes concrete metadata and sampled HTTP MP3 access for ordinary public pages. There is still no authoritative archive-wide enumeration contract or release clearance; do not imply complete coverage or silently replace it with fixtures.
- **Development foundation:** PRP-2 then PRP-3. CI needs a real Android project to compile; demonstrate a green run and failure diagnostics before feature work. Branch protection must be configured or owner action documented.
- **Feature development:** PRP-4 through PRP-7, then PRP-10 and PRP-11. Keep each feature in a reviewed PR with deterministic tests.
- **Release:** PRP-8. Require successful CI, actual device acceptance, [artwork source/credit review](ARTWORK.md), rights and privacy review and explicit approval for public distribution. PRP-9 is independent from the MVP release gate and required PR checks.

No dates are promised. Update this plan when research changes scope or dependencies. The technical documentation defaults to English; product UI defaults to Polish.
