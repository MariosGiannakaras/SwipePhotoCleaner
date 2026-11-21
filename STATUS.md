# Project status

## Progress snapshot — mandatory report for every repository chat

- **Milestones completed: 4/12 (33%).** This is the percentage of explicitly defined milestone gates, **not** an estimate of app quality, remaining effort or production readiness.
- **Active phase: 1/4 — Implementation and functional validation.** **Phase gates completed: 0/4.**
- **What is actually verified:** Android/Compose six-screen app and Room/MediaStore implementation have been **committed as source**. New consent validator passed **16/16 assertions** on exact GitHub blobs `7aae589` and `4f591ec` (Kotlin 1.9.0/JDK 21). The newly added MediaSafety core and smoke harness also compiled and ran locally, **9/9 passing assertions**, with locally computed Git SHA-1 blobs exactly matching remote `a4e72ef` and `e022f56`. This is portable-JVM evidence only, not emulator/Android behavior. Six new Room/Robolectric tests are committed. The GitHub Actions unit-test task succeeded on the containing revision; individual test counts are not recorded in the available logs. Portable Kotlin/JVM core assertions: **27/27 passed** on Kotlin 1.9.0/JDK 21 against GitHub blob-exact source `7e199a7` and smoke test `5319aa5` (verified using `git hash-object`). The initial manual `Screenshots` preflight run [#44931641459](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/44931641459) **failed during SDK bootstrap** before compilation/tests/lint; the logs show `Failed to find package 'tools'` and `sdkmanager` exit 1. Run [#44932027879](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/44932027879) at `af9ed21` passed `:app:compileDebugKotlin`, `:app:testDebugUnitTest` and `:app:lintDebug`, and Gradle reported `BUILD SUCCESSFUL` with 34 executed tasks. The run status was failure solely because the final `upload-artifact@v4` step hit GitHub's artifact storage quota. The optional report upload was removed from the preflight. The latest [run #44933966779](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/44933966779) on source SHA `a54f98a1f9e355b9e7aa9fac2f247c48f77b6ea5` finished **SUCCESS**: `:app:compileDebugKotlin`, `:app:testDebugUnitTest`, and `:app:lintDebug` all succeeded (`BUILD SUCCESSFUL in 1m 35s`). The optional artifact step is absent. Android emulator/runtime, visual review and release signing **have not been verified**. The exact audit-gate script blob `83ca0fc` passed `bash -n` and a synthetic four-case Git repository check: missing report blocked, not-started blocked, valid same-source PASS allowed, and changed app source blocked. This verifies the guard's mechanics only, **not** an actual deep audit.
- **First unfinished milestone:** M05 source-matching compile/unit/lint revalidation after new Undo safety changes; M06 emulator/media scenarios remain unfinished. Previous M05 PASS is recorded at `a54f98a`, not at the newly changed source revision.
- **Blockers/risks:** The actual M06 emulator/device runtime is unavailable locally; JVM/Robolectric synthetic provider checks do not replace Android system-consent scenarios. GitHub Actions artifact storage quota was exhausted in earlier runs; M05 validation deliberately avoids artifact upload. This CI trigger may require verifying that GitHub honors the connected GitHub App's branch push. Final APK packaging stays prohibited until the independent deep audit is complete.
- **User action: None required.** The user authorized the agent to start selective CI rather than ask for manual GitHub dispatch. The agent will intentionally fast-forward `ci-validation` to the current `main` checkpoint, observe the run and diagnose failures. No routine `main` push, PR or schedule triggers CI.
- **Branch:** `main`; no open PR. Preserve intermediate work in verified commits.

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

- **Current task:** M05 source-matching manual compilation, unit/JUnit (including new Room and synthetic provider cases) and lint. After results are inspected, resume M06 emulator/media runtime verification and move to visual review only with evidence. No APK packaging before audit.
- **Subsequent order:** Phase 2 screenshots/visual corrections -> Phase 3 independent deep audit -> Phase 4 verified signed APK and delivery.
- **Mandatory pre-APK audit:** `PLAN.md` defines the required architecture, UI/UX, media safety, privacy, performance, Android compatibility and multi-step causal use-case audit. When Phase 3 begins, create/maintain `AUDIT.md` with traceable evidence, findings, fixes and a recorded source SHA; do not fabricate PASS. `tools/check-audit-gate.sh` checks required PASS evidence and unchanged audited code/build/test inputs on all manual `Build APK` runs. It is a minimum mechanical gate, not a replacement for engineering review.
- **Known unverified behavior:** Android Compose/Room/MediaStore compatibility, real permission dialogs and cancellation, partial/failed operations, loss of access, restart, navigation, Samsung One UI, large galleries, signing and upgrade.

## M06 synthetic-media runtime scenario matrix (not yet executed)

A scenario remains **UNVERIFIED** until the Android runtime/emulator executes it on a recorded source SHA and the outcome, before/after MediaStore fields and relevant logs/screenshots are inspected. The Room/Robolectric JVM tests help with persistence invariants but **do not satisfy M06**.

| Case | Synthetic setup and end-to-end expected outcome | Result |
| --- | --- | --- |
| M06-A | Three distinct synthetic JPEGs queued; restart app; approve exactly two folder moves; remaining third stays pending; byte hashes and capture/modified timestamps checked | UNVERIFIED |
| M06-B | Cancel move consent and trash consent; selected pending rows remain and no media changes occur | UNVERIFIED |
| M06-C | Approve system trash; only approved items are trashed, never permanently deleted; restore/query behavior checked | UNVERIFIED |
| M06-D | Existing destination filename; preserve original occupant, incoming EXIF wall-clock suffix, and numbered follow-on collision; SHA-256 unchanged | UNVERIFIED |
| M06-E | Force stop/process death during an operation; reconcile a verified moved, untouched and unverified item without duplication or silent loss | UNVERIFIED |
| M06-F | Limited/full/denied permissions; revoke during queue/consent/refresh; screen state and pending records remain consistent | UNVERIFIED |
| M06-G | Two folder pairs and Keep/Trash share pending invariants; Undo, changed destination, folder exclusions and resumed cursor remain consistent | UNVERIFIED |
| M06-H | Rename/remove/move the source image externally before approval; reject stale source, preserve existing files and explain unresolved state | UNVERIFIED |
| M06-I | 1, 2000 and over-2000 consent selection limits, partial failures and repeated approvals; no second execution while operation is in flight | UNVERIFIED |

**Execution limitation:** No local Android SDK/emulator is available. The user-requested mandatory audit-before-APK gate also prohibits even temporary APK packaging in the current repository rules, while installing the app for actual emulator testing normally requires an internally built debug APK. Do not bypass the audit gate or falsely mark M06 as tested. Resolve this test-only packaging restriction explicitly before running a device test; a JVM/Robolectric run is only preparatory evidence.

## Checkpoint log

| Checkpoint | Change and evidence |
| --- | --- |
| Product/workflow | Approved product behavior in PLAN.md and contributor instructions in AGENTS.md. |
| Scaffold | Android project and Compose activity committed (`b51ccd9`). |
| Persistence and source | Room/catalog (`e3f021c`), ViewModel (`0310ee3`), six screens (`a0cb534`). |
| Media implementation | Consented MediaStore move/trash and recovery (`9cf6dda`), additional safety/EXIF/cancellation/selection fixes through `26ca39d`. |
| Portable verification | Kotlin/JVM smoke tests: **27/27 passed** on exact GitHub source/test blobs `7e199a7` and `5319aa5`. Does not validate Android build or behavior. |
| Progress + audit policy | Mandatory X/12 and phase reporting, explicit step-by-step required user actions, four-stage delivery with standalone exhaustive adversarial audit. Build APK blocks without evidence. Synthetic guard test of exact GitHub script SHA `83ca0fc`: 4/4 expected outcomes; no actual audit or APK performed. |
| Durable sort cursor (source checkpoint) | Completed swipe now atomically persists Room decision and continuation cursor; failed save restores the photo, last-item end marker persists and can be restarted explicitly. Added JVM/JUnit cursor cases. **Android build/runtime still unverified**; these are implementation changes, not an M05 completion. |
| Transactional Undo checkpoint | A reversible queued decision/Keep mark and its prior cursor now restore in one Room transaction; an in-flight item cannot be undone, and the UI only restores after success. Cursor read waits for prior saves via shared Mutex. Static code inspection; Android integration is still pending. |
| Manual M05 Android preflight | Added `.github/workflows/screenshots.yml` with **workflow_dispatch** only and `:app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug` (no APK). Verified the exact GitHub YAML blob `d9ca35b` parses and contains no assemble/upload APK command. Local toolchain/download unavailable; workflow dispatch is needed for Android diagnostics. **No workflow run executed**. |

| SDK workflow failure and fix | Read actual GitHub run `44931641459` and job `136929357844` logs. `android-actions/setup-android@v3` failed requesting discontinued SDK package `tools`; compile/test/lint steps were skipped. Removed that action from the manual Screenshots preflight and audit-gated Build APK; use runner's bundled cmdline-tools `sdkmanager` to accept licenses/install only SDK 35/build-tools 35. No new execution evidence yet; user must dispatch updated Screenshots run once. |

| M05 passed; artifact quota workaround | Examined run [44932027879](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/44932027879), job `136930526665`. Android SDK 35 installed; `compileDebugKotlin`, `testDebugUnitTest` and `lintDebug` completed; Gradle: **BUILD SUCCESSFUL in 3m 57s**, 34 actionable tasks executed. Only `upload-artifact@v4` failed with `Artifact storage quota has been hit`. Removed the unnecessary upload step from manual preflight. **M05 complete, M06 pending.** No new build, emulator run, audit or APK. |

| Consent race source hardening | Added a pure Kotlin fail-closed `ConsentBatch` validator: exact same URIs, target, folder and pending/failed states required when system consent returns. Android callback retains approved destination; ViewModel rechecks durable rows and serializes Review edits/Undo with consent-approved media execution. Added 16 new portable adversarial checks and five JUnit cases for queue replacement/partial batch/destination change/in-flight/trash transitions. No emulator test yet; this Android delta reopens M05 until compiled/linted again. |

| Room process-death/idempotency test preparation | Added Robolectric JVM Room DAO tests (in-memory and close/reopen disk) covering paired queue+cursor transactions, duplicate folder pairs, in-flight Undo rejection, pending Undo idempotency, duplicate Keep idempotency and retained decisions after database reopen. Guarded `keepAndAdvance` and `undoAndRestore` so repeated/missing Keep actions cannot rewind the cursor. Test source and dependency committed; **Robolectric and Android tests have not been run on this revision yet**. Robolectric does not substitute for actual emulator M06. |

| M06 scenario handoff and core evidence | Added nine distinct synthetic-media emulator scenarios to STATUS.md, all explicitly UNVERIFIED. Local Kotlin run: new consent policy **PASS 16/16**; hashes matched GitHub policy `7aae589` and harness `4f591ec`. Prior FolderRules core run PASS 27/27 on unchanged blobs. Combined current consent+core portable checks: 43 passing assertions across two independently verified harnesses; Room shadow tests and Android build delta remain unexecuted. |

| Latest verified Android checks (M05 re-closed) | Checked the latest GitHub Actions run [44933966779](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/44933966779) directly via connected GitHub, job `136936466597`, on `a54f98a1f9e355b9e7aa9fac2f247c48f77b6ea5`. All steps and job SUCCESS. Gradle `:app:compileDebugKotlin`, `:app:testDebugUnitTest`, and `:app:lintDebug` succeeded: **BUILD SUCCESSFUL in 1m 35s**. M05 `[x]` restored with source-matching evidence. No APK, emulator/runtime results, screenshots or audit PASS inferred. |

| Undo ownership and cursor consistency checkpoint | Undo now binds to the committing mode, photo URI and exact saved cursor. The Room transaction refuses Undo if the persisted cursor changed via browsing/another action or the mode differs; stale Undo no longer rewinds another pair. Added three Room/JVM tests for stale cursor, wrong pair and Keep cursor changes. Repository instructions now require autonomous continuation between unblocked checkpoints. **Source-only, Android CI not rerun yet**. |

| MediaStore source integrity/cancellation checkpoint | Introduced `MediaSafety.rejectMove` as a pure fail-closed guard for trashed, wrong volume, moved/renamed, already-in-target and **modified-after-queue** source metadata before any MediaStore update. MediaOperations now preserves cooperative coroutine cancellation and retains existing in-flight recovery semantics; added five JUnit cases and nine standalone JVM assertions. **No Android/emulator/CI execution on this source yet**. |

| Synthetic MediaCatalog provider checkpoint | Added four Robolectric in-memory ContentProvider cases for chronological fallback/ties, per-volume URIs, empty gallery and null provider cursor. A null query cursor now raises a gallery-access error rather than silently replacing the photo list with empty. Refresh/reconciliation now propagate coroutine cancellation and report real failures instead of swallowing them. **New tests committed; not executed yet.** |

| Synthetic approved MediaStore executor (Robolectric) | Added seven synthetic provider tests that call production MediaOperations after a simulated approval: successful same-volume metadata move with unchanged bytes, cancellation that preserves queue, source rename/edit rejection, partial batch + interrupted state reconciliation, system trash without delete and occupied-name collision handling. Fake media uses disposable files and an in-memory ContentProvider; **these tests are committed, not yet executed, and cannot establish Android system-consent/emulator behavior**. |

| Latest M05 validation handoff | All currently unblocked source preparation and synthetic JVM test cases have been pushed to `main`. The Screenshots workflow (manual only) now prints exact executed JUnit suite/test/failure counts from XML in job logs and fails when no tests are actually reported; it still performs `compileDebugKotlin`, `testDebugUnitTest`, `lintDebug` only, and uploads no artifacts/creates no APK. **CI needs manual dispatch** because the connected GitHub tool cannot dispatch a new workflow. After the run, fetch it directly; user need not share URL. M05 is pending on this new source, M06 remains emulator-unverified. |

| MediaSafety portable execution | Reconstructed remote `MediaSafety.kt` and `MediaSafetySmoke.kt` exactly, verified local `git hash-object` equals remote blobs `a4e72efd7367ae9031aa34299668a721644a0837` and `e022f56b168f2fc5ee04f358b421e7ab05c33399`, compiled with available `kotlinc` and executed `java -jar`: **PASS 9/9**. Robolectric/Android tests remain not executed on current HEAD; manual M05 run still required. |

| Selective CI authorization and trigger | User explicitly clarified that CI may be started directly by the agent and that the real restriction is **avoiding unnecessary runs**, not banning automated triggers. Updated `AGENTS.md` and `Screenshots` workflow to run only on an intentional `ci-validation` branch push, not on ordinary `main` pushes, PRs or schedules; manual dispatch remains available. `Build APK` unchanged/audit-gated. The next step is to create/advance this ref once for the batched current source and inspect the exact SHA and job logs; this documentation/config commit itself does **not** prove any CI result. |

| JUnit failure diagnostics | An earlier manually launched preflight #44935321710 on source `2d4afc7` compiled but found **36 tests, 3 failing** in synthetic MediaOperations move/collision/partial-batch tests; default logs omitted assertion causes. The agent-controlled `ci-validation` run #44935623953 for `53a8f3f` started successfully. The test and workflow now expose detailed MediaOperations failure messages and print JUnit XML failure causes even when Gradle fails, without uploading artifacts. This diagnostic edit does not start CI on ordinary `main` pushes; wait for ongoing run before next intentional validation trigger. |

| Root cause from automated JUnit diagnostics | Agent-triggered `ci-validation` run [44935892045](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/44935892045) executed 36 tests and identified **3 synthetic MediaOperations test failures**; their JUnit XML messages all stated `Cannot invoke "android.content.Context.getUserId()" because "this.mContext" is null`. This is in fake ContentProvider setup before actual positive image operations; provider was registered but not `attachInfo`-initialized. Fixed synthetic test setup with explicit `ProviderInfo(authority="media")` and `provider.attachInfo(context, info)` before registration; independent actual Android device/emulator behavior is still unverified. One targeted CI revalidation is pending on new source SHA. |
