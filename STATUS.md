# Project status

## Resume here

- **Phase:** 1 of 3, implementation and local validation.
- **Branch:** `main`; no open PR.
- **Completed:** Kotlin/Compose/Room foundation, all six interactive screens, persisted sorting/Undo, Android-consented MediaStore move/trash with SHA-256 verification and crash-state reconciliation. Readable Review failure details added; media execution and reconciliation serialized. Manual Build APK workflow exists but has not run.
- **In progress:** Android compilation, emulator testing, visual QA and release/signing. Added case-insensitive distinct-destination enforcement and prevented selection of unverified in-flight photos for batch actions.
- **Next action:** Execute the *manually dispatched* Build APK workflow on an Android-capable runner when an action-dispatch-capable connection is available, inspect compiler/test logs and fix diagnostics. Then use synthetic photos in an emulator to test consent, cancellation, collision, partial batch, restart and permissions before screenshots.
- **Remaining:** Android compile/unit/instrumentation evidence, screen captures, stable signing/upgrade verification and installable APK.
- **Validation:** Executed Kotlin/JVM compiler against exact remote Git blobs `6642540` (FolderRules.kt) and `0607a04` (CoreSmoke.kt), verified via `git hash-object`: **PASS, 24 assertions**. The Android SDK/Gradle/emulator are unavailable here, so no Android build or device test was executed. Source edits outside these pure Kotlin files are statically reviewed only.
- **Blockers:** No Android SDK or Gradle locally, and current connected GitHub actions support repository code writes but **not workflow_dispatch**. Do not enable automatic CI to work around this. No Gradle wrapper jar or production signing identity.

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

| Selection and source review | Android move now refuses a queued image whose filename changed externally. Review dynamically drops completed items from selection while retaining failed/cancelled selections. Code inspection only. |
