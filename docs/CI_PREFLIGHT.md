# Pre-CI review and failure prevention

Reusable, stack-neutral playbook. Apply before a CI-triggering push, PR, workflow dispatch or deliberate retry in any repository. Follow that repository's own instructions, acceptance criteria and release restrictions. This is a decision gate before CI, not a replacement for CI.

## Required process

1. Identify exact candidate SHA, target branch, changed paths, dependencies, applicable instructions and intended validation scope. Inspect Git state, open work, prior failed stages and active runs. Avoid accidental dispatch, overlapping duplicate runs and routine CI after individual fixes.
2. Run cheap source, configuration, contract and fixture checks first; then the narrow affected tests. Before the final batch, run applicable full local checks with the pinned toolchain when available. Resolve all related deterministic failures together.
3. Record commands, source, environment, outcomes and remaining evidence in existing status/audit files. Distinguish PASS, FAIL, NOT_RUN and N/A with reasons. Static inspection is not compilation or execution. Missing mandatory results are not success.
4. Diagnose the first causal failure from actual logs before editing. Distinguish a product/test/configuration failure, upstream dependency or runner failure, intentional cancellation, and cascading failures. Add or update a regression for the verified failure family. A later successful run alone does not establish a prior failure's cause.
5. Retry an unchanged SHA only for a documented infrastructure failure when permitted; changed source requires new exact-source evidence. Never blindly retry failed product assertions or media writes. Update this guide for new transferable lessons. No checklist guarantees absence of defects.

## Checklist

| Area | Verify before dispatch |
|---|---|
| Git and workflows | Exact revision, intended trigger, branch protection, required checks, reusable inputs, matrix/needs dependencies, concurrency, files and paths. Preserve unrelated work. Validate workflow/shell syntax and action/runtime compatibility. |
| Toolchain and dependencies | Match pinned compiler, Java/Gradle/SDK, Node/package manager, Rust, Python and target OS. Frozen install and lockfile consistency. Resolve exact build plugins and runtime dependencies. Check type and ABI compatibility, advisory/security audit, and platform-specific targets. |
| Compilation and tests | Run exact lint/format/typecheck/build/test flags, including warnings-as-errors and all test sources. Compile tests, not only app sources. Split oversized generated JVM methods without losing assertions or identities. |
| Inventories and fixtures | Consistent unique method/frame identities, counts, shards and release versions across runner, verifier, mocks and summary. Check positive AND negative fixtures when permission, manifest, schema, version, API or protocol changes. Preserve historical baseline contracts separately. |
| Native/UI and async | Stable visible action identity, fixture prerequisites, actual input/result, coherent observed state, concurrent operations, stale callbacks, permissions, cancellation, lifecycle, restart, recovery and adjacent user journeys. No arbitrary sleeps or weakened assertions to hide defects. Rendered UI/UX and native tests remain required. |
| Security and release | Least privilege, required token scopes, fork/Dependabot constraints, secret availability by name only, signed immutable baseline, manifest, migration, upgrade and data integrity. Never bypass audit, signing, privacy or security gates. |
| External services | Verify exact dependency/endpoint/version/schema. Separate HTTP 404/410, authentication, rate limiting, 5xx, DNS and timeouts. Retry only bounded documented idempotent transient failures; do not loop permanent failures. Scheduled freshness checks must distinguish human-review signals and confirmed defects. |
| Resources and evidence | Runner availability, disk, memory, CPU, artifact storage, service readiness, evidence transport and job/step budgets against measured comparable successful runs. Bounded subprocesses and stage markers. Do not equate long finite work with a hang. Require actual output identities/hashes; use sanitized bounded logs when artifacts unavailable. |
| Decision | All known deterministic errors fixed, exact source and applicable local results recorded, remaining CI-only steps justified, no redundant active run. Retain every mandatory compile, native, security, visual and release gate. |

## Lessons from observed CI history

2026-12-15 initial review: latest up to 30 workflow runs for each of 13 accessible non-archived account repositories. Ten had Actions history (300 run summaries); three had none. Selected failure logs were inspected across Android, web, Windows, Python/security, research and scheduled documentation projects. This is a bounded sample, not a complete historical audit. Private repositories are summarized anonymously; no private paths, identifiers, logs or credentials are published. Older logs returning HTTP 410 were unavailable, so their causes are not asserted.

| Verified failure family | Prevention |
|---|---|
| SwipePhotoCleaner signing mock omitted the candidate's new owner-metadata permission (#49537828422). | Update current and historical manifest fixtures independently, exercise full positive/negative mock signing chain. |
| SwipePhotoCleaner JVM MethodTooLargeException in a suspend test (#49540492320). | Compile all test classes with pinned toolchain; split helpers while preserving exact assertion order and method identities. Counting annotations is not compilation. |
| SwipePhotoCleaner compact visual assertion still expected 89 frames after primary shard grew to 104 (#49540492320). | Derive diagnostic denominator from authoritative shard; retain an independent strict inventory test. Run visual host regressions before expensive emulators. |
| SwipePhotoCleaner exact Compose plugin resolution failed only on viewport runner (#49540492320); previous Burst refusal did not reproduce. | Inspect first error and compare exact inputs/runner. Do not change pinned versions or relax safety without evidence; retain exact refusal diagnostics. |
| SwipePhotoCleaner viewport: 48 matched scenarios, 96 native captures; comparable successful run took about 94 minutes (#49384717101). | Use measured stage duration and progress, not an arbitrary global threshold. Bound long processes without cutting required matrix coverage. |
| MyFinHub Android: one failed dynamic provider picker among 283 device tests (#49459671606). | Run relevant native test with real fixture and visible state, then shard; don't label a failure flaky without proof. |
| MyFinHub: dependency update caused TypeScript TS2769 in a test included by Node configuration, also blocking frontend packaging (#49376383547). | Frozen install, typecheck all configured projects including tests, build frontend before costly packaging/E2E. |
| Narro: Windows Clippy warnings-as-errors failed on Rust raster helper (#49538742039); Preferences mutation-gating contract failed during saves (#49109795212). | Exact Clippy flags on affected targets/features and fast frontend async state contract tests before packaging. |
| Other sampled projects: vulnerable Python packages, artifact quota exhaustion, missing required material-change state record, insufficient code-scanning integration permission, persistent external metadata HTTP 404 after retries, broken official links and freshness review signals. | Review advisory/lock changes, check capacity before uploads, update required state alongside material changes, verify least-privilege token scopes, classify permanent external errors and human-review signals, avoid repeated unchanged failing schedules. |

## Release rollover failure prevention (2026-12-21)

CI #291 stopped before compilation in the primary job: the signed upgrade shell's three installed-version launch arguments remained 25/26/26 even though the filenames, markers and mock package versions had advanced to 26/27. The negative-stage assertions cascaded from the first stale version check. In any release rollover, inspect executable numeric arguments independently of named version constants, artifact names, assertions and documentation. Run the entire positive and negative upgrade chain before dispatch; assert exact ordered observed version/state markers, not merely their count. A host timeout is not a PASS: use an equivalent standard-library-only interpreter environment when startup overhead is the demonstrated cause, preserving exact source/test blobs, per-test deadlines and assertions. Do not retry actual media operations or relax production version checks.

## Platform grant and provider fixture lesson (2026-12-21)

CI #292 exposed 27 dependent JVM failures after adding an Android special-access API not modeled by the pinned synthetic environment. Validate platform API support in the host framework (including static calls and absent storage volumes); model only the OS boundary in test sources, exercise both grant states through real policy and provider code, and retain actual Android grant/revoke verification. Do not change production access policy to satisfy a mock. A separate duplicate scan assertion omitted its rejected-row reasons: acquire fresh authoritative test state after actual permission transitions, preserve original fixture identities and independent byte witnesses, and report bounded reason counts for each failure stage. Do not infer transient failures or relax full-set verification from an aggregate skip count.

## Native accessibility label and evidence inventory lesson (2026-12-21)

CI #293 found a tagged Compose TextButton whose native parent text was null. When testing a tagged action, verify the label on that exact fresh native node or a visible geometrically associated nonclickable descendant, not arbitrary matching window text. Require enabled, clickable, in-bounds state and observe the actual resulting destination after a single input. Do not equate missing parent text with a broken control or weaken the intended label assertion. CI #300 (2026-12-29) extends this lesson to exact cardinality: if a folder row exports split text, count the canonical path only in that tagged row's visible subtree, require its own state and stable coherent observation, and reject both duplicate text and an incomplete subtree. A global visible label or a parent-only text property is insufficient. Add changed-control capture identities to the exact inventory and its independent shard assertions together; test strict missing/duplicate rejection and dynamic diagnostic counts.

## SwipePhotoCleaner local entry point

Run on a complete, committed checkout with the workflow-pinned Python/Pillow, Bash and Git:

    python3 tools/preflight-ci.py --host-only

For the final deliberate validation batch with the matching Java, Gradle and Android SDK environment:

    python3 tools/preflight-ci.py --full

Host mode checks source inventories, syntax, existing SDK, report, signing, upgrade, visual, motion, provider, consent and recovery host tests. Full mode additionally invokes the existing pinned provisioning, compile/lint/merged manifest, compiled method and JVM-report checks, without packaging or installing APKs. No emulator, workflow dispatch, signing or release. Host-only leaves compilation and JVM execution NOT_RUN; both modes leave actual native behavior and visual review NOT_RUN. Full mode may fetch normal pinned dependencies.

Use the narrow affected tests during edits, then run one consolidated preflight before dispatch. If the session has only a connector and no usable local checkout/toolchain, inspect feasible source contracts and document what was NOT_RUN and why. Use only the smallest authorized CI needed for the missing evidence, after all feasible checks and deterministic fixes. Never present a source review as test execution. Do not waive integrated lanes, independent UI/UX audit or release policy.

For other stacks reuse existing commands, e.g. frozen package install + all TypeScript projects + tests + production build; Rust fmt/Clippy/test with exact target/flags; Python lock/security/type/test checks. Do not copy Android-only tooling into unrelated repositories.

## CI efficiency guard (D24-177)

Use disjoint independent viewport profiles (24 cases each, total 48 matched/96 final captures) with each baseline/candidate pair captured on the same disposable emulator. Never reuse baseline pixels across runs without an explicitly verified matching fixture/environment contract. Run common synthetic host suites once per exact integrated/targeted source; actual display qualification, runtime and stage evidence remain per lane. Do not build unused instrumentation on viewport lanes. Measure elapsed and aggregate runner minutes before further optimization; preserve all acceptance tests and avoid unnecessary repeat CI.

Use the measured first-failure and stage durations to decide whether parallelism saves elapsed time or merely spends more runner minutes. Scope native decoder provisioning and identical repair host regressions to their actual consumers; retain all per-device checks. Reuse an already fresh, exact UI observation only before an input, not after a tap, scroll, permission or lifecycle transition.

## D24-179 lessons

Validate every actually dispatched mode, including combined fixtures retained across phases; a standalone positive mock does not prove a combined trace. Bind exact mode-specific inventory counts and native pre/post identities; do not broaden strict parsing to accept arbitrary counts. Never feed invented identities into the live ViewModel catalog while its real invalidation effects are active. Isolate controlled synthetic session tests in a test-owned retained lifecycle owner; verify production invalidation and real consent/relaunch independently. Do not remove stale-data protection to make a synthetic test pass.

## D24-180 lessons

When changing a shared evidence protocol, inspect every downstream mock consumer and run the complete affected orchestration test, not only the parser's isolated suite. Exercise correct and wrong-mode fixtures through the real verifier. CI #49576174328 primary preflight exposed a stale standalone inventory in the combined connected harness; subsequent missing reports were cascading, not native assertion failures. On the Date runner the exact pinned Compose POM returned HTTP 429 during explicit runtime provisioning. Keep dependency versions and repositories unchanged; retry only the confirmed isolated transient download failure with bounded backoff in the idempotent provisioning stage, never compilation, instrumentation, writes or recovery. Verify success, exhausted and permanent/unrelated error paths with mock subprocesses.


D24-186 preflight lesson: Android UiAutomation/UiDevice.executeShellCommand is not Bash. For direct process execution, pass individual literal commands, verify missing stale file and a bounded new file, and independently validate decoded PNG, exact frame inventory and distinctness. A stdout sentinel from a compound shell string does not prove execution. Mock the direct-command sequence and negative postconditions before native capture. Keep UI functional assertions distinct from transport failures and preserve a safe stop before releasing test-held operation locks.


## D25-200/201 lessons

Observed #268 standard viewport baseline light bars differed from candidate despite identical measured photo pixels; baseline changed after the theme transition. Treat guest display/environment identity as a separate strict prerequisite, not a product-area regression or a reason to normalize measurements. Preserve independent fixture setup, drive identical explicit environment transitions for both comparison subjects, capture actual witnesses and fail closed on mismatches. Missing accessibility action in a lazy list is not proof of missing product functionality: reveal the exact child with bounded current-viewport scrolling, then require a fresh exact action identity, label, enabled state and outcome. When a multi-stage verification rejects a whole group, retain bounded non-identifying rejection categories rather than discarding causal evidence or weakening the predicate. Neither these observations nor test-harness changes establish an unobserved root cause.


## D25-203 dependency preflight lesson

Integrated #269 primary provisioning recorded HTTP 429 on HEAD, not GET, of the same pinned Compose compiler POM, followed by its exact plugin-resolution exception. Gradle can validate cached metadata with HEAD. Admit only the observed idempotent methods and identical pinned URL/status/exception/exit; preserve bounded backoff and reject unrelated HTTP or checksum/task failures. Test GET, HEAD, mixed, exhaustion, bad method, wrong URL and permanent failure with the actual wrapper. No compilation/native retry.


## D25-204 native popup lesson

A provider event can legitimately invalidate an authoritative UI snapshot and remove a Compose result or popup. Settle the actual current fixture/catalog/input and coherent attempt identity before input; do not wait for expected business outputs, repeat clicks or disable observers. Verify an explicit new result identity after the single input. A popup may be exported in its own application window; require exact scoped popup/action IDs, associated visible label and usable geometry across freshly observed native roots, not an unrelated same-label underlying button. Retain bounded scope/window diagnostics and capture only a verified menu.

## D25-206 viewport observation lesson

Integrated #270 large-text lane completed 22/24 exact matches before the read-only UIAutomator dump process returned 134 (underlying cause not established). Treat the failure separately from comparison or app assertion failures. Extend the existing bounded fresh hierarchy observation for observed process exits 134 and 139 only; discard stale or partial XML, require fresh valid hierarchy, do not replay actions or media operations, and fail closed at the same three-observation limit. Verify both exit codes, mixed exhaustion and unrelated failures. No general command retry, comparison normalization or weakened evidence.


## D26 #273 source-edit and test-contract lesson

A partial regex smoke test did not catch corruption of the complete shell runner; the subsequent actual shell syntax gate failed before any probe ran. When editing source containing shell dollar substitutions, use literal replacement callbacks or structured patches, enforce unique anchors, compare the complete final file with the intended change, and read back committed content. Check the entire changed executable with its real parser when available, not only an extracted regex. Reconcile all callers and exact expected output when replacing a public/internal method or receipt format, including unchanged instrumentation helpers; compile all tests before dispatch when the pinned toolchain is available. If connector-only, explicitly record unavailable compilation or full-file execution rather than claiming PASS. Preserve existing independent gates; a failed test compile or parser gate is not a native product failure. Existing bounded transient dependency policy remains unchanged.

2026-12-17 #274 lesson — a stricter native trace gate must update every host mock of that trace in the same checkpoint. Inspect cross-lane host-suite dependencies, not only the native lane that emits the new markers. Exercise positive fixture compatibility and missing/duplicate/malformed/contradictory marker cases through the real verifier; isolated regex tests do not establish that the full shared mock suite passes. A host failure before native instrumentation is NOT_RUN for that native feature, not proof of an app defect.


## D27 #276 UI route/opaque identity reconciliation

When testing a real filtered list, derive human search text from the canonical decoded identity (such as a volume-qualified folder path), never from an opaque serialized key. Use the complete original key to identify the actionable row; reject malformed/noncanonical keys. Check which actual entry route mounts a control: a fixed destination/Trash shortcut is not the same as the unified all-pending route. Exercise both, then navigate to the correct surface for the new group-switch regression. Preserve exact checks and pre-existing selection-mode semantics for ordinary filter edits; an explicit change of group clears the old selection. A plugin-resolution failure with no observed eligible HTTP429 remains unclassified: do not expand rate-limit retry predicates or change versions on speculation. Collect all deterministic fixes before a corrected exact-source integrated run.


## D27 #277 lint, dialog transition and foreign fixture diagnosis

Replace an unused Compose constraint scope with its equivalent ordinary layout; do not suppress a new lint error. Before a system Back immediately following a modal close, establish the actual active root and its exact visible enabled Back control with a stable fresh native observation; deliver one input and require the independent resulting route. Do not retry navigation or substitute an unverified route. Cross-UID ContentProvider exceptions may lose the remote Kotlin source stack. Keep strict synthetic fixture creation predicates, but include a bounded stage and relevant synthetic observation in the marshalled exception, with existing cleanup and no insert/write retry. A generic check failure alone does not establish a provider race or justify relaxing fixture requirements.

## 2026-12-18 #278 follow-up

Separate input injection success from accessibility event timing and independently observe the intended native destination. UiDevice.pressBack combines a key and content-change-event wait; checked pressKeyCode(KEYCODE_BACK) plus exact Home root evidence still fails closed on either missing input or missing destination. Never replay a possibly delivered key. When the same pinned dependency fails only on a runner with restored state, a bounded fresh-cache isolation of that runner is a diagnostic configuration change, not proof of cache corruption or permission to loosen pins/retry permanent errors. Keep other lanes unchanged and record cache scope and actual result.

## 2026-12-18 #279 follow-up

A compile-successful native test can still require a removed route or stale current schema. Before dispatch reconcile all affected fixture owners (including current Room reopen probes versus legacy migration staging), positive selectors for removed UI controls, theme/lifecycle coverage moved to the replacement route, and the expected local decision state before an enabled/disabled assertion. An instrumentation crash buffer may contain the underlying pending assertion when JUnit reports only process crash; preserve the full missing-method verdict. Keep new negative route checks and positive replacement workflows, not a dropped assertion. #279's fresh-cache primary runner provisioned and passed JVM/lint, without establishing cache corruption as the prior cause.

## 2026-12-18 #280 follow-up

Boot-completed and WindowManager focus are not actual input readiness: a missing focused dispatcher window with ColorBuffer errors before any fixture install is infrastructure evidence, not an app test failure. Retain independent launcher, rendered fixture and one-touch gates; do not hide failure by increasing timeouts or replaying media/test operations. For multi-action popup evidence hold one interactive-window subscription across the actual interaction; prove companion actions in the same refreshed scope and stable window, then reobserve the selected action after capture. Record precise rejected predicates and stability samples rather than infer a cause from the last apparently valid node. Maintain the exact 48dp, label, enabled, visibility and geometry gates and record actual input/outcome separately.

## 2026-12-18 #281 follow-up

When a native popup is captured correctly and then disappears, inspect the actual captured before/after state and the product composition/lifecycle owners before changing the test again. A passive data refresh may dispose a valid read-only action without any failed injection. Share the stable menu owner across data readiness transitions while fencing scope/access/operation changes and requiring fresh authoritative data before work. Test the actual observer transition and single input; never preserve stale mutation authorization. Use available real captures before a rerun to batch verified adjacent usability problems (long labels squeezing important counts, misleading zero-uncertainty text, unnecessary wrapping), then recapture and independently review exact changed source. Partial visual observations are not whole-app acceptance.

## 2026-12-18 #282 follow-up

Lint may resolve the JVM unit-test runtime even when instrumented-test dependency provisioning has already succeeded. Resolve the real pinned unit configuration separately; use an exact selected-coordinate/nonempty artifact witness. Only the observed isolated idempotent GET 429 on the pinned artifact may be retried, with bounded attempts and mixed/permanent failures rejected. Never retry compile, lint, test, or media actions. A visible icon changing within a native control does not necessarily export the changing content description on the tagged action. Place label and expanded state on the real clickable node and verify the actual expanded evidence and collapse separately, with bounded failure diagnostics and preserved state/geometry/selection checks.

## 2026-12-18 #283 follow-up

A unit-test runtime can include the application project itself; an unqualified artifact request then fails before compilation because AGP publishes multiple output variants. Use Gradle's strict component-filtered artifact view for external-module provisioning on the real configuration, assert the selected pinned coordinate and unique nonempty artifact, and let normal AGP tasks resolve project outputs with their required attributes. Verify the actual Gradle task, not only a mocked shell retry. Treat variant ambiguity as deterministic, including mixed 429 logs. If a distinct runner with restored cache reproduces the pinned plugin resolution failure, scope fresh-cache isolation to that runner without claiming cache corruption. On configuration recreation verify the actual top native modal and exact retained identity before querying the obscured route; one checked Back, exact returned group and persisted-state assertions. Record the foreground window and failure capture if missing, never blindly repeat input or accept missing native checks.

## 2026-12-18 #284 follow-up

When the source route has a known explicit return target, require that destination after exactly one checked navigation input. Do not infer Home from the momentary absence of a Compare tag during a screen transition; do not silently reopen, rescan or retry navigation. Verify the retained result object/generation as well as native route, category and group identities on both return paths. Apply the same explicit-origin check to adjacent Home-origin and Compare-origin Sort journeys; capture bounded failure diagnostics. A previous deeper failure that is not reached in a later run remains unverified, even if compile and earlier tests pass. Confirm actual artifact resolution and mock suite execution on identifiable runner logs, not just source or stand-ins; partial sampled images do not constitute a complete independent visual review.


## 2026-12-19 — post-text-input action evidence

A passing Compose enabled-state assertion does not prove a tap reaches a button while a native IME or window geometry may still be changing. When an actual callback is absent (as in #286), preserve the exact intended action and outcome; observe the relevant real window inset and coherent visible action bounds before one physical input, then assert the exact callback count and payload or durable result. Never replay a save, substitute a direct callback invocation, or label an unobserved IME/input failure as proven root cause. Keep normal user-flow physical input and independent state verification.

## 2026-12-19 #288 viewport-dependent readiness and native selection lesson

A readiness-dependent status row can resize the very viewport that keys asynchronous original-image decoding. Keep explanatory layout independent of that readiness, preserve the fail-closed decoder identity/viewport contract, and require stable native state and viewport as well as positive rendered pixel checks. A system permission picker can return limited access with zero selected images; generic Allow/Done is not evidence of exactly one. Verify the native permission-mode selected count (AOSP `picker_add_button_multi_select_permissions`, Allow (N)) and fresh enabled bounds before one confirmation, then the actual URI and permissions afterward. Do not retry a delivered selection or bypass consent; retain bounded native observations. #288's precise zero-selection cause is unproved; the color-buffer warning alone does not establish a driver fault.

## 2026-12-19 #289 exact native contract reconciliation

When changing visible product text, compare every literal test selector against the complete changed-source diff, including later assertions in long native methods. Prefer stable per-item identity plus independently expected label/state, not generic matching, and keep disabled/enable/undo/persistence assertions. Native system UI contracts are runner-specific: the actual Google Photo Picker permission-management flow in #289 had a separate 0/1 counter, Preview after selection and Done, not Allow (1). Supersedes the previous AOSP-label assumption for this runner. Require one coherent fresh visible system-window snapshot, exact count transition 0→1, a single enabled Done input, actual selected URI and permissions; no retry of delivered consent, no bypass. Prior zero-selection cause remains unproved. Preserve fail-closed gates.

## Recurrent coroutine bytecode limit (2026-12-21)

#295 repeated the known generated JVM method-size failure when ~40 lines were added to an already large suspend instrumentation test. Even a small source delta may exceed the JVM Code attribute limit after coroutine lowering and inlining. On extending a long existing test, proactively extract coherent non-inline suspend helpers with margin, keeping the original test identity, execution order, fixture ownership, cleanup and evidence labels. Inspect generated method size or compile all test sources with the pinned compiler where available; source line counts and connector-only checks cannot certify bytecode size. Multiple lanes failing on the same compilation task are one causal failure; fix once, batch exact-source validation, and never retry unchanged deterministic compiler errors or weaken runtime coverage.

## Partial native batch outcome diagnostics (2026-12-21)

#296 demonstrated that an aggregate verified-count assertion alone cannot distinguish an item not attempted, refused, unresolved, or downgraded by final independent proof. Preserve positive and negative exact-item assertions. Capture the authoritative stop enum, ordered result enums and fixed decision-stage reasons from the same existing attempt, including immediate/settled and terminal evidence, without adding reads or mutations before decisions, changing consent, retrying writes, or logging identifiers/content. Keep debug-only diagnostic traces separate from strict acceptance markers and log only bounded non-identifying values. If cause is unknown, record it as unknown, not as transient infrastructure; use one justified exact-source validation to obtain indispensable evidence.

## Distinct emulator readiness and recovery-read failures (2026-12-22)

#297 primary failed before any app test: the independently decoded stock launcher screenshot showed a context menu, matching package-only window focus. Never accept popup focus as launcher readiness. For the disposable pre-install stock launcher only, exact menu labels from a fresh hierarchy and unchanged live focus may authorize one Back, then the full original stability/display/touch checks. ANR, unknown modal, consent and stale/failed observation must remain fail-closed. Separate recovery-restart test failed on a single read-only snapshot after force-stop, not reboot. Preserve the exact identity/journal assertions and log original reader refusal stage, boundary and bounded grant state; do not retry writes or classify unknown cause as infrastructure.

## Synchronous provider return is not filesystem quiescence; read-only client exit (2026-12-22)

#298 showed a single provider update followed by a first full snapshot refusing final-stat-changed; durable intent and partial outcome correctly blocked unsafe success. Bind the exact immediate returned provider generation and immutable file identity before a bounded, read-only quiet observation; any missing/changed row, mode/mtime, permission or identity terminates. Only explicitly allowed bookkeeping witness changes may reset a bounded quiet clock. Retain both complete independent original-byte reads, exact fingerprint and terminal journal/batch proof, never retry a failed full read or mutation. Separately, a synthetic verifyViewport read-only client exited 139 after earlier matched captures. Use the existing fresh-observation budget for this exact read-only method only on documented 134/139 exits, not malformed/mismatched results, arbitrary commands, timeout or mutation. Keep the full visual matrix and comparator unchanged.


### Isolated native benchmark harness failures (2026-12-29)

The matched A05 diagnostic's first two attempts built both APK pairs and booted the emulator, but failed before trials because a redundant shell `emulator -version` could not resolve the executable and then the absolute binary lacked the runner-configured shared-library environment (`libpulse.so.0`). Use the existing emulator-runner launch log and guest OS fingerprint for version identity; do not spawn another emulator/QEMU process solely for its version. The next attempt crashed during baseline instrumentation startup before measurements, without retained crash cause. Match the already proven native probe contract: explicit test APK install, only the necessary synthetic-fixture permissions, exact registered target/runner, raw method identity/terminal evidence, complete owned fixture trace, and capture bounded crash buffer/exit-info/live process trace before emulator teardown on failure. The revised contract passed all eight exact matched trials. Do not claim the earlier crash cause was proven by subsequent success, skip failed trials, relax identity/correctness assertions or blindly repeat the same diagnostic. Distinguish measurement success from performance interpretation and never promote diagnostic APKs to release.


### Independent compilation evidence versus JVM dependency availability (2026-12-30)

Build-security diagnostic 52622369007 resolved and checked all graphs, passed full host checks and pinned protobuf/Android-test runtime provisioning, then stopped at exact Robolectric native runtime JAR HTTP 429 after all three existing bounded attempts. This is an upstream download failure, not a compilation or test assertion failure. For a justified subsequent diagnostic, order independent compile/manifest checks ahead of JVM-only runtime provisioning where task dependencies allow, preserve all original mandatory test gates, record actual skipped or failed stages and never broaden retries/repositories or downgrade security dependencies to hide the failure. No automatic repeat after exhaustion.


### Independent native evidence and actual category-tree diagnostics (2026-12-30)

Integrated run 52640497709 lost all 42 primary native methods when a JVM-only pinned Robolectric JAR download exhausted HTTP 429 retry policy. Keep independent native execution and its strict summaries ahead of JVM-only prerequisites when the actual dependency graph permits; still execute full lint/manifest/signatures/JVM gates, fail the job on any mandatory failure, and never broaden dependency repositories/retries or treat NOT_RUN as success. For a failed native list lookup after an actual category tap, preserve the original input and exact assertions; refresh the actual accessibility tree and capture bounded active-window and main-thread route/scan generation/result state before inferring a product cause. Do not silently repeat input or restart a retired scan. Prior successful provider/consent stages are scoped evidence, not full UI acceptance.


### Workflow contract test dependencies (2026-12-30)

When reordering validation steps or changing job/step conditions, search all host tests and validators that read the affected workflow, including literal conditional assertions and ordering checks. Reconcile the entire dependency chain and run the actual related host suite where source is locally available. A narrow checker can pass while a separate existing workflow test fails. The observed obsolete Robolectric conditional assertion stopped the primary job before application testing. Update exact new prerequisite requirements, preserve artifact/compile/signature/release checks, and use positive/negative cases; do not remove the test to make the workflow green. Distinguish source-contract and excerpt-fixture checks from full repository execution.

## 2026-12-30 — repeated exact cursor assertions require a causal step identity

Integrated run 52731313391 exposed a scoped Sort native cursor/card agreement failure after a successfully captured live-insertion/browser-return stage. A shared generic assertion used at 12 distinct jumps did not report the failed call site, last observed Room anchor or native card/route state. Do not treat this as proof of flakiness or change a production guard from an ambiguous symptom. Keep exact acceptance predicate and time budget, give each causal step a stable unique identifier, and on failure retain bounded expected/actual durable state plus the fresh native window/fixture state. Do not retry clicks or extend waits to make the test pass. Reconcile native report, retained captures and source before one justified batched rerun; use synthetic fixture identities only.

## 2026-12-30 — distinguish successful matrix evidence from post-test teardown cancellation

In 52743977075 attempt1, large-text viewport reported the full 24 matched/48 capture PASS and emulator kill acknowledged OK, yet the enclosing action stayed active until the approximately 100-minute job deadline and cleanup found remaining emulator/adb processes. The independent stage ledger check passed; the job did not. Preserve complete actual test evidence without treating the terminal gate as passed. Verify exact source, time budget, cancelled step and remaining processes; if only one independent job was cancelled after successful application tests, prefer one explicit same-source re-run of that job in the existing workflow to rerunning successful lanes. Do not mask product errors or cancel a live run. If the teardown failure recurs, diagnose the process/shutdown boundary and bound cleanup before further retries; raising the job-wide timeout alone is not a correction.

## 2026-12-30 — shared supplemental marker contract

When extending an existing native log evidence gate, reconcile the complete host orchestration fixture as well as the individual marker checks. Before the BO–BR batched dispatch, the shared connected test-plan fake trace was found missing both resource and three new accessibility observations; this would have refused a successful synthetic primary XML inventory before Android runtime. Add exact positive fixtures and missing/duplicate cases for the new families, keep earlier failure exits and other-lane bypasses, and require native observation markers independently from interpreting sampled measurements or optional predictive-gesture availability. Executed the exact updated mock and combined guard fragments in ten local cases; the full host suite remains mandatory, not inferred from fragment success. Review the existing parallel matrix, prior measured lane times and unchanged required gates before adding work; no extra per-criterion run or speculative deadline extension.

- 2026-12-30 BT — the consolidated run compiled and completed nine jobs, but primary 30-selection setup failed before rotation and extra deselection remained visibly selected. Native action injection alone is not callback evidence. Reuse the established state-specific native oracle, retain a single physical input and independent rendered/state assertions, and record bounded hit geometry plus actual owner state on failure. Do not label a missed action flaky or add blind taps. Separately distinguish the exact isolated pinned-JAR HTTP429 after all bounded attempts from a JVM test failure; missing tests are NOT_RUN and fail closed. No version/mirror/security relaxation based on rate limiting.

- 2026-12-31 BX — repeated viewport post-test cancellation in 52743977075 (large-text) and 52853245581 (standard): both had actual full matched matrix and ordinary emu kill OK/endgroup; latter remained active61m31s until deadline and orphan cleanup. Diagnose pinned action and process lifetime rather than increase global timeout or repeat unchanged job. Arm a bounded post-PASS-only watchdog on the exclusive hosted runner, prove exact job UID/SDK process and sole emulator ownership, hold pidfds (no recycled-PID or broad kill), allow normal shutdown first, detach I/O, log outcomes separately. Do not signal runner/action itself, change acceptance, or claim actual hosted cleanup based on local process tests. Separately, UiDevice.pressBack return includes a window-content accessibility event; use a single real key input and independent exact route/queue/result oracle, never waive destination or retry input blindly.

- 2026-12-31 owner scheduling clarification: independent CI runs may overlap; optimize elapsed completion time while preserving each exact-source preflight, branch lease, stage and evidence gate. Do not dispatch duplicate unchanged successful work merely to increase concurrency. Independent read-only Git secret-material scan uses a dedicated branch and no app build/secret-store access; distinguish signature candidates, incomplete scope and actual confirmed credentials, never print candidate values. This supersedes older serial-run scheduling restrictions only.

### 2026-12-31 — isolated emulator action line contract

Run 52959116227 both isolated jobs compiled and booted but failed before any instrumentation: the pinned action runs each script line via standalone `/usr/bin/sh -c`, so a multiline `if ... fi` (and Bash-specific `[[` in an action command) fails. Preserve single standalone commands; route branching inside a checked Bash script. Run `python3 tools/check-emulator-shell.py` on every affected dispatch path including new isolated branches, not only the original connected lanes. Validate the pre-launch and main script blocks, dispatch route and residual script syntax before expensive builds. A successful build/boot is not native test evidence.

### 2026-12-31 — isolated native residual evidence boundaries

Run 52964895867 had actual display/input qualification and two distinct native failures: earlier Burst swipe did not complete before checkbox observation, and foreground service timeout did not release its reservation, with no observed OS timeout marker and device_config cleanup failure. Do not retry the whole successful integrated suite or treat those failures as solved. Independent native observations should run separately and retain aggregate failure if any expected method/marker is absent. For shortened Android FGS timeout, follow the CTS distinction between stored DeviceConfig and effective ActivityManager setting; disable config sync only on a disposable emulator, read back effective settings, preserve/restore exact prior mode and value, log observed UID state and require real OS callback evidence. Do not simulate callback or treat failure cleanup as a passing timeout.

### 2026-12-31 — synchronize matrix consumers and preserve first native crash

Integrated52981364544 primary failed test-capture-photo-viewport.py because a fourth workflow matrix branch was added without updating the strict host consumer. Every intentional matrix/branch change must update and run all affected host consumers, not only the isolated shell preflight. Preserve both original viewport profiles, normal integrated/targeted/source-only lanes and strict native summaries; select only missing gates on a diagnostic branch. Isolated52981352382 actual native SIGABRT was observed through ApplicationExitInfo but the first crash stack disappeared when the next independent method cleared logs. On any nonzero or invalid instrumentation result, collect bounded crash buffer, matching process exit information and native fatal messages before reset/log clearing. Keep available synthetic visual captures as partial evidence; missing or duplicate required marker/capture remains failure. A successful neighboring test or regular method cannot establish the aborted method's cause. No speculative product change or automatic replay.

### 2026-12-31 — distinguish icons from actionable controls and settle provider snapshots

Run52990653300 isolated rank test reached actual checked checkbox and disclosure but did not prove the subsequent rank transition. A visible icon's enabled state does not establish that its containing button is enabled/actionable or belongs to the intended row. Identify the exact actionable native owner, associated label, actual row and unique enabled action before one input; assert both resulting ranks. Do not retry clicks. Primary Browse failure after synthetic removal lacked coherent tile/window evidence. Observe authoritative current provider identity and removal before the next deliberate action, confirm actual dialog/grid and exact associated native action (separate real windows if necessary), retain original cursor/queue postconditions and bounded failure-only pixels. Do not claim cause from source hypotheses or suppress provider invalidation.
