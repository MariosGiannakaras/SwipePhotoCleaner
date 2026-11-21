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
| Design and handoff | Approved product and workflow decisions in `PLAN.md`, contributor rules in `AGENTS.md`. |
| Scaffold | Android Gradle/Compose module (`b51ccd9`). |
| Persistence | Room database, read-only MediaStore catalog and source/collision/cursor tests (`e3f021c`). |
| State | Persistent queue, Keep mode, Undo and per-mode progress (`0310ee3`). |
| UI | Six Compose screens, swipe deck and review (`a0cb534`). |
| Media execution | Android consent, MediaStore moves/trash, verification and crash recovery (`9cf6dda`). |
| Safety fixes | Nullable verification and rejected swipes (`8ad03d8`). |
| UX/build workflow | Previews, EXIF handling and manual-only Build APK workflow (`71e90e8`). |
| Paths and permission recovery | KSP and in-flight protection (`6bb2f54`). |
| Portable tests | Kotlin core smoke harness (`01c8256`), previous 20-assertion check (`ddfdb0c`). |
| Capture-time preservation | Strict EXIF wall-clock parsing and finite collision test (`f5e125a`, `6aa2e0f`). |
| Serialized operations | Mutex and per-item Review errors (`ec70012`). |
| Fail-closed recovery | In-flight move cannot retry until original volume/path/name/hash verified; Undo cannot discard it (`7054f14`). Code inspection only for Android layer. |
| Lifecycle and cursor | Correct `LocalLifecycleOwner` module/import, wait for persisted sort anchor, reset selection after destination change (`684669a`). |
| Existing folder paths | Preserve `Download/` and other complete single-component paths; portable test passed 22 assertions (`1d46fec`). |
| Pair/Review safeguards | Case-insensitive distinct folder destinations, exclude unverified in-flight items from batch selection; **24 portable assertions passed** on exact GitHub blobs `6642540` and `0607a04` (`5e988cd`). |
| Selection and source checks | Preserve failed/cancelled selections, drop completed ones; reject externally renamed files before a confirmed move (`26ca39d`). Android execution pending. |
