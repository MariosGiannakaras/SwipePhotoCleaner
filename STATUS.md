# Project status

## Resume here

- **Phase:** 1 of 3, implementation and local validation.
- **Branch:** `main`; no PR.
- **Completed:** Android/Compose and Room implementation with six screens, swipe/Undo, album/exclusion handling, system-consented MediaStore move/trash, per-item verification and in-flight reconciliation. Name collisions now use validated EXIF capture wall-clock time (not device-adjusted) or fresh pre-move modification time. Manual Build APK workflow exists but has not run.
- **In progress:** Android compilation, safe runtime test coverage, visual review and APK signing.
- **Next action:** Execute Android compile/unit tests in an SDK-capable runner, fix diagnostics; test MediaStore on disposable images, then capture/review screens and build final artifact once verified.
- **Remaining:** Android build/test evidence, runtime/visual verification, stable signing identity and upgrade test, release APK.
- **Validation:** Kotlin compiler/JVM smoke test ran on exact GitHub SHA `5f8f852` with 17 passing assertions (including folder roots and case matching). Executed the updated tracked `tools/check-core.sh` against the exact GitHub source blob `a0150d8` and test blob `43c3d82` (both SHA-verified locally): **PASS, 20 core assertions**. Android SDK, Gradle and emulator unavailable locally.
- **Blockers:** Android toolchain not installed here; no Gradle wrapper jar, no signing keys.

## Checkpoint log

| Checkpoint | Change and evidence |
| --- | --- |
| Design/handoff | PLAN.md and AGENTS.md. |
| Scaffold | Android project `b51ccd9`. |
| Persistence | Room/catalog/rules `e3f021c`. |
| State | Queues/Undo/progress `0310ee3`. |
| UI | Six screens and swipes `a0cb534`. |
| Media | Confirmation/move/trash verification `9cf6dda`. |
| Safety | Verification/swipe fix `8ad03d8`. |
| Improvements | Home previews and manual build workflow `71e90e8`. |
| Hardening | Paths/in-flight/KSP `6bb2f54`. |
| Portable tests | Reproducible core smoke harness `01c8256`. |
| EXIF time | Preserve original capture wall clock with strict date parsing and JUnit/smoke tests; Android build still pending. |
