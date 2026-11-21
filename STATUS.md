# Project status

## Resume here

- **Phase:** 1 of 3, implementation and local validation.
- **Branch:** `main`; no open PR.
- **Completed:** Kotlin/Compose/Room foundation, all six interactive screens, persisted sorting/Undo, Android-consented MediaStore move/trash with SHA-256 verification and crash-state reconciliation. Readable Review failure details added; media execution and reconciliation serialized. Manual Build APK workflow exists but has not run.
- **In progress:** Android compilation, emulator testing, visual QA and release/signing. Added case-insensitive distinct-destination enforcement and prevented selection of unverified in-flight photos for batch actions.
- **Next action:** Compile and test in an Android-capable environment; fix all diagnostics. With synthetic images, test move/trash cancellation, partial batch, collision, restart and limited permission, then manual screenshot review.
- **Remaining:** Android build/test evidence, screen captures, final stable signing/upgrade and installable APK.
- **Validation:** Exact GitHub core and smoke-test blobs were compiled and tested locally using plain Kotlin/JVM, **20 assertions passed**; Android SDK/Gradle/emulator unavailable, so no Android build or runtime tests have run. This checkpoint adds code-inspected safety/error UX, not Android runtime evidence.
- **Blockers:** Android SDK and Gradle unavailable locally, no wrapper jar; production signing identity not configured.

## Checkpoint log

| Checkpoint | Change and evidence |
| --- | --- |
| Design and handoff | PLAN.md, AGENTS.md. |
| Scaffold | Android project `b51ccd9`. |
| Data | Room, MediaStore catalog and rules `e3f021c`. |
| State | Queue, Keep, Undo and progress `0310ee3`. |
| Six screens | Compose navigation/swipe/review `a0cb534`. |
| Media | Consent, safe move/trash and recovery `9cf6dda`. |
| Safety | Verification and cancelled gesture handling `8ad03d8`. |
| UX/build | Folder previews, EXIF, manual APK workflow `71e90e8`. |
| Path/permission | KSP, in-flight protection and access recovery `6bb2f54`. |
| Tests | Tracked SDK-free smoke harness `01c8256`, verified 20 assertions (recorded `ddfdb0c`). |
| EXIF correction | Strict original wall-clock preservation `f5e125a`, corrected test predicate `6aa2e0f`. |
| Serialized operations and error UX | Mutex prevents overlap between recovery and user-approved media actions; Review displays per-item reasons. |
| Fail-closed recovery | Interrupted moves require identical original volume, path, name and SHA-256 before becoming retryable. An unverified move is not re-executed; Undo cannot erase an in-flight record. Code inspection only; Android runtime still pending. |

| Lifecycle/cursor hardening | Added explicit lifecycle-runtime-compose dependency and canonical LocalLifecycleOwner import; held sort interactions until Room cursor loads; reset Review selection after destination changes. Static inspection only, Android build not executed. |

| MediaStore root paths | Corrected normalization to preserve existing top-level folders such as `Download/` and `Screenshots/`, rather than silently rewriting them under `Pictures/`. Added JUnit and portable smoke cases (new tests passed in the portable SDK-free harness (22 assertions, GitHub blob SHA-verified)). |

| Pair/Review safety | Pair destinations must differ case-insensitively; in-flight unverified photo rows remain visible for inspection but cannot enter batch selection. Two corresponding JVM/JUnit cases added. Updated smoke test has 24 assertions, not yet executed. |
