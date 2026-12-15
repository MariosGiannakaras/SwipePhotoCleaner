# Project status

## Progress snapshot — mandatory report for every repository chat

**ACTIVE — 2026-12-15 D24 checkpoint 143 — next combined candidate/upgrade preflight; 4/12, Phase 1/4.** Actual release API and tag verified: published v0.1.20/code21, source f9fb24f275ca43ff5b94114c5857db65ab0fdf82, APK SHA-256 84431eaf63ffb74aa2e11fe558eac7df388d60dccd7455f7b3e887dc8341323a. Prepared next source candidate 0.1.21/code22 and updated exact previous-release checksum, version, signed upgrade instrumentation (18→18 Room schema currently), release and viewport chain pins and mock expectations across 14 files. Legacy staging additionally requires empty repair_journal on the disposable baseline. Executed 48 static exact-source consistency assertions in connector runtime; Android/host suites NOT_RUN (no local Gradle/adb or Git DNS). Both physical capability acceptance directives remain PENDING; no permission or media mutation change, no CI/packaging/signing/publication. Cross-remount identity proof still absent; retain strict fence. Samsung official Remote Test Lab supports remote physical devices and RDB, but no authenticated lab/session or adb access in this environment. No duplicate emulator run. Next: obtain actual controlled Samsung fixture evidence and resolve remaining capability acceptance; M05 first unfinished counted milestone. No user action required for completed source preparation.

**ACTIVE — 2026-12-15 D24 checkpoint 142 — combined release gate strengthened; 4/12, Phase 1/4.** Both physical features now require distinct exact VERIFIED acceptance directives in the existing fail-closed packaging guard; both remain PENDING. Six local audit-gate tests PASS including nine explicit combined-capability rejection cases. D24-141 read-only SEF characterization 6/6 PASS remains available for real fixture assessment. No production code/permission changes, new CI or APK; no user action required for completed preparation. External Samsung Date/Burst and positive remount evidence still needed before activation/combined CI. M05 first unfinished counted milestone.

**ACTIVE — 2026-12-15 D24 checkpoint 141 — external Gallery evidence preparation; 4/12, Phase 1/4.** Reconciled exact prior Date/Burst native proof (#23/#24/#26/#27/#28) without duplicate runs. Real MediaStore stale-date correction and selected rename passed on opt-in emulator, same-boot read-only recovery passed; reboot/remount positive recovery and Samsung Gallery display remain unproved. New read-only Samsung SEF diagnostic (`tools/inspect-samsung-sef.py`) recognizes the bounded terminal SEFH/SEFT JPEG layout and known burst/UTC/motion markers, records original SHA-256 without outputting payloads or filenames, refuses malformed/unsupported observations. Actual local `python3 test-inspect-samsung-sef.py`: 6/6 PASS; exact tested Git blobs verified. A synthetic rename leaves byte hash and burst tag unchanged; this is a marker-preservation demonstration, not proof of actual Samsung grouping. No production code/permission changes, new CI or APK. Next: verify both external Gallery outcomes on authorized real Samsung disposable fixtures, and preserve strict remount recovery fence; no blind retry or bypass. Current environment has no adb, Gradle, device or Git DNS access. No user action required for completed preparation; real-device proof remains a release dependency.

**ACTIVE — 2026-12-15 D24 checkpoint 140 — combined release hold restored; 4/12, Phase 1/4 (implementation/pre-CI).** v0.1.20 was published prematurely under an incorrect interpretation of the user instruction. Both physical Date Repair and external Gallery Burst Ungroup are required in one release. Prior supported-scope execution evidence remains historical; M05–M12 reopened for the combined scope. No further APK until both capabilities and all technical gates pass. Existing production fences remain. Next: resume both D24 capability acceptance paths using existing source and probe evidence, not an unrelated audit. No new CI, product source change or APK. No user action required at this checkpoint.

### Historical published release (not combined acceptance)

**HISTORICAL — 2026-12-15 D24 checkpoint 138 — v0.1.20 released; 12/12, Phase 4/4 COMPLETE.** [Build APK run 49494731525](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/49494731525), exact `f9fb24f275ca43ff5b94114c5857db65ab0fdf82`, job 152369778516 SUCCESS. Actual logs: audit gate, Compose 2.4.21 resolution, merged/binary manifests, compile/lint, 218/218 JVM exact inventory with zero failures/errors/skips/missing/unexpected/duplicates, pinned single signer, Android 17 API37.2 signed upgrade 20→21 preserving saved pair, queued photo and synthetic bytes (two 1/1 instrumentation invocations), checksum and publication PASS. Independently verified exact tag SHA and two release assets, published 08:25:37 UTC. [APK](https://github.com/MariosGiannakaras/SwipePhotoCleaner/releases/download/v0.1.20/SwipePhotoCleaner-0.1.20.apk) 124065236 bytes, SHA-256 `84431eaf63ffb74aa2e11fe558eac7df388d60dccd7455f7b3e887dc8341323a`; [checksum](https://github.com/MariosGiannakaras/SwipePhotoCleaner/releases/download/v0.1.20/SHA256SUMS.txt) 95 bytes, digest matches locally reconstructed checksum line. Prior plugin failure's specific cause remains unknown; no dependency change. No local APK binary download or Samsung hardware test claimed. Physical Date Repair/Burst Ungroup remain production-gated. Historical milestones completed for the narrower published build only.

**Current release:** v0.1.20 is the actual signed published baseline (versionCode 21), not the accepted combined release. Do not delete, overwrite or redispatch it. The next release is held until both physical features meet PLAN.md acceptance and fresh full validation passes.

## Remaining feature acceptance and limitations

- [Issue #1 — Date Repair](https://github.com/MariosGiannakaras/SwipePhotoCleaner/issues/1): date-scoped scan and simulated preview are available; physical correction remains production-gated. Actual positive stale-index correction and external Samsung Gallery chronology, with required original-file integrity and recovery proof, remain unverified. Keep the issue open.
- Physical Burst Ungroup: existing local grouping/selection stays supported, but external Gallery ungroup remains unavailable in production. Positive physical/remount recovery and real Samsung Gallery presentation of selected and retained frames remain unverified. See PLAN.md D24 acceptance; do not activate unverified writes.
- V237-01: bounded LOW OS-controlled transient native gesture-handle contrast residual, not contrast PASS. Real Samsung/TalkBack, older API runtime, removable storage and worst-case provider/decoder/large-gallery behavior remain bounded validation limitations. See AUDIT.md D24-136.

The two physical-feature items block the next release. Earlier evidence of isolated diagnostic operations is not production acceptance.

### Fixed milestones and evidence (12 total)

Count only milestones whose **exact evidence criterion** is satisfied. M01–M04 certify source/document presence only, not compilation or end-to-end behavior. Phase 1 is not complete until M05 and M06 pass.

| ID | Phase | Required evidence | Done |
| --- | --- | --- | --- |
| M01 | 1/4 | Approved product and repository workflow instructions | [x] |
| M02 | 1/4 | Android/Compose module and entry point committed | [x] |
| M03 | 1/4 | Six screens, Room organizer state and sort/Undo implementation committed | [x] |
| M04 | 1/4 | Android-consented MediaStore move/trash and recovery implementation committed | [x] |
| M05 | 1/4 | Android compilation, relevant unit tests and lint run successfully | [ ] |
| M06 | 1/4 | Critical Android emulator/media user flows validated using synthetic images | [ ] |
| M07 | 2/4 | All six screens and required UI states captured and visually reviewed | [ ] |
| M08 | 2/4 | Visual findings fixed, relevant states recaptured and reverified | [ ] |
| M09 | 3/4 | Independent whole-app adversarial audit and chained use-case matrix recorded with evidence | [ ] |
| M10 | 3/4 | Findings fixed and regressions reverified; audit PASS for audited source revision | [ ] |
| M11 | 4/4 | Post-audit APK built with stable signing, install/launch and upgrade verified | [ ] |
| M12 | 4/4 | Verified installable APK delivered with version, source commit and evidence | [ ] |

Update this table and snapshot **in the same commit** as any milestone status change. Change denominator only for a clearly documented scope change. Report X/Y, percent if useful, current phase, actual evidence, next unfinished checkpoint, blockers and explicit user-action status at each chat close and major checkpoint.

## Resume here

D24-143: source candidate 0.1.21/code22 pinned against actual published 0.1.20/code21. Both external Gallery outcomes and positive remount evidence remain needed; use controlled Samsung fixtures and existing SEF/native probes. No activation without evidence, no intermediate release or ci-release advance. M05 first unfinished counted validation milestone.

## Recent checkpoints

- D24-143 — candidate/actual baseline and upgrade/viewport test chain updated; 48 static consistency assertions, runtime not executed. External-device evidence remains blocked.
- D24-142 — mechanical combined-capability release guard and exact local regression tests; both acceptance directives pending.
- D24-141 — read-only Samsung trailer fixture diagnostic, six exact local tests passed; native proof reconciled; external and remount evidence pending.
- D24-140 — corrected release policy after user clarification; reopened M05–M12 for combined scope; previous supported-scope completion is historical. No release deletion or source changes.
- D24-139 — repository cleanup: verified all eight non-main refs have zero unique commits, no open PRs, no Actions artifacts and no generated build/APK/key/cache files in the complete 298-blob tracked tree. Five dedicated CI refs are intentionally retained. Three fully merged historical branches (`audit-verification`, `swipe-d18-refinement`, `video-ui-audit-2026-12-01`) are safe candidates for removal; GitHub connector cannot delete branch refs and direct git access failed DNS, so they remain. Updated stale README, compacted active handoff/audit and retired stale generated inventory into a reproducible pointer. Full original files remain at the pinned archive below. No source, workflow, tests, release assets or signing changes. No CI required. Verified checksum-manifest digest locally with printf | sha256sum (95 bytes, digest bf873f7af68f3dc44a9e3258174730cd354af18b6a8e7828abba196ceb1dee82).
- D24-138 — verified signed release published and delivered, all four gates complete.
- D24-137 — release dependency resolution initially failed; scoped diagnostics, no dependency change; subsequent actual release run succeeded. Exact root cause unknown.
- D24-125–136 — integrated #258 success, actual 278 visual proxies reviewed and fresh independent production audit; see AUDIT.md for current evidence.

## Historical evidence (immutable Git snapshot)

The full pre-cleanup [STATUS.md](https://github.com/MariosGiannakaras/SwipePhotoCleaner/blob/67b11a9d3350c1cdb18887de894cd46fb8767f34/STATUS.md), [AUDIT.md](https://github.com/MariosGiannakaras/SwipePhotoCleaner/blob/67b11a9d3350c1cdb18887de894cd46fb8767f34/AUDIT.md) and [generated code inventory](https://github.com/MariosGiannakaras/SwipePhotoCleaner/blob/67b11a9d3350c1cdb18887de894cd46fb8767f34/docs/CODE_CONNECTIONS.md) are preserved verbatim in commit `67b11a9d3350c1cdb18887de894cd46fb8767f34`. Older ACTIVE labels, failed runs, and superseded resume instructions in that snapshot are historical, not current work. Use the current handoff first; follow the immutable archive for detailed earlier test/probe evidence and decisions. PLAN.md retains approved product history.
