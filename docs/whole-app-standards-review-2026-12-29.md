# Independent standards audit — 2026-12-29 — checkpoint A1

**IN PROGRESS. No new whole-app sign-off. No product code changes, approval requests, test reruns, CI dispatch, version change or APK release.** This is a new scope, separate from the completed v0.1.26 release-specific PASS. The owner requires exhaustive coverage and proportionate remediation, not theoretical compliance. Historic exact-source evidence is admissible but is not a substitute for the new independent review.

## Research input and traceability

The three independent Markdown research artifacts supplied in the conversation dated 2026-12-29 are the authoritative criterion definitions and source links. Original files are retained in the conversation, not copied into the repository in this checkpoint. SHA-256:
- `01_clean_code_architecture_standards.md`: `848af9a918d2805639fd3a49dcbde31e579b7e2619f1e828eda024c08b58d84b` (CC/AR/RE/SE/PF/QA)
- `02_android_ui_ux_standards.md`: `38708ebfa08877a08ef54ec4ac267a72811ff1d54798de060fc3b5282c0e88e1` (UX/VI/IN/AC/AD/UV)
- `03_unified_audit_checklist.md`: `75d10b505271c48e190a8601308904b8b71fdd188fcda2ecfee7fcb460846d6d` (all 122 IDs, exact acceptance criteria and linked primary source IDs).

Do not change criterion IDs, invent PASS, treat optional architecture/optimization/dynamic color as mandatory, or impose Play-only rules on a GitHub-distributed app. M-P = applicable platform/distribution requirement; M-Q = quality safeguard; R = recommendation; O = optional. PASS requires sufficient evidence; PARTIAL = specific evidence but remaining scope; NE = insufficient evidence; NA = not applicable to declared scope; FAIL = established failure; EX = justified accepted deviation; NR = not reviewed. PARTIAL and NE are not defects or release sign-off.

## Immutable baseline and evidence ledger

- **B1 — Git inventory:** baseline main `6b044bb9202765c370c3294e3194c4a1bad58dca`, audited source `893c098f9d0771592348ddc733e92386c19660f9`, signed release tag commit `d98f6fa5a3955c31cdc43a7d232aa39bb642f3e0`. Retrieved complete recursive Git trees, all 324 tracked blobs each, no truncation. Compared every path and blob SHA. Exactly six paths differ: AGENTS.md, AUDIT.md, PLAN.md, README.md, STATUS.md, docs/UI_CONCEPTS.md. All other 318 blobs identical, including 103 production Kotlin, 18 production resource XMLs + manifest, 39 unit-test files, 22 instrumented-test files and build/workflow/fixture inputs. No open issues or PRs returned at baseline. Local uncommitted changes cannot be seen by connector; no local files touched.
- **B2 — integrated CI** [#299](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233), exact audited SHA above, completed SUCCESS. Actual API job/step readback: 9 required jobs successful, optional targeted-JVM repair job skipped by design (not a skipped required test); 218 JVM / 42 primary / 31 extra / 1 motion, zero failures/errors/skips/missing/unexpected/duplicate regular method identities per executed inventory gates. Compile, lint, merged release manifest, legacy ABI, connected stages, motion calibration and launch, both viewport jobs, Date/Burst/reindex native lanes and all nine recovery stages passed. No new execution. Native environment Android 17 API37.2 Google APIs x86_64; Robolectric configured API35. Not universal API or OEM certification.
- **B3 — signed release** [build #31](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51178015028), job 158064829844, exact release tag commit, SUCCESS. Actual job log markers: RELEASE_MANIFEST_PASS merged/unsigned/signed debug=false; RELEASE_SIGNER_PIN_PASS signers=1; RELEASE_SIGNATURE_AND_MANIFEST_PASS; 218 release JVM tests, zero failures/errors/skips; RELEASE_UPGRADE_STAGE_PASS version26 schema20 fixture committed; RELEASE_UPGRADE_VERIFY_PASS version27 fixture preserved; RELEASE_INSTALL_UPGRADE_PASS actual distributed signed 26→27 saved pair, pending row and unchanged synthetic bytes. [Release v0.1.26](https://github.com/MariosGiannakaras/SwipePhotoCleaner/releases/tag/v0.1.26) API reports two assets; APK 124573140 bytes, SHA256 7aeaa30cf494e0906e60f6082187f2b4fcc75221da1a804dda9f370e39995702; SHA256SUMS.txt digest 5aaec1695f4bfe1289c392a25b71bd9bee01d88ea26d021168a3d7ceb4ad5d59. This session verified API/log metadata, not downloaded/rehashed APK bytes.
- **B4 — performance baseline:** [primary job 157541079602](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541079602) exact A05_PROVIDER_PASS line: 49 synthetic fixtures/rows; scan_ms=62,17,19; thumbnail_12_ms=302,176; thumbnail_max_bytes=1228800; preview_ms=116; preview_bytes=1396736; pss_before_kb=108062; pss_after_kb=108296; jpeg_bytes=2592798; single_sha256_ms=28; verified_move_ms=290. Keep exact fixture/environment; no large-gallery or generalized frame, battery, startup latency or memory claim.
- **H1 — prior full source/workflow audit:** [AUDIT.md at baseline](https://github.com/MariosGiannakaras/SwipePhotoCleaner/blob/6b044bb9202765c370c3294e3194c4a1bad58dca/AUDIT.md#2026-12-22--299-final-independent-whole-app-adversarial-reconciliation-phase-3-pass), 2026-12-22 checkpoints 1–8 recorded all 129 production/config/resource/text files and separate fixture review. Chained matrix covers pair/alias/exclusion, scope/swipe/undo, inspected-photo trash, limited/revoked access, foreign shared-media move, batch/consent/recovery, Compare, Date Repair, Burst Ungroup, reindex restart, preferences/import/storage and motion. Blob equality B1 establishes unchanged implementation, not a new independent source review. Reuse this record as evidence and verify against new standards rather than repeat completed work without cause.
- **D1 — direct current-source read:** [manifest](https://github.com/MariosGiannakaras/SwipePhotoCleaner/blob/6b044bb9202765c370c3294e3194c4a1bad58dca/app/src/main/AndroidManifest.xml), [build](https://github.com/MariosGiannakaras/SwipePhotoCleaner/blob/6b044bb9202765c370c3294e3194c4a1bad58dca/app/build.gradle.kts), [backup rules](https://github.com/MariosGiannakaras/SwipePhotoCleaner/blob/6b044bb9202765c370c3294e3194c4a1bad58dca/app/src/main/res/xml/data_extraction_rules.xml), [theme](https://github.com/MariosGiannakaras/SwipePhotoCleaner/blob/6b044bb9202765c370c3294e3194c4a1bad58dca/app/src/main/java/com/marios/swipephotocleaner/ui/OrganizerTheme.kt). minSdk30 target37 compile37.2; release isMinifyEnabled=false; Internet removed; optional special manager/media grants; private service/receiver; launcher exported; data extraction excludes all nine domains in both modes. Model downloaded at build with bounded size, SHA-256 and timeout, not runtime network. Protobuf pin 4.27.5. Fixed Material3 light/dark with System preference and semantic photo-stage/data roles.
- **D2 — direct complete source read:** core/MediaSafety.kt, core/ConsentBatch.kt, data/DecisionJournal.kt, data/MediaBatchRuntime.kt, data/MediaStreamDigest.kt, data/RoomRecovery.kt under app/src/main/java/com/marios/swipephotocleaner/. Fail-closed metadata checks, exact complete snapshots, bounded 2000 consent entries, process-local one-shot ticket and private service handoff, receipt not equal to decision, cancellation-aware bounded stream buffer and unknown Room rows distinct from empty. Complete caller review still required.
- **D3 — source structural extraction, not full semantic review:** core/BurstNames.kt, CaptureMetadata.kt, ConsentBatch.kt, DateRepair.kt, EmbeddingIndex.kt, FolderRules.kt, IndexRefreshPolicy.kt, MediaSafety.kt, MoveStopPresentation.kt; data/MediaOperations.kt, MediaBatchService.kt, MediaCatalog.kt, OrganizerConfig.kt, PreviewDecoders.kt, SimilarityScanner.kt, DatabaseMigrations.kt. Read through connector, extracted definitions/line-numbered checks; direct evidence: MediaOperations 148–184 prepare exact consent and createTrashRequest/createWriteRequest, 351–511 executor/update and cancellation; MediaCatalog 42–65 access, 102–220 IO/cancellation; OrganizerConfig 56–69 caps (1MiB, 1024 path, 200 name, 5000 entries, depth16), 74–126 parser; PreviewDecoders 26–65 8MiB SVG limit, 115/218 pixel caps; SimilarityScanner 102,139,250,310,433 IO, cancellation and 12-entry raster LRU. These are review leads, not proof of entire behavior. An attempted broad per-file call exceeded connector call limit; no scan-success claim.
- **D4 — source semantic/layout extraction, not full semantic review:** MainActivity 1392/1439 polite live regions, 1608 BoxWithConstraints; Screens 350–378 pair reorder accessibility actions, 362/426/1005 font/width checks, 1165 safeDrawingPadding, 1901 Undo, 2624–2625 select-all semantics; PhotoWidgets 363/471/480 A/B accessibility/keyboard, 617–624 zoom/info semantics, 1021–1038 swipe and next/previous custom actions, 1204 layout direction. Additional extraction from PhotoGestures, PairReorder, ReviewRangeSelection, OrganizerMotion. No actual screen-reader traversal in this session.

## Visual evidence register (V1)

Read actual logs from each required lane and checked all 329 WebP BEGIN/END label pairs, no missing ends or duplicate labels within each job. Actions artifact listing returned empty; screenshots are encoded in logs, not downloadable artifact ZIPs. Directly decoded/displayed 10 historical actual frames this session, not 329 reviewed. Existing audit records prior complete 329-frame inspection; source unchanged. Recover full frames by exact `<label>_WEBP_BASE64_BEGIN/END` log markers. Do not equate marker inventory with payload integrity, image comparison or current visual pass.

| Job | Frames | Baseline scope |
|---|---:|---|
| [157541079602](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541079602) | 107 | Primary Home/editor/settings/sort/review, permission and motion feedback |
| [157541080310](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541080310) | 83 | Compare/duplicates/A-B/repair and native consent, extra review states |
| [157541080087](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541080087) | 18 | Actual launch and left/right release |
| [157541080405](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541080405) | 7 | Denied/limited/full access, empty states |
| [157541080257](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541080257) | 48 | Standard viewport, 24 matched v26/v27 pairs |
| [157541080116](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541080116) | 48 | Large-text viewport, 24 matched v26/v27 pairs |
| [157541080699](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541080699) | 9 | Date Repair selected/review/consent/deny/stop/verified/rescan |
| [157541080102](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541080102) | 9 | Burst selected/review/consent/deny/stop/verified/rescan |
| [157541080205](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541080205) | 0 | Reindex restart log evidence, no WebP labels |
| **Total** | **329** | 281 candidate and 48 prior-release comparison captures (per H1) |

Actually displayed: M07_APPEARANCE_HOME_LIGHT, M07_APPEARANCE_HOME_DARK, M07_APPEARANCE_SORT_LIGHT, M07_SORT_INFO, M07_APPEARANCE_TRASH_REVIEW_LIGHT; SPC_LAUNCH_BRAND_OPENING, SPC_LAUNCH_BRAND_ARROWS_PARTIAL, SPC_LAUNCH_BRAND_COMPLETE, M06_LAUNCH_HOME_EARLY, M06_LAUNCH_HOME_SETTLED. Observed Home layout, fixed violet identity, neutral photo stage, pending trash distinction and inspected-photo-only shortcut appearance. This is a partial visual review, not approval of all current states. No new visual design or mockup is proposed at this checkpoint.

## Coverage matrix — all independent criterion IDs (checkpoint, not final)

Counts: PASS=1, PARTIAL=103, NE=14, NA=4, FAIL=0, NR=0, EX=0. 122 unique rows, 66 technical + 56 UI/UX. This matrix records relevant evidence and the remaining closure action; one row does not imply full review of every applicable context. For exhaustive closure, expand each criterion by route/state/API/owner and record exact source line ranges, test method identities, image labels and actual results. New implementation groups may not close with PARTIAL/NE on applicable mandatory or safety criteria. Do not turn evidence gaps into artificial bugs.

| Standard ID | Current status | Evidence IDs | Outstanding criterion-specific check / scope |
|---|---|---|---|
| CC-01 | PARTIAL | H1,D2,D3 | Complete naming and domain API review, including all public and internal owners. |
| CC-02 | PARTIAL | H1,D2,D3 | Trace full responsibilities in MainActivity, Screens, ViewModel and shared data owners; size alone is not a defect. |
| CC-03 | PARTIAL | H1,D2,D3 | Compare shared move/trash/repair/selection policies and duplicated call sites; keep deliberately distinct authorities. |
| CC-04 | PARTIAL | H1,D1,D2 | Read remaining non-obvious contracts against implementation; preserve current documentation corrections. |
| CC-05 | PARTIAL | B2,D3 | Lint ran on exact code; full style and static-analysis scope not independently rechecked. |
| CC-06 | PARTIAL | D2,H1 | Check all nullable, invalid and unknown-result paths beyond reviewed identity and Room helpers. |
| CC-07 | PARTIAL | D2,H1 | Trace mutable flows, DAO writers, process-local tickets and state ownership across all callers. |
| CC-08 | NA | B1 | No new refactoring; reassess for each proposed implementation group. |
| AR-01 | PARTIAL | H1,D3 | Map complete UI-state-domain-provider call graph; assess concrete coupling, not arbitrary layer counts. |
| AR-02 | PARTIAL | H1,D3 | Confirm all I/O boundaries and exceptions such as platform-owned consent, preview and external viewer. |
| AR-03 | PARTIAL | D2,H1 | Reconcile Room, provider, ViewModel, Compose saved state and OS consent owners. |
| AR-04 | PARTIAL | D2,H1,D4 | Follow intent through mutation and render for all routes and repeated/late inputs. |
| AR-05 | PARTIAL | H1,D4,B2 | Full lifecycle and restored route review; not just earlier passing tests. J: DateRepairSession and Activity consent lifecycle read; actual lifecycle/permission tests pending. |
| AR-06 | PARTIAL | H1 | Existing core policies provide meaningful separation; no mandatory use-case layer; inspect remaining shared policy boundaries. |
| AR-07 | PARTIAL | H1,D3 | Inspect constructors, Android port seams and test replacements; no speculative DI framework. |
| AR-08 | PASS | B1,H1,D5.1 | Two separate Android app modules (production and isolated fixture); no project dependency edges or need for artificial fragmentation. Verified exact configuration; no build-speed claim. |
| AR-09 | PARTIAL | D2,D3,H1 | Check model mappings, units, URI identity, metadata and migration contracts throughout. |
| RE-01 | PARTIAL | D2,D3,B2,B3,H1 | Review all journal transitions and verify recovery chain, not solely source guards. J: exact journal transition and returned fingerprint owners read; fresh native recovery remains pending. D10 exact repair execution/receipt source read, real candidate recovery pending. N: actual reindex restart exact-generation recovery and refusal tests PASS in supported provider scope. O: actual Date and general recovery native lanes PASS; remaining integrated evidence pending. |
| RE-02 | PARTIAL | D2,B2,H1 | Trace every reservation/lock and parallel request ordering; re-evaluate late and duplicate consent results. D8: MediaBatchRuntime and AnalysisLane ownership read; full caller/runtime verification pending. J-TEST-01: visit-token and progress identity policy checked; native concurrency remains pending. |
| RE-03 | PARTIAL | D2,D3,H1 | Complete error-state review including permanent Room/provider faults, permission loss and partial completion. D6: confirmed misleading Burst outcome count, G-UX-02 pending approval. G-UX-02 exact-blob isolated safety and outcome checks PASS; native failure/recovery verification remains pending. D10 UNCHANGED semantics verified against pre-intent original evidence; actual candidate UX/consent checks pending. |
| RE-04 | PARTIAL | D2,D3,H1 | Complete cancellation propagation and safe noncancellable cleanup review. |
| RE-05 | PARTIAL | D2,D3,H1 | Inspect complete coroutine ownership, scopes and dispatcher call chains. |
| RE-06 | PARTIAL | B2,H1 | Verify saved routes, scopes, filters, cursor and pending decisions in all transitions. |
| RE-07 | PARTIAL | B3,D3,H1 | Actual v26→27 same-schema signed upgrade verified; review schema 1→20 chain and historical migration test identities. D6: all 19 migrations registered; per-method execution evidence remains incomplete. O: restart/durable queue and journal evidence PASS in synthetic native scope. |
| RE-08 | PARTIAL | D1,D3,B2 | Review actual foreground-service and timeout behavior on all applicable API levels. |
| RE-09 | PARTIAL | D1,D2,B2,H1 | Offline application; complete provider and persistent recovery analysis, including remount and unsupported capability. |
| RE-10 | PARTIAL | D2,D3,H1 | Complete stream, bitmap, decoder, player, observers and service cleanup traces. |
| RE-11 | PARTIAL | D1,B2,B3 | API37.2 evidence is strong but min30 and intermediate API behavior require explicit support-matrix reconciliation. |
| SE-01 | PASS | D8,TM-01–10 | Threat model mapped assets, actors, boundaries and material threats to concrete controls and open verification; documentary scope only. |
| SE-02 | PARTIAL | D1,D3,H1,B2 | Manager access is optional and previously approved for a specific provider restriction; review every use and revoke path. D8: scoped grant and current snapshot epoch source reviewed; native revoke/manager/limited combinations pending. |
| SE-03 | PARTIAL | D2,D3,B2,H1 | Trace exact local review/Android approval, live grant and capability checks across move/trash/date/burst. D10 exact consent and journal separation in repair paths; real candidate execution pending. O: real selected-only grants and live OS modal revocation verified in native lanes. |
| SE-04 | PARTIAL | D1,D2,B3 | Launcher is exported, service and receiver private; inspect all launcher intents, runtime grants and merged component inventory. |
| SE-05 | PARTIAL | D2,D3,H1 | Bounded configuration and SVG parsing, canonical URI and filename policies; complete malicious-input coverage. J: XMP parser bounded input/events/depth and rejects DTD/entity refs; Android malformed input tests pending. |
| SE-06 | PARTIAL | D1,D2,H1 | Backup exclusions and local data; check export/share/notification/log access and all data classes. |
| SE-07 | NE | B1,B3 | README documents private signing secrets; no complete current/history secret scan or key-access audit in this session. |
| SE-08 | NA | D1,B3 | App runtime has no Internet permission; no application TLS endpoint. Build-time model integrity belongs to SE-14; reconsider if runtime networking introduced. |
| SE-09 | NA | D1,B3 | No application runtime TLS endpoint to pin. |
| SE-10 | PARTIAL | D2,B2,H1 | Android permission and one-shot consent are relevant authorization, not a reason to add accounts; complete all mutation paths. |
| SE-11 | PARTIAL | D2,D3 | SHA-256 used for identity/integrity; inspect remaining crypto uses and storage threat model; no invented encryption requirement. |
| SE-12 | PARTIAL | D1,B3,H1 | Cloud/device-transfer exclusions verified in signed manifest; check all logs, notifications and diagnostic payloads. |
| SE-13 | PARTIAL | D1 | Version pins and protobuf security constraint exist; resolve dependency graph and check current applicable advisories, including build tools. D7: direct versions and build constraints independently reviewed; full resolved graph/current advisory evidence pending. D9: bounded upstream SVG/protobuf/MediaPipe risk triage; complete resolved SBOM and applicable advisories pending. K-CI-01 requests actual resolved debug/release and app build graph in consolidated hosted lane; advisory closure pending. Q: actual #300 resolved graph exposed affected Guava 27.0.1-android; G-SEC-02 minimum fixed constraint implemented, actual resolution/compatibility pending. T2 actual debug/release Guava 33.8.0-android and protobuf 4.27.5, scoped G-SEC-02 runtime validation passed; complete advisory/build-input assessment open. U3: build-only Guava 33.4.0-jre, commons-lang3 3.16.0, jose4j 0.9.5, jdom2 2.0.6 match published affected ranges; risk/reachability triage open, not APK runtime findings. |
| SE-14 | PARTIAL | D1,B3,A2-SEC-01,G-SEC-01 | Mutable first-level Actions references identified; exact previously executed SHAs pinned in candidate. Verify new workflow and remaining build provenance/signing controls. T1 pinned actions actual #301 integrated execution PASS; final provenance/signing open. |
| SE-15 | PARTIAL | B3,D1 | Signed/merged/unsigned release manifests nondebug and backup checks PASS; complete actual release diagnostics/fixture exclusion review. |
| SE-16 | PASS | D1,D7,TM-07,H | Optional anti-tamper/obfuscation non-adoption justified for offline signed local app; separate authority and signing criteria remain open. |
| SE-17 | PARTIAL | B1 | No tracked SECURITY.md in baseline tree; private reporting route, policy and actual triage process not established. Absence of filename alone is not a defect. U3: real advisory triage, issue evidence and mitigation process demonstrated by SEC-01/02 and U3. Owner/private reporting route and complete policy remain unverified. |
| SE-18 | PARTIAL | D1,H1 | README documents local/offline and optional special access; reconcile actual processing and applicable distribution/privacy disclosures. |
| SE-19 | PARTIAL | B3 | Actual pinned signer and signed upgrade pass, API asset digest matches; key access controls not independently audited. |
| PF-01 | PARTIAL | D3,H1,B4 | IO dispatcher and cancellation evidence; trace every UI-critical call and measure main-thread stalls. |
| PF-02 | PARTIAL | B4 | 49-row fixture timings and PSS baseline verified; define representative size/API/density budgets and measurement variance before optimizing. T-PF-01 actual #301 scan/move timing increase vs B4, independent hosted runners; controlled comparison open. U2: exact unchanged A05 fixture in six earlier successful marker-bearing runs (#293/294/296/298/299/300), median scan 4–29ms, verified move 75–303ms; #301 outlier. Same emulator executable version, whole build/native phase slower too; causal A/B open. |
| PF-03 | PARTIAL | B2,V1 | Cold-launch and endpoint captures exist; assess time to first frame versus readiness and low transient contrast separately. |
| PF-04 | PARTIAL | B2,V1,H1 | Motion calibration and native release pass; obtain comparable frame-timing/jank data across actual critical journeys. |
| PF-05 | PARTIAL | D3,B4,H1 | Bounded SVG/preview dimensions, raster cache, stream digest and measured PSS; review all caches and large/invalid inputs. D8/H-TEST-01: exact-blob crop geometry 34616 calls PASS; real decoder memory/large media still pending. |
| PF-06 | PARTIAL | D3,B4,H1 | Bounded analysis and small-gallery fixture; larger collection complexity, I/O and worst-case timings still need evidence. I-TEST-01 exact radius oracle 16000 and vector checks 2000 PASS; large-gallery actual resource/recall measurements remain open. T-PF-01 actual small fixture regression signal, no causal or large-library claim. U2: no baseline-to-candidate changes to MediaCatalog, MediaOperations, AppDatabase or benchmark test; independent runner variation and dependency effect cannot be separated from available measurements. |
| PF-07 | PARTIAL | D4,H1 | Inspect complete Compose state/recomposition and measurement paths; no speculative stability annotation or rewrites. |
| PF-08 | NE | D1,D3 | Background service/cancellation evidence exists but representative energy/wakeup measurements not established. |
| PF-09 | PASS | B3,D7,H | Optional R8/profile non-adoption proportionately justified; no quantified optimization benefit and no optimized-release claim; revisit on measured bottleneck. |
| PF-10 | NE | D1,H1 | Offline/privacy constraints intentional; no field telemetry requirement by default; determine useful privacy-preserving evidence. |
| QA-01 | PARTIAL | B2,B3,H1 | 218 JVM, 74 regular native and repair/recovery lanes verified; cross-check coverage by risk/invariant and test definitions. |
| QA-02 | PARTIAL | B2,H1 | Core/DAO tests exist; inspect all behavior and failure assertions against applicable criteria. H/I exact-blob isolated math/policy probes PASS; complete integrated suite and remaining owners pending. J-TEST-01 isolated exact-blob Kotlin 89140 cases; app suite not executed. N: exact candidate JVM 218/218 PASS with inventory integrity; native integrated pending. |
| QA-03 | PARTIAL | B2,B3,H1 | Actual provider and Room boundaries exercised; check remaining API/permission/import/upgrade combinations. |
| QA-04 | PARTIAL | B2,V1,H1 | Native journey evidence and all prior chains exist; independently reconcile every route/state and test method identity. |
| QA-05 | PARTIAL | B2,H1 | Exact test inventory, motion qualification and bounded recovery; verify deterministic concurrency/time assertions and retries. |
| QA-06 | PARTIAL | B2,H1 | A05/A09/A10/A11 regression markers pass; map all historical actionable defects and current sibling paths. |
| QA-07 | PASS | B2,B3,H1,G-SEC-01 | Prior exact-source CI gates PASS; current immutable action-reference correction needs candidate validation before closure. D7: isolated exact-blob Burst checks PASS, 1265; integrated candidate gate remains pending. D9 exact delta and existing test identities reconciled, local full preflight unavailable; actual hosted gates pending. N: candidate compile/lint/manifest/signatures/JVM and two native jobs PASS; all mandatory jobs not complete. T1 exact #301 all nine required jobs and inventories PASS; final release gate still pending. U1: PASS for this criterion only. #301 exact candidate hosted compile/lint/manifest, six gate regression test cases in successful compact evidence step, complete JVM/native inventory and fail-closed source-bound release guard reviewed. Not release approval. |
| QA-08 | PARTIAL | B3,B2 | Actual signed install and upgrade on Android37.2; broader supported-version and representative configurations not closed. |
| QA-09 | PARTIAL | B3,H1 | Current release is GitHub APK distribution, not established Play publication. Check applicable channel rules; do not impose Play-only rules by default. |
| UX-01 | PARTIAL | H1,V1 | Approved user decisions and photo-first flows exist; independently assess all actual tasks and states. |
| UX-02 | PARTIAL | V1,H1 | Home, Sort and Review inspected in current session; complete all screens and contextual primary-action hierarchy. |
| UX-03 | PARTIAL | V1,H1 | English app copy is intentional; assess terminology across all dialogs, receipts and failure states. D6: confirmed Burst result wording defect, G-UX-02 pending approval. G-UX-02 source implemented and isolated checks PASS; native wording/layout evidence pending. N: actual new Burst result wording matches approved intent; remaining integrated checks pending. T1 G-UX-02 approved wording confirmed in current actual dialog/snackbar and native tests; broader terminology audit open. |
| UX-04 | PARTIAL | V1,D4,H1 | Visible navigation/controls and gesture semantic actions exist; verify discovery of all alternate actions without tutorial assumptions. |
| UX-05 | PARTIAL | V1,H1,B2 | Existing journey tests and previous workflow matrix; assess interaction cost, not just functional success. |
| UX-06 | NE | V1,H1 | Need complete first-use and denied/limited-state usability assessment; no automatic onboarding proposal. |
| UX-07 | PARTIAL | D2,B2,H1 | Explicit exact consent and review; inspect all app and native explanation/cancel/deny states. |
| VI-01 | PARTIAL | D1,V1 | Shared Material3 theme roles verified in source, five relevant actual frames; all components and modes still need review. |
| VI-02 | PARTIAL | D1,V1 | Semantic error/Keep/storage roles; inspect actual composited color and state cues on all surfaces. J-COLOR-01: 96 declared theme combinations pass 4.5:1; no runtime compositing claim. |
| VI-03 | PARTIAL | V1,H1 | Observed typography hierarchy; measure actual rendered contrast and scaling across all states. |
| VI-04 | PARTIAL | V1,H1 | Observed coherent Home/Sort/Review spacing; complete all screens, long labels and adaptive variants. |
| VI-05 | PARTIAL | D4,V1 | Material and custom Compose controls; verify parity of feedback and semantics for all custom controls. |
| VI-06 | PARTIAL | V1,D2,H1 | Pending trash selection and review observed; distinguish local queue versus physical action across all routes. |
| VI-07 | PARTIAL | D1,V1 | Central shapes and surfaces; inspect actual elevation, dividers and component exceptions. |
| VI-08 | PARTIAL | V1,D4 | Icon labels visible/semantic in inspected code; complete ambiguity, recognition and focus checks. |
| VI-09 | PARTIAL | D1,V1,B2 | Light/dark/System supported; Home light/dark directly viewed; complete dialogs/system bars/recreation and all state variants. |
| VI-10 | NA | D1,H1 | Fixed approved violet identity, no dynamic-color requirement; assess contrast under VI-02/AC-02 rather than force adoption. |
| VI-11 | PARTIAL | V1,D3,B2 | Neutral photo stage, bounded preview, actual viewport gates; review all image/video/error states and asset rendering. T1 actual matched viewport, photo/video and error cases viewed; no new material visual regression. |
| IN-01 | PARTIAL | D4,V1,B2 | Motion/native evidence and feedback controls exist; complete response, cancellation and repeated-input review. |
| IN-02 | PARTIAL | D4,V1 | Selection/focus semantics and visual affordances present in inspected owners; evaluate all interactive states. J-TEST-01: pair policy cases PASS; actual pointer/focus/scroll acceptance remains pending. |
| IN-03 | PARTIAL | D2,V1,H1 | Unknown/failure distinct in Room and provider; complete actual loading/empty/error/success states. D6: confirmed Burst outcome partition defect, G-UX-02 pending approval. G-UX-02 isolated outcome partition checks PASS; native verification pending. I direct comparison stage/Review availability source inspected; candidate UI checks pending. N: G-UX-02 actual Burst denial dialog/snackbar accurate; native subset/all/stop/deny PASS; integrated gate pending. T1 G-UX-02 scoped native/visual PASS; broader criterion remains open. |
| IN-04 | PARTIAL | D2,B2,H1 | Exact identity, no swipe mutation, review and platform consent; complete all destructive and local correction actions. |
| IN-05 | PARTIAL | V1,H1 | Photo sheet and review captured; inspect all dialogs, snackbars, messages, progress and focus. |
| IN-06 | PARTIAL | D2,B2,H1 | Recovery and receipts pass previous gates; evaluate whether every error is actionable and understandable. D6: explicit native denial reason missing for Burst; G-UX-02 pending approval. G-UX-02 explicit native denial source implemented; actual native evidence pending. N: real native denial unchanged/no journal and correct explicit feedback verified. T1 actual corrected Burst denial and exact result counts verified. |
| IN-07 | PARTIAL | H1,V1 | Existing route map known; complete navigation and cross-route context review. |
| IN-08 | PARTIAL | D4,H1,B2 | Existing restoration and back contracts; inspect all back/up, modal and external-return cases. |
| IN-09 | PARTIAL | H1,B2 | Predictive back documented; verify actual current platform interactions and edge gestures across routes. |
| IN-10 | PARTIAL | B2,V1,D4 | Native calibration and release, actual launch frames; preserve intentional no-crossfade A/B and direct gesture. D8/H-TEST-02: 64080 isolated policy samples PASS; actual candidate gesture/frame verification pending. |
| IN-11 | PARTIAL | H1,D4 | Existing haptic choices documented; inspect triggers, cancellation, system settings and repetitive actions. |
| IN-12 | PARTIAL | D1,B2,H1 | Scoped/special grants and recovery evidence; inspect all permission entry points and actual explanations. J-TEST-01: activity-local visit tokens invalidated on access or relevant route changes; actual native consent still pending. O: actual selected-media and revoke/regrant stages PASS; full criterion reconciliation pending. |
| IN-13 | PARTIAL | V1,D4 | Photo-first layout and frequent controls observed; assess reach, touch geometry, keyboard and landscape. |
| AC-01 | PARTIAL | D4,H1 | 48dp targets documented; prior calendar 42dp rows not automatically a failure; measure actual hit rectangles including spacing. |
| AC-02 | PARTIAL | V1,H1 | Known V237-01 low transient launch system-bar contrast reconfirmed visually; composited text contrast sweep and causal ownership still open. J-COLOR-01: opaque theme roles/surfaces pass static ratios; V237-01 and actual rendered contrast still open. O: reviewed 16 further actual frames; not quantitative rendered contrast evidence. T1 all 329 actual captures viewed; V237-01 transient contrast remains, not quantitative audit. |
| AC-03 | PARTIAL | V1,D1 | Semantic colors and visible selection; verify state indicators, borders and chart legends independently of color. |
| AC-04 | PARTIAL | B2,D4 | Large-text viewport lane passed; full font-scale and clipping review beyond sort viewports remains. T1 current standard/1.3x viewport matched cases PASS, broader accessibility open. |
| AC-05 | PARTIAL | D4 | Content descriptions, state descriptions, custom actions present; full semantics tree and duplicate-name audit pending. U4: complete FolderPicker/preview/review gesture owner source read; state descriptions and custom action ownership reviewed, actual focus/service verification still open. |
| AC-06 | NE | D4 | Need actual focus traversal and screen-reader reading order through every critical modal and screen. |
| AC-07 | NE | D4 | Keyboard A/B handling exists; need focus visibility and obstruction checks throughout. |
| AC-08 | PARTIAL | D4 | Custom accessibility actions for pair reorder, swipe left/right/next/previous, zoom and A/B are present; execute alternate-input journeys. |
| AC-09 | PARTIAL | D4,H1 | Polite live regions present in MainActivity; verify dynamic changes, progress and errors with actual accessibility service. |
| AC-10 | PARTIAL | B2,V1,H1 | Motion lane and reduced-motion captures exist; verify system animation-disabled paths and flash risks across all motion. |
| AC-11 | NE | H1 | Need full editor/import/date-input error and focus validation. |
| AC-12 | NE | B2,D4 | Native UI tests are not equivalent to complete TalkBack, keyboard and automated accessibility check. |
| AD-01 | PARTIAL | B2,V1 | Actual standard/large-font portrait/landscape/square sort viewport evidence; all other routes remain to be independently reviewed. D6: all 96 historical viewport captures independently inspected; fresh adaptive/accessibility validation remains pending. T1 all 96 current run matched viewport captures viewed, both profiles PASS; other contexts remain open. |
| AD-02 | PARTIAL | D4,B2 | BoxWithConstraints and font-scale branches observed; inspect all layout width and window assumptions. |
| AD-03 | NE | B2 | Large font and aspect tests do not establish large-window/tablet productivity; no automatic extra pane. |
| AD-04 | PARTIAL | H1,D4 | Existing routes preserve identity; inspect responsive navigation in all actual supported window sizes. |
| AD-05 | PARTIAL | D1,D4,B2,V1 | Edge/insets and matched viewports pass previous gates; known transient launcher handoff and all modal states still need review. |
| AD-06 | PARTIAL | B2,H1 | Recreation and restored-route evidence; verify all adaptive context changes, process death and selection invariants. |
| AD-07 | PARTIAL | D4 | Keyboard and semantic alternatives found; exercise actual keyboard/D-pad/other supported input journeys. |
| AD-08 | NE | B1 | Special foldable/stylus features optional; evaluate real supported needs and compatibility, not mandatory additions. |
| AD-09 | PARTIAL | D1,H1,V1 | Approved English UI and real folder names; preserve policy while checking locale-sensitive dates/numbers, mixed bidi, RTL and overflow. |
| AD-10 | PARTIAL | B2,V1 | Two densities/font profiles and three aspects in existing viewport tests; expand independent review to all routes, not just photo viewport. |
| UV-01 | NE | H1,V1 | Need independent task-based walkthrough of every actual workflow and meaningful usability outcomes. |
| UV-02 | PARTIAL | B2,D4,V1 | Existing 74 native tests and 329 recorded frames; full semantic, interaction and visual criterion reconciliation still open. |
| UV-03 | PARTIAL | B4,B2 | Existing fixture and motion evidence; define and measure perceived action-to-feedback latency per critical task. |

## Findings, gaps and approvals

### V237-01 — existing low transient launch/system-bar contrast (not a new defect ID)
- Related standards: AC-02, AC-03, AD-05, IN-10, PF-03. Actual historical motion job above; displayed SPC_LAUNCH_BRAND_OPENING (light status strip with pale icons) and M06_LAUNCH_HOME_EARLY (very light entering content/white navigation pill), then settled Home appears normal. Prior AUDIT.md explicitly records this low residual; do not claim new numeric contrast measurement from compressed frames. Reproduce in a disposable emulator with exact signed baseline and actual launch sequence; test theme and reduced motion.
- Impact: short-lived readability degradation during OS/app handoff; low severity inherited from previous documented finding, current qualitative evidence supports persistence. Root cause not independently established: distinguish Android launcher transition and app window/system-bar animation ownership. No evidence of persistent contrast regression or media-safety effect. Do not change platform-owned bars or established splash motion without causal proof.
- Minimum potential correction only after ownership/actual contrast verified; preserve startup, theme, native handoff and gesture cadence. If a credible visual change is proposed, assign a group ID, provide numbered actual before/after mockup(s) with matching frames and obtain explicit owner approval. No group or mockup currently approved or required because no specific corrective design is established. Do not count as resolved.

### Evidence gaps — not confirmed product defects
- E-01: no fresh complete source and workflow review against all 122 criteria; B1/H1 allow exact-source reuse but D1–D4 are only partial direct independent checks.
- E-02: no current independent inspection of all 329 actual images or all user journeys, focus and screen-reader behavior; capture inventory is complete but visual audit is not.
- E-03: performance data on 49 synthetic rows is not a representative large-gallery, sustained resource, frame timing or startup latency baseline; define fixture sizes and budgets before comparing optimizations.
- E-04: current dependency advisory graph, secrets exposure and vulnerability-reporting process, API30–37 support mapping and current applicable policy evidence not fully reconciled. No arbitrary updates or new permission changes.
- E-05: this session cannot perform local clone (DNS failure), Android SDK/adb/emulator absent; local Git working tree inaccessible. The GitHub connector can inspect remote source and prior CI; no new tests or mutation executed. Follow consolidated final-batch policy; do not dispatch incremental CI just to fill documentation gaps.

No new substantiated critical/high/medium product defect or proportionate safe source correction established in the inspected scope; this is not a whole-app defect-free claim. No proposed UI/UX group, permission/physical mutation group or major intervention is approved. No photos accessed or changed; only synthetic historical CI evidence inspected. Preserve existing behavior and source. No need for the owner to perform intermediate QA.

## Next checkpoint and completion gates

1. Complete independent criterion × feature/state/owner source review using exact revision; retain H1 evidence only where scope and identity match. Review all production Kotlin and resource/config owners and all relevant test definitions; identify actual gap/defect, severity, causal chain and minimal change.
2. Complete visual and accessibility review of all actual current candidate frames and workflows; compare existing design decisions, do not redesign by default. Quantify performance/compatibility evidence gaps using isolated fixtures. Do not use real photos.
3. Group confirmed findings by purpose/dependency and risk; require explicit approval for visual/meaningful UX, high-risk media/data/permission or significant intervention, including revised mockups. Autonomous independent safe corrections only. Every group records exact acceptance criteria, tests, results and independent commit where feasible.
4. Per group perform re-audit, code review, compile, lint, relevant unit/integration/UI/regression checks and compare baseline; no unexecuted test PASS. Respect existing batched CI policy and run preflight before an intentional integrated dispatch. Pre-existing unrelated failures recorded separately; dependent groups wait. If tool limits preclude local validation, keep group open.
5. Final exhaustive audit of interaction/regression/exception/approval/evidence matrix, all required checks; only then close new audit. No version increment, release branch dispatch or signed APK publication merely for documentation. Preserve prior immutable release and its original directives.

## 2026-12-29 — A2 checkpoint B: independent platform/security review and G-SEC-01 source correction

**A2 remains OPEN; 1/5 audit milestones complete. G-SEC-01 is SOURCE IMPLEMENTED, VALIDATION PENDING.** This is a narrow infrastructure hardening change, not an Android feature change, new release, or completed correction group. The approved independent safe-work scope permits a substitution of already executed identical action commits. No permissions, keys, secrets, workflow triggers, jobs, test assertions, app/dependency version, APK or UX changed. No user approval sought for this nonbehavioral substitution. No dependent release work can proceed. Set active audit/release directives to PENDING; retain original historical #299/#31 verification below and in A1. Do not overwrite or rebuild signed v0.1.26.

### A2-SEC-01 — mutable first-level Actions dependencies in the signed-release trust chain

- Standard: SE-14 (also SE-13, QA-07). Severity Medium; confidence high in source condition; no evidence of compromise or stolen keys. Impact: future run can resolve a different action under the same mutable major version tag, especially consequential for the job producing the signed release. Root cause: first-level action references specified major tags, unlike immutable action revisions. Current release job deliberately has contents:write; signing secrets are scoped to signing/configuration steps; checkout persist-credentials:false. These existing protections are valuable, not sufficient to make a moving action reference immutable.
- Evidence: baseline `22309d62761386a25e1c483dcf8537b75aef134e` .github/workflows/build-apk.yml, screenshots.yml, repair-probe.yml, all first-level external uses. [GitHub secure use guidance](https://docs.github.com/en/actions/reference/security/secure-use) recommends full-length SHA pinning. [CI #299](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233) all nine active job logs plus [build #31](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51178015028/job/158064829844) show identical exact Download action repository SHA records for all four repositories. Retrieved each commit and action.yml from its upstream repository, verified returned SHA and action metadata:
- `actions/checkout@v4` → `actions/checkout@11d5960a326750d5838078e36cf38b85af677262`
- `actions/setup-java@v4` → `actions/setup-java@cf277c60eb25467037889841efdb72551f06f6c3`
- `gradle/actions/setup-gradle@v4` → `gradle/actions/setup-gradle@ed408507eac070d1f99cc633dbcf757c94c7933a`
- `reactivecircus/android-emulator-runner@v2` → `reactivecircus/android-emulator-runner@a421e43855164a8197daf9d8d40fe71c6996bb0d`
- Correction group **G-SEC-01**: replace only the 15 first-level external references in the three workflows. No upgrades, no modification of shared in-repo workflow reference, no change of commands/inputs/jobs/permissions/cache settings. Reversible single commit; no new dependencies. Node20 metadata in the first three pinned action implementations and setup-java v4's upstream deprecation message were observed. This fix does not claim a supported-version upgrade, ongoing absence of vulnerabilities, nested/runtime artifact integrity or immutable hosted-runner image. Investigate supported compatible action versions as a separate evidence-based maintenance decision; do not combine migration with this exact-code pin. Existing #299/#31 success is evidence of prior execution of the chosen revisions, not a new successful run.
- Actual precommit checks: extracted ALL `uses:` directives from complete workflow text, rejected unknown external refs, verified each selected SHA is 40 lowercase hex chars, exact expected order/count of new action refs, reversible substitution recovers complete original file byte-for-byte (in connector UTF-8 text), local workflow unchanged.
- .github/workflows/build-apk.yml: 4 external refs pinned, 0 local refs unchanged; reverse-equivalence PASS.
- .github/workflows/screenshots.yml: 4 external refs pinned, 1 local refs unchanged; reverse-equivalence PASS.
- .github/workflows/repair-probe.yml: 7 external refs pinned, 0 local refs unchanged; reverse-equivalence PASS.
- Acceptance: postcommit compare complete Git trees and ref readback; validate full YAML and actionlint when available; repeat exact pinned preflight and mandatory integrated compile/lint/host/native/test/visual/regression gates using disposable synthetic fixtures at final approved candidate. Verify setup/download of all chosen actions and no new gate/permission/manifest/source drift. Signed workflow is independently verified only at authorized final release gate, not by premature signing or release. Local git fetch failed DNS and no Android SDK/Gradle/emulator; actual workflow parse/actionlint/build/lint/unit/integration/UI/regression after edit NOT_RUN. Group remains pending, no dependency unblocked by historical test reuse.

### A2 — source and standards reconciliation (additional evidence ledger D5, P1)

Recomputed SHA256 of all three original research files locally; exactly match A1. Read exact 122 linked IDs/acceptance statements; no ID changes. No app repository clone (DNS failure confirmed), no adb/Gradle or emulator. Review only source and baseline evidence; do not claim new runtime checks.

- **D5.1 — module and build ownership (AR-08):** complete settings.gradle.kts, root build.gradle.kts, gradle.properties, m06fixture/build.gradle.kts and app dependency declarations read. Only app and isolated disposable fixture Android applications, no project dependency edges between them; no reason for mandatory library/module fragmentation. Fixed repo allowlist google()/mavenCentral(), plugin portal for plugins, explicit pins, Kotlin official style. Close AR-08 PASS on actual module scope (no performance claim); retain AR-01–07 partial until complete intra-app ownership review.
- **D5.2 — application IPC and grant boundaries (SE-03/04/06/12, IN-12):** manifest source only exported app-owned MainActivity, launcher filter only. Full MainActivity incoming intent occurrence extraction: line 112 ACTION_MAIN/CATEGORY_LAUNCHER gates presentation, not media authorization; 1024/1123–1124 repair callback parameters are native consent results, not exported caller inputs. Debug ConsentProbeActivity nonexported, fixture query debug only. Reviewed complete MediaBatchRuntime: 36–45 reservation, 94–125 explicit private service, ClipData exact URI set, in-memory token consumed once; complete MediaBatchService 142–171 rejects missing authorization, 179–196 matches durable fingerprints before operation; OperationNotification 184–215 explicit private immutable per-token receiver. PhotoInfoSheet 216–232 external viewer read-only explicit grant with chooser, no write. Sort 2143–2181, AlbumPreview 222–226, GalleryPhotoPreview 99–102, PhotoWidgets 542 only render info/preview for current approved view identities. Do not infer synchronous fresh provider proof at the instant of every external read; remaining full review and merged dependency component export inventory open. Existing release manifest verifier 26–96 checks app ID/debug/permissions/fixture, not exhaustive exported third-party inventory; do not overclaim SE-04 PASS. No high-risk media change.
- **D5.3 — config and vector untrusted input (SE-05/06, RE-04/10, PF-05):** complete OrganizerConfig 35–151, ConfigTransferDialog 40–179 & 182–235, PreviewDecoders 26–306 reviewed. SAF explicit import/export picker result, bounded 1MiB/8KiB read, strict UTF8 decoder, no-progress and cancellation checks, iterative strict JSON depth 16/duplicate keys/types and per-category cap, review token and additive merge, export round-trip validation and truthful incomplete-document warning. Export paths/aliases can themselves reveal user information; disclosed scope and user-selected document, no media/queue/credentials; do not claim anonymous data. SVG/GZIP caps both stages 8MiB, XML rejects declarations/scripts/external refs, node/depth/ref/raster budgets and cycle detection, parser entity expansion disabled, static offline renderer, cleanup on throw; native raster decode and retriever scaled frame/release. These boundaries show real controls; malicious media stress/caller/resource and full merge verification still open, not full SE-05 PASS.
- **D5.4 — background and notifications (RE-08/10, PF-08, IN-01/03/06/12, SE-12):** complete MediaBatchService and OperationNotification reviewed: explicit accepted activity consent, dataSync type declared; START_NOT_STICKY, timeout 255–259 cancels/removes foreground/stops service, durable journal on interruption; ordinary delayed operation notifications 155–175, main-confined tokens, final cleanup; progress throttle 1s, no unbounded polling during idle; private visibility, fixed aggregate batch/status/class logs. Actual API35 forced timeout and representative energy/wakeup data still NOT_RUN; no blanket claim that all notification text is nonsensitive.
- **D5.5 — custom interaction scope (AC-01/05/08/11, AD-03, IN-02/10/11/13):** complete ReviewRangeSelection, CompactControls, CalendarRangeDialog read; grid uses 3 columns <600dp, adapts 4–8 larger, range rebased on initial selection, scroll not consumed before long press, active edge scroll and cleanup; native accessible menu items retained and scan actions min48dp. Calendar day grid source 160–180 uses 42dp rows, 2dp pad and semantics selected/full ISO date; actual effective target size and overlap NOT_MEASURED. No assertion that all small targets fail or that Compose expansion cures crowded controls; assess native hit rectangles and alternate access before proposing any UI change. No mockups because no new verified visual correction design.
- **P1 — current platform/distribution and advisory verification:** official Android [API34](https://developer.android.com/about/versions/14/behavior-changes-14), [API35](https://developer.android.com/about/versions/15/behavior-changes-15), [API36](https://developer.android.com/about/versions/16/behavior-changes-16), [API37 target](https://developer.android.com/about/versions/17/behavior-changes-17), [API37 all-app changes](https://developer.android.com/about/versions/17/behavior-changes-all), checked 2026-12-29. API34 FGS type and runtime permission separate; API35 dataSync six-hour timeout (existing callback source, force-timeout evidence pending); API36 edge-to-edge and predictive back (MainActivity 131/832 existing supported APIs), API37 sw>=600dp resize/orientation opt-out gone (tablet/window testing needed, not automatic new navigation panes); API37 memory-limiter means bounded memory tests especially relevant; native dynamic-load read-only rule where System.load used (app direct native loading not established; verify bundled library/runtime separately); API37 background audio restriction (video lifecycle owner must be checked, no background audio requirement). Android17 system Content Capture policy is a relevant privacy decision for private photo workflows: some devices enable OS-mediated screen analysis, FLAG_SECURE can block it but also impacts screenshots/screen sharing/user experience. Offline app/network claim does not itself promise OS capture prevention. No observed disclosure, no automatic FLAG_SECURE addition, evaluate threat model/user needs before any UX/privacy change. No new platform compliance PASS based on docs alone.
- **P1 advisory:** [Protobuf upstream GHSA-735f-pc8j-v9w8](https://github.com/protocolbuffers/protobuf/security/advisories/GHSA-735f-pc8j-v9w8) lists 4.27.5 as fixed on 4.27 branch for CVE-2024-7254; app/build.gradle.kts pins this minimum (existing mitigation for that advisory only). Actual complete resolved SBOM, current transitive CVEs and provenance not independently reconstructed, SE-13 remains PARTIAL. No speculative SDK or dependency upgrade.
- **P1 distribution:** public GitHub APK verified, no Play distribution established. [Play All files access policy](https://support.google.com/googleplay/android-developer/answer/10467955) and [sensitive permissions policy](https://support.google.com/googleplay/android-developer/answer/16558241) impose extra declarations/review when distributing via Play. Do not remove owner-approved optional manager access solely to comply with a channel not currently in scope. Platform permission and user informed-choice checks still apply. SE-18/QA-09 remain PARTIAL. [GitHub reporting documentation](https://docs.github.com/en/code-security/how-tos/report-and-fix-vulnerabilities/report-privately) confirms SECURITY.md is not evidence that private reporting is enabled; no security settings changed or unverified reporting route promised.

### Handoff

New criterion closure AR-08 PASS; QA-07 returns PARTIAL for modified workflow candidate (previous exact release PASS preserved as historical evidence). Other affected IDs have added evidence but not promoted. Continue A2 complete owner/source and visual/accessibility matrix, risk/permission/API/large-gallery review, then close G-SEC-01 only with actual required checks. Preserve A1 known V237-01 and all historical evidence; do not change app or introduce a new release yet. No user action required. No new screenshots reviewed in this checkpoint.

## 2026-12-29 — A2 checkpoint C: independent visual review / G-UX-01 proposal

37 additional distinct actual WebP captures decoded and visually inspected from #299 (cumulative independent review: 47/329; not 329/329). Evidence is historical exact released product source, not a new candidate run. Jobs and fixture labels:

- [Primary job 157541079602](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/157541079602): M07_APPEARANCE_SETTINGS_LIGHT, M07_APPEARANCE_SETTINGS_DARK, M07_CONFIGURATION_BACKUP, M07_SETTINGS_ALL_FILES_ACCESS, M07_CONFIGURATION_IMPORT_REVIEW, M07_APPEARANCE_EDITOR_LIGHT, M07_APPEARANCE_EDITOR_DARK, M07_APPEARANCE_FOLDER_PICKER_LIGHT, M07_APPEARANCE_FOLDER_PICKER_DARK, M07_HOME_SINGLE, M07_EDITOR_SINGLE, M07_PAIR_REMOVE_CONFIRMATION, M07_PAIR_REMOVE_ORPHAN_HOME, M07_HOME_REORDERED_PAIRS, M07_HOME_LONG_NAME, M07_HOME_POPULATED, M07_HOME_STORAGE_EXPANDED, M07_HOME_LIVE_COVERS, M07_HOME_COVER_CLEARED, M07_OPERATION_HISTORY_LIST, M07_OPERATION_HISTORY_EXPANDED, M07_DATE_MONTH_PICKER, M07_DATE_RANGE_PICKER (23).
- Job 157541080405: M06_DENIED, M06_LIMITED, M06_FULL, M07_EDITOR, M07_SETTINGS (5).
- Job 157541080310: M07_SETTINGS_EXCLUSIONS, M07_SETTINGS_EXCLUSION_TREE, M07_EXCLUSION_PICKER_TREE, M07_FOLDER_PICKER_SETTINGS, M07_FOLDER_PICKER_EDITOR, M07_EDITOR_POPULATED_LONG, M07_EDITOR_DUPLICATE_DISABLED, M07_EDITOR_EXCLUDED_SOURCE, M07_HOME_STORAGE (9).

Observed strengths to retain: explicit optional All files access explanation and selected-only conflict, separate photo/video access, denial-state access to saved settings/pending work; fixed light/dark theme with selected indicator; backup scope/preview/cancel; single/pair exact destination identity and remove-pair confirmation preserving queued media; disabled duplicate Save and excluded-source state with text, long path wrapping; destination versus exclusion folder scope explanation, hierarchy and exclusion states with icon/text not color only; accessible storage counts and live cover clearing; history checked/verified/interrupted distinctions; calendar range/month apply/cancel and disabled future dates. Compressed captures are not quantitative contrast, hit-target or accessibility-tree proof; 42dp calendar row source remains an actual effective touch-target measurement question, not an inferred failure. Existing V237-01 remains historical known issue. No speculative redesign or broader criterion PASS.

### A2-UX-01 / G-UX-01 — redundant canonical paths in exclusion folder search (LOW, confirmed, approval pending)

Actual M07_EXCLUSION_PICKER_TREE (job 157541080310, 2026-12-22 10:12:41 UTC, WebP 19340 bytes, 420x933, synthetic fixture) shows the same full path on two consecutive lines for each matching child folder. Nested path wraps twice. Source at released candidate unchanged in `app/src/main/java/com/marios/swipephotocleaner/ui/FolderPicker.kt:217–221`: exclusions + nonblank search + depth > 0 + no alias selects path as primary, then unconditionally shows path as secondary because depth > 0. UX-02 / UX-03 / VI-04; UX-05 friction measurement and AC-05/06 actual semantics verification remain pending. No claim that TalkBack duplication was measured.

Proposal: derive the existing primary label once, display secondary canonical path only if current display condition is true AND primary differs from canonical path. Keep exact path once for identity, keep alias plus canonical path when distinct, preserve all counts, hierarchy, search matching, eligibility, state, keys, click behavior, exclusion semantics and existing styling. No unrelated grammar or new UI changes in this group. Numbered comparative [mockup 01](audit-mockups/01-G-UX-01-exclusion-folder-search.svg) is a self-contained SVG using actual synthetic WebP on the left and a pixel-crop reflow concept on the right, not a rendered implementation or exact final spacing. Browser rendering of the board itself has not been independently checked in this connector-only session. No product implementation until explicit approval.

Acceptance after approval: reproduce search with top-level, nested, aliased/unaliased, duplicate leaf names and long paths; one canonical path when equal to primary, alias + real path when different; unchanged include/exclude and selection state, light/dark, large font, small/large window, no clipped text or lost target, TalkBack names/state/focus, deterministic UI tests and targeted regression of exclusion search/tree and folder picker destination flows. Run required candidate gates, not historical substitution. Group status PROPOSED / approval pending. No Android tests executed; no CI/release dispatch. Existing 122-row statuses unchanged; A2 still OPEN; remaining 282 historical captures plus unresolved source, semantics, platform, performance and dependency evidence. G-SEC-01 remains source implemented / validation pending.

## 2026-12-29 — A2 checkpoint D: full historical visual inventory and Burst result finding

**A2 remains OPEN; 1/5 audit milestones, Phase 1/4.** Independently inspected all 329 actual historical WebP captures from run [#299](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233) cumulatively (282 additional since C). This closes the visual inventory review only, not the current runtime/visual gates, accessibility audit or the 122-standard assessment. All captures use synthetic fixtures; historical source/release identity unchanged. Counts: primary [107](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541079602), extra [83](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541080310), permission [7](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541080405), date [9](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541080699), burst [9](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541080102), launch/motion [18](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541080087), standard viewport [48](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541080257), large-font viewport [48](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541080116). Viewport inventory is 48 matched v26/v27 cases (96 images), including two themes, two media modes, pair/Keep-Trash and three **media aspect ratios**; not 48 device orientations. Normal and 1.3x font cases preserve fit, corner markers, actions and established visual structure. Long labels ellipsize at larger font; exact semantic names and 200% font, RTL, independent adaptive window/keyboard/focus traversal remain to be verified. No new justified broad redesign, viewport or gesture change. Launch transitional contrast V237-01 remains known; fixture-only insets/overlays not promoted to product defects without actual route evidence.

Primary/extra captures: reviewed scope drafts, empty/deferred/classified distinctions, queue/Undo, locked selection, preconfirmation, Android consent denial, stale selection refusal, truthful partial move/trash feedback, notification counts, video controls, A/B identity and split/difference modes, light/dark, selection borders/checks on varied backgrounds, long names, expanded review grid and incomplete analysis. Preserve these behaviors. Date and burst captures: separate review/consent, selected-only changes, reason/provenance, stop and result, with exception below. Actual logs corroborate date selected=2 verified=2 exact=true selected_grants_only=true replay_refused=true, and review-change/user-stop 1 verified +1 not_run; FOREIGN_DATE_MAIN_UI denial_unchanged=true, peers_unchanged=2, journal_verified=2, recovery_gate=true, post_repair_rescan=true, relaunch_actual_dates=true. Burst subset/all verified selected only; FOREIGN_BURST_BATCH_PROBE bytes_dates_peers_preserved=true durable=true, FOREIGN_BURST_MAIN_UI denial_unchanged=true peers_unchanged=2 journal_verified=1 recovery_gate=true post_rename_no_group=true relaunch_separate_cards=3. External Samsung validation NOT_RUN and outside app/provider audit scope. Historical evidence only; no new Android invocation.

Additional direct source review (D6): core RepairMutationPolicy, RepairRecoveryPolicy, RepairExecutionPolicy, RepairInventoryIdentity, RepairTimestampEvidence, RepairBurstBatch, IndexRefreshPolicy; data RepairConsentLifecycle, RepairDescriptorTimestampWriter, RepairOperationHistory, RepairBurstOutcome, RepairDateBatchOutcome, DatabaseMigrations, StorageAccounting, StorageUsage, SimilarityCache, AnalysisLane; ui RepairActivityConsent, RepairVisitFence, BurstUngroupDialog, OperationHistoryPresentation. Targeted review of RepairConsentCoordinator, OrganizerViewModel, AppDatabase registration, DatabaseMigrationsTest and repair outcome checks. Repair guards verify fresh reviewed identity and durable intent, explicit native authority, bounded inventory/collisions, separate route/consent lifetimes, no auto replay/rollback. Legacy disabled index strategy/descriptor prototype must not be conflated with actual provider repair route. All 19 migration pairs 1→20 contiguous registered, no destructive fallback; historical v1 migration test definition verifies preserved rows via full chain; exact per-method historical log identities not independently available. Separate bounded similarity DB/cache, saturating/disjoint storage accounting, IO/Default cancellable aggregation, cancellable analysis lock. No new justified architecture or mutation changes. RE-07 remains PARTIAL. Research SHA256 checked against the three original files.

### A2-UX-02 / G-UX-02 — misleading Burst result classifications (MEDIUM, confirmed, approval pending)

Actual D24_BURST_DENIED screenshot shows generic "Burst ungroup stopped. Verified 0 of 1; unresolved 0, not started 1." both in result dialog and snackbar. The row itself accurately says "Not attempted." Root cause in data/RepairConsentCoordinator.kt:493–515: early native denial returns generic REFUSED stop, while the Date Repair coordinator has CONSENT_DENIED_OR_CANCELLED. OrganizerViewModel already distinguishes native denial in history. data/RepairBurstOutcome.kt (Git blob 31303ae0c3c05f7b8ddf02c1b3bafd9bf0335bd8) completionMessage computes notStarted=receipts.size-verified-unresolved, conflating actual REFUSED and UNCHANGED outcomes with null (not attempted). BurstUngroupDialog's per-item labels distinguish null from attempted nonverified. Existing RepairBurstOutcomeChecks encodes erroneous sum; do not treat historical PASS as proof of accurate messaging. Scope UX-03 / IN-03 / IN-06 / RE-03: inaccurate feedback after media-management action; no new evidence of lost bytes, unauthorized writes, consent bypass or replay.

New isolated local JVM reproduction (not app Gradle validation): copied exact Git blob of RepairBurstOutcome.kt; git hash-object verified above; enum RepairExecutionResult extracted unchanged from core/RepairExecutionPolicy.kt; compiled with local kotlinc-jvm 1.9.0/JRE21 and bundled kotlinx-coroutines-core-jvm.jar. Synthetic receipts with null + each of four enum values and ITEM_STOPPED. Observed individual REFUSED and UNCHANGED both report "not started 1"; mixed outcome prints "Burst ungroup stopped. Verified 1 of 5; unresolved 1, not started 3." Actual null=1. Assertions passed, reproducing the defect; this is not a correction test. No Android/media operations. Reproduction:
```kotlin
package com.marios.swipephotocleaner.data
import com.marios.swipephotocleaner.core.RepairExecutionResult
fun main() {
    val states = listOf(null) + RepairExecutionResult.entries
    val mixed = RepairBurstBatchResult(states.mapIndexed { i,s ->
        RepairBurstReceipt("synthetic:$i",s)
    }, RepairBurstStop.ITEM_STOPPED)
    println(mixed.completionMessage())
    check(mixed.completionMessage().contains("not started 3"))
}
```
Compile in temporary directory with exact production file, extracted enum and Probe.kt, using kotlinc -cp bundled-coroutines-jar -include-runtime -d probe.jar; run java -cp probe.jar:bundled-coroutines-jar com.marios.swipephotocleaner.data.ProbeKt.

Proposed narrow G-UX-02: explicit denial/cancellation reason and disjoint counts verified/refused/unchanged/unresolved/not attempted; accurate total conservation and distinguish user stop; omit zero categories where clear. Preserve success messaging, actual receipt states, allVerified, authorization, safety checks, physical operations, journal/history state and no new permissions. Reuse Date Repair's established terminology where appropriate, no new layout. [Mockup 02](audit-mockups/02-G-UX-02-burst-outcome.svg) overlays proposed copy on actual synthetic denial screenshot; approximate colors/typography, not actual Android output or browser-validated. The mixed case must correctly report 1 verified, 1 refused, 1 unchanged, 1 unresolved, 1 not attempted. Acceptance: focused tests for every outcome and mixed cases, zero/no-op/full success/denial/cancel/user-stop/stale state; update inaccurate assertions only, preserve all independent safety assertions, reconcile result dialog/snackbar/history, check light/dark, large font and accessibility semantics; candidate native denial and mixed/partial regression with synthetic peers/bytes/consent unchanged. Explicit owner approval required before any implementation. No approval inferred from "Continue". G-UX-01 remains pending. G-SEC-01 implemented source only, validation pending. Matrix overall remains PASS=1/PARTIAL=103/NE=14/NA=4/FAIL=0/NR=0/EX=0 (confirmed subcase failures tracked as open findings; PARTIAL applies to broader criteria). Two actionable medium groups block closure, plus low G-UX-01 and historical V237-01. No product code changed in D, no CI or release dispatched; no SDK/Gradle/emulator and checkout DNS still blocked. Continue outstanding source/criterion, dependency, accessibility and performance evidence without waiting for UI approval; prepare consolidated candidate verification after authorized fixes.

## 2026-12-29 — A2 checkpoint E / approved G-UX-01 implementation

Owner explicitly approved G-UX-01 and G-UX-02 on 2026-12-29. G-UX-01 source implemented: FolderPicker derives the unchanged primary label and suppresses a secondary path only when text is identical; exact identity, aliases, hierarchy, search, state, actions and styling retained. Existing native exclusion-tree test now requires the searched unaliased row to expose exactly one canonical path alongside its expected state. Static JS truth-table check 48/48 cases preserved primary and previous secondary condition except 24 identical-label cases; this is a source-policy model, not Kotlin/Compose execution. Native/Gradle tests NOT_RUN (no checkout, SDK, Gradle or emulator). No CI dispatch, version or release changes. G-UX-02 approved, implementation pending; G-SEC-01 source implemented, candidate validation pending. A2 remains OPEN, 1/5 audit milestones, Phase 1/4; matrix unchanged.

Approval supersedes the earlier proposal-only state for both UX groups. No new approval required for these two groups. Remaining G-UX-01 acceptance: candidate native capture, aliases/duplicate leaves, adaptive and actual accessibility verification; no closure until consolidated validation. Existing historical screenshots remain baseline only.

## 2026-12-29 — A2 checkpoint F / G-UX-02 approved implementation

G-UX-02 approved source implemented: explicit native permission denial/cancellation stop after the pending-request identity fence, preserving the original short-circuit and all subsequent guards; mutually exclusive verified/not attempted/refused/unchanged/unresolved receipt summary, unchanged successful message, existing user-stop distinction and truthful per-item labels. Fallback UI reason now matches existing history denial/interrupted semantics. Existing native denial/partial/user-stop expectations and Kotlin outcome checks updated; expected isolated case count 1265 (8 stop values × 156 sequences + 16 existing safety checks + 1 mixed five-state check). Existing native replay/peer/bytes/journal/consent assertions unchanged. History already partitions these states and records denial, so persistence unchanged. Source only; new Kotlin/Android checks NOT_RUN at this checkpoint, no CI dispatch or version/release changes. G-UX-01 and G-UX-02 source implemented, G-SEC-01 source implemented; all await candidate verification. A2 remains OPEN, 1/5 audit milestones, Phase 1/4; matrix unchanged.

Native case preserves stale request/replay REFUSED separately from actual active native denial. No new enum serialization of media operation state: history reason already uses the exact string. Need run available isolated Kotlin checks, source audit and consolidated native candidate acceptance. Do not equate approval or source commit with validated closure.

## 2026-12-29 — A2 checkpoint G: targeted executed validation and build supply chain

A2 checkpoint G: owner approval recorded for G-UX-01 and G-UX-02; both source corrections on main (1f71e73, 61a62b5), isolated exact-blob Burst outcome test 1265/1265 PASS with kotlinc-jvm 1.9.0/JRE21 and local coroutines jar, including unchanged safety assertions. G-UX-01 static 48-case policy model PASS; actual Compose/native checks NOT_RUN. Direct candidate build/dependency configuration and historical provisioning evidence reviewed; full resolved transitive graph/advisory review and actual candidate build/lint/native/runtime/visual evidence remain pending. No new actionable dependency defect substantiated; no library upgrade. G-SEC-01 source implemented/validation pending. All three groups remain open for validation. A2 OPEN, 1/5 audit milestones, Phase 1/4; matrix PASS=1/PARTIAL=103/NE=14/NA=4/FAIL=0/NR=0/EX=0. No new CI, version, APK or release. Local checkout DNS failure; Gradle/SDK/emulator unavailable. Continue remaining independent source, accessibility, dependency and performance coverage and exact-source pre-CI checklist before consolidated CI.

### Exact candidate JVM execution (G-UX-02 only)

Source commit `61a62b5a9c46cdee972e5bb3260cbf701d924054`. The temporary host copy of `RepairBurstOutcome.kt` verified by `git hash-object` = `5369ebf8328fa5c5cc32605c2ee99065ccce45d5`; exact `RepairBurstOutcomeChecks.kt` blob = `827f4c03462342863a6d3cf814e4e725bdec972a`. The unmodified enum declaration was extracted from `core/RepairExecutionPolicy.kt` (not the provider execution implementation). Host runner calls `runBlocking { val count = repairBurstOutcomeChecks(); check(count == 1265); println("BURST_OUTCOME_CHECKS_PASS=$count") }`. Actual command in temporary directory:

```sh
COR=/root/.sdkman/candidates/kotlin/current/lib/kotlinx-coroutines-core-jvm.jar
kotlinc RepairBurstOutcome.kt RepairBurstOutcomeChecks.kt Enum.kt Run.kt -cp "$COR" -include-runtime -d check.jar
java -cp "check.jar:$COR" com.marios.swipephotocleaner.data.RunKt
```

Actual compiler: kotlinc-jvm 1.9.0, JRE 21.0.12.1+1-1-deb13u1-Debian. Actual output `BURST_OUTCOME_CHECKS_PASS=1265`, exit 0. Counts: 8 stop reasons × 156 sequences of 0–3 receipts, a mixed five-state assertion and 16 original terminal proof safety checks. This is not the pinned AGP/Kotlin 2.4.21/Java17 Gradle suite, nor Android provider/consent execution. Existing connected test identities unchanged; native denial now expects the correct stop reason while stale/replayed requests still REFUSED; partial, user-stop and UI feedback assertions updated. No changed media write or journal protocol. Notification/dialog use the same result summary; history already partitions outcomes and records native denial. Full native/visual gates, including the folder test's merged accessible text, distinct aliases, duplicate leaves, large-font and adaptive layout, NOT_RUN.

### D7 — candidate dependency/build configuration and preflight

Exact candidate files reviewed: root and both module build.gradle.kts, settings.gradle.kts, gradle.properties, three workflows, CI_PREFLIGHT.md. Root AGP 9.5.0, Compose compiler plugin 2.4.21, KSP 2.3.14; CI Gradle 9.6.0 and Java17; compile API37 minor2/build tools37.0.0, min30/target37. Explicit Compose BOM 2026.11.01 (versionless Compose artifacts covered by BOM), Room 2.8.5, MediaPipe 1.1.0, AndroidSVG 1.4, coroutines Android 1.11.0, EXIF 1.4.2, protobuf-javalite minimum constraint 4.27.5, explicit test dependencies and Robolectric offline artifact. Repository management prevents project repository substitution; Google/Maven Central and plugin portal as appropriate. Model is a bounded build-time asset read with timeouts, exact size and SHA256 check, not a runtime download. All 15 external workflow uses are full SHAs from G-SEC-01; internal reusable workflow relative path retained. Prior #299 primary actual log (job 157541079602) confirms Gradle 9.6.0 provisioning, protobuf 4.27.5 artifact lookup and dependency-graph disabled. Historical provisioning is not fresh resolution. No tracked Gradle wrapper, lockfiles or dependency-verification metadata identified in exact Git tree; CI explicit Gradle distribution version and full action pins are existing choices. Absence of complete resolved dependency graph is evidence gap rather than proof of a vulnerable app, and does not justify speculative upgrades or changes to reproducibility policy. SE-13/14/15 and QA-07 remain PARTIAL. Need capture resolved candidate app runtime/build graph, current applicable advisories, and relevant provenance/manifest checks during consolidated validation; no claim graph or advisory clearance now.

Exact Git state before checkpoint: main `61a62b5a9c46cdee972e5bb3260cbf701d924054`; ci-emulator remains `893c098f9d0771592348ddc733e92386c19660f9`; ci-release remains `d98f6fa5a3955c31cdc43a7d232aa39bb642f3e0`; nine branches total, zero open PRs. Local git ls-remote failed DNS (could not resolve github.com); Gradle/adb/SDK unavailable. No complete checkout or full preflight possible here. No new version, release or workflow branch advance; existing immutable v0.1.26 unaffected. All prior proposal-only language is historical as of explicit owner approval, but validation remains mandatory. First unfinished checkpoint: finish A2 remaining independent source/criterion, dependency, accessibility and performance review, then A3/A4 according to existing pre-CI batching policy.

## 2026-12-29 — A2 checkpoint H: image/gesture policy, security threat map, source-owner inventory

**A2 OPEN — 1/5 audit milestones; Phase 1/4 (independent pre-CI audit).** All three original research SHA-256 digests rechecked against A1, identical. Candidate 52a7901e0700a349dffa1d152ebdb991f233f703; no production, test, workflow, signing, permissions, version or release changes in H. No real photos. G-SEC-01 and both approved UX corrections remain source implemented / candidate validation pending. Owner explicitly requested status/phase at every update; the existing AGENTS.md mandatory milestone/phase report is authoritative.

### D8 — direct source and critical path review

Full source text read in H: OriginalPhoto, PhotoDecodeGeometry, PhotoDifferenceReader, SimilarityCache, PreviewPresentation, AnalysisLane, MediaBatchRuntime, DecisionJournal, SortScope, SwipeGesturePolicy. Targeted relevant slices/references of PhotoWidgets, GalleryPhotoPreview, AlbumPreviewScreen, SimilarityScanner, MediaCatalog, MediaOperations, MainActivity, OrganizerViewModel, PhotoInfoSheet, ComparisonAnalysis, PreviewDecoders. Manifest, all backup-domain exclusions, connected_test_plan.py inspected. Full source text read is not full semantic/caller/runtime closure.

- `OriginalPhoto.kt:43–111`: two concurrent original decodes, IO dispatcher, bounded target/crop, cancellation before publication, recycle rejected/mismatched bitmaps, OOM/stack/format failures not success. `PhotoWidgets.kt:136–185,814–829`: provider CancellationSignal, two fallback slots, identity/revision-keyed state, bounded current/previous/next deck; normal UI bitmap lifetime uses managed references rather than unsafe eager recycle. The source does not establish provider decode peak allocation, actual GC/PSS or arbitrary large-media safety; do not infer leak merely from lack of explicit recycle for displayed bitmaps.
- `PhotoDifferenceReader.kt`: bounded raster read and recycle, rejects incompatible aspect, compares at smaller raster, fresh provider identity before/after, first-mask cleanup on second-mask allocation failure. `SimilarityCache.kt`: independent disposable database, separate exact digests/fingerprints, explicit migrations, trim to 60000 rows per table after scans. Cache limit is row-count not absolute on-disk bytes. `AnalysisLane.kt`: cancellation-aware mutex, unlock only after acquisition; read-only separate analysis owner. `SimilarityScanner.kt:62–102,281–319,386–437`: global visual lane covers both scanner entries, local one embedder per exclusive scan, closes before lock release, bitmap/image cleanup and fresh identity before publishing results. No demonstrated reason for cache/decoder/gesture rewrite.
- `MediaCatalog.kt:42–60,64–75,102–124,133–224`: scoped media grant separate from broad manager, selected-only + manager fails closed absent full scoped grant, exact canonical URI, provider version/row incarnation. `MainActivity.kt:539,580` and `OrganizerViewModel.kt:297–311,431–491`: resume invalidates permission epoch, current snapshot/decision gates and publish fences; actual permission revoke/rapid-return remains native evidence. `MediaBatchRuntime.kt`: process-local single-use ticket, exact ClipData URI set, separate index ownership, late response remains blocked until acknowledgement, no auto replay. `DecisionJournal.kt`: length-framed SHA-256 identity, legacy fingerprint compatibility, exact queue vs selection identity, unknown state locks, local undo not physical undo.
- `SortScope.kt`: explicit none vs all, canonical length-framed volume/path keys, corrupt omission fail-closed, civil-date DST bounds, unknown-date handling, independent order cursor and membership history. `SwipeGesturePolicy.kt`: stationary-axis agreement, ambiguous/mismatched direction cancellation, horizontal local classification distinct from vertical browsing, release presentation has no authority. The app-level gesture-to-DAO and mutation boundaries need separate end-to-end gates.
- `tools/connected_test_plan.py` current contract still 74 connected methods (42+31+1), 190 regular screenshots (107+83), separate selected-access/recovery/upgrade owners. No added/deleted JUnit methods by approved UX changes. This is source contract, not freshly executed inventory.

### H-TEST-01 and H-TEST-02 — additional actual isolated host validation

Environment kotlinc-jvm 1.9.0, JRE21.0.12.1 Debian. Exact source copied to temporary directory only, git hash-object matched remote candidate:
- `core/PhotoDecodeGeometry.kt` = `52a7731598e3e342004fc7eff8f152605497b8e9`.
- `core/SwipeGesturePolicy.kt` = `23d42c0c6c7c8264d5b56814fb36b3679dd68a1a`.

Commands executed successfully:
```sh
kotlinc PhotoDecodeGeometry.kt GeometryProbe.kt -include-runtime -d geometry.jar
java -jar geometry.jar
# GEOMETRY_PASS calls=34616 accepted=22366 rejected=12250 seed=122
kotlinc SwipeGesturePolicy.kt SwipeProbe.kt -include-runtime -d swipe.jar
java -jar swipe.jar
# SWIPE_POLICY_PASS cases=64080 seed=122
```

H-TEST-01: 9600 centered geometry cases over dimension grid (source sides 1,2,7,128,1080,2400,4096,16384,100000,Int.MAX_VALUE; viewport sides 1,1080,2400,8192; detail on/off; zoom 1,2.5,5), 25000 seeded random detailed pans/zooms/dimensions, 16 invalid input cases. All centered requests non-null, invalid rejected; any returned region strictly inside target, target sides <=16384/no enlargement, target area <=64M, crop <=4194304 pixels, base covers full target. Random offscreen rejection is valid. These are geometry calculations, not decoder allocation measurements.

H-TEST-02: 20000 seeded random width/height 240..4096 and signed offsets +/- viewport size, each at null/horizontal/vertical locked axis (60000 cases); accepted release must agree with locked axis and thresholds; exact sign reversal symmetry, null lock cancels. 64 threshold/ambiguous/changed-axis cases, 12 nonfinite input cases, 3003 monotonic bounded release-travel samples (slopes .8,1,1.35; 0..1000), 1001 bounded monotonic tint/card-opacity/blur samples. No Android, Compose, gesture injection, frame timing, original media or file writes. Counts are additional isolated policy checks, not Gradle JUnit methods or complete app PASS. All mandatory candidate native/visual gates still pending.

### SE-01 — proportionate threat model (control mapping, not security certification)

Assets: original bytes, MediaStore paths and metadata, local Keep/pending/Undo and cursor state, operation and repair journals, preferences/aliases/backup, derived fingerprints/embeddings, app APK/build inputs and signing key. Actors/boundaries: user review vs app UI and Room, OS grant and MediaStore/provider (including foreign app-owned shared media), untrusted local content and SAF document provider, external viewer/OS capture, GitHub runner and upstream dependencies/release distribution. Root/compromised OS cannot be secured by app-only obfuscation; no automatic assurance for third-party gallery or viewer.

| Threat ID | Material threat and impact | Existing control / evidence | Remaining check |
|---|---|---|---|
| TM-01 | Wrong photo or reused URI, stale selection causes irreversible change | canonical URI + volume/version/generation + exact queue fingerprint; fresh provider state; local review and Android consent; D2/D5/D8 | SE-03, IN-04 native all mutation/replay cases |
| TM-02 | Duplicate/late consent, parallel operation, process restart, partial mutation | one-use ticket/private service, queue/index reservation, durable per-item journal, no replay or automatic rollback; H1/D2/D6/D8 | RE-01/02/04, QA-03 candidate cancellation and recovery |
| TM-03 | Broad manager or revoked/limited grant broadens accessible scope | scopedMediaAccess independent; manager+selected fails closed; resume epoch; exact grants; D5/D8 | SE-02, IN-12 selected/revoked access and native API matrix |
| TM-04 | Malicious SVG, large raster, corrupt config/import, path traversal | bounded/declaration-screened SVG + static renderer, geometry caps, strict config limits, normalized path rules; D5/D8/H-TEST-01 | SE-05, PF-05/06 real malformed and large-data stress |
| TM-05 | Leaked private media or decision DB via runtime network, backup or third-party viewer | INTERNET removed, backup disabled + all domains excluded, private DB, explicit chooser read grant; D1/D5/D8/B3 | SE-04/06/12 merged component inventory, read grant and log review; OS screen capture privacy tradeoff remains open |
| TM-06 | Sensitive config/export, logs or notifications expose names/paths | user-selected SAF config-only transfer; private notification, no full media bytes in export, aggregate diagnostics in inspected owners; D5 | SE-06/12/18 full payload/caller audit, do not claim anonymized paths |
| TM-07 | Build tampering, altered model/tool/dependency, stolen signing credential, counterfeit APK | pinned first-level Actions in candidate, model SHA/size, exact signer and release gate, signed upgrade; G-SEC-01/B3/D7 | SE-07/13/14/19 complete graph, artifact/key and candidate gate; no key-access verification here |
| TM-08 | Read-only analysis corrupts decisions, resource exhaustion or stale cache | separate disposable cache/lanes, exact generation/URI, bounded decode and fresh result validation; D8 | PF-01/05/06/08 representative resource tests, malicious media native stress |
| TM-09 | Incorrect feedback hides partial or uncertain mutation | durable receipts independent of local queue, fail-closed result UI; G-UX-02 approved count correction, isolated checks | RE-03/IN-03/06/QA-04 native dialog/snackbar/history and actual unchanged peers |
| TM-10 | Loss of local state or accidental restore onto different provider identity | Room migrations, device-local backup exclusion, deliberate config-only import, exact reviewed identity; D1/D5/D6 | RE-06/07/11 actual migration, restore and compatibility evidence |

SE-01 PASS for the **documentary threat-model criterion only**: each identified material threat mapped to concrete control and independent open verification. Does not promote any control's separate criterion or accept residual risks on behalf of owner. Reopen when new capability/threat boundary appears.

SE-16 (optional): PASS for proportionate non-adoption decision. The app is offline, has no server/client shared secret boundary; authority rests on OS permission/consent, exact provider identity and signed distribution, not hidden Kotlin code. No concrete threat proven to justify extra anti-tamper/obfuscation with recovery and compatibility cost. Do not equate this with binary integrity certification, and reopen if sensitive proprietary/credential/attestation requirements change. PF-09 (optional): PASS for documented non-adoption rationale only, not a measured optimized release. Signed v0.1.26 artifact size is 124573140 bytes including native ML/model; startup or size benefits from R8/profiles have not been quantified. MediaPipe/JNI, provider and Room recovery flows make blind optimization disproportionately risky before representative measurements; no confirmed bottleneck needing this change. Preserve current isMinifyEnabled=false for this audit candidate, revisit with measured startup/size bottleneck, optimized/reference signed smoke/upgrade tests and necessary approval. PF-02/03/04/05/06/07/08 remain open.

### D9 — public upstream issue triage (bounded, not full SCA)

- [Upstream protobuf advisory GHSA-735f-pc8j-v9w8](https://github.com/protocolbuffers/protobuf/security/advisories/GHSA-735f-pc8j-v9w8): existing 4.27.5 minimum addresses this specific recursion DoS in 4.27 line. No claim for all later advisories or actual resolved candidate artifact.
- [CVE-2017-1000498 NVD](https://nvd.nist.gov/vuln/detail/cve-2017-1000498), [OSV GHSA-g556-x5vx-qh59](https://osv.dev/vulnerability/GHSA-g556-x5vx-qh59), [AndroidSVG author download](https://bigbadaboom.github.io/androidsvg/download.html): known XXE affected older AndroidSVG (1.2.2, fixed in 1.3); direct dependency uses author-listed androidsvg-aar 1.4. PreviewDecoders separately bounds SVG and rejects declarations, external refs and scripts. No verified vulnerable older resolved artifact; still review actual graph, transitive/native and untrusted-input tests.
- [MediaPipe upstream issue #6369](https://github.com/google-ai-edge/mediapipe/issues/6369), opened 2026-09-26, still open at review: reporter described overlapping Android Tasks 1.0.0 modelAssetPath instances rewriting the same mmap file. Not a verified advisory or proof against our 1.1.0 ImageEmbedder. Actual production has one exclusive global visual lane and one local embedder per scan, closure before next lane acquisition; search found only this production ImageEmbedder owner, plus native tests. Overlapping-task prerequisite not established in current implementation; no speculative model-buffer migration. Residual close failure/native behavior not proven; keep scan cancellation/concurrency regression checks. Do not extrapolate web/Python issues to Android Maven artifact.
- No complete resolved SBOM, advisory scan, full Git-history secret scan or private key-access audit in this session. SE-07/13/14/19 remain open. No upgrades, no new confirmed dependency finding.

### Exact production Kotlin owner inventory (checkpoint H)

Pinned all 103 production .kt blob SHAs. FULL-H = full source text read in H; TARGETED-H = selected source slices/occurrences read in H; A2-REFERENCED = filename appears in earlier A2 record (may be structural, not full semantic review); H1-ONLY = no explicit independent A2 filename record found by this conservative text check, prior H1 evidence only. This is an ownership/inventory matrix, not a claim 103/103 independent semantic reviews. Do not duplicate completed source checks; expand by actual feature/route/state and criterion; record direct evidence before promotion. Source reads do not imply runtime PASS. Counts: FULL-H=10, TARGETED-H=11, A2-REFERENCED=19, H1-ONLY=63.

| Owner (under app/src/main/java/com/marios/swipephotocleaner/) | Exact candidate blob | Independent evidence level | Remaining |
|---|---|---|---|
| `MainActivity.kt` | `10dd52f6633e5bad7bcccd418652b9b4e975340a` | FULL-X | Complete current-source line review in X; evidence-specific runtime gaps remain separate |
| `core/BurstNames.kt` | `b6d1e125da0aad001b1eacb049877ec7115f08b8` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `core/CaptureMetadata.kt` | `761b5f92fb26593fb8e2f280f45588184ba98e0b` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `core/ConsentBatch.kt` | `c52884f10beb7afe5557244acf8d2658ce393d47` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `core/DateRepair.kt` | `1364753c2a73a88071eb8cc2dff3f3677d435463` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `core/EmbeddingIndex.kt` | `eb90ea76f175dafd36ac50505c13f356b89d9138` | FULL-I | Remaining caller/runtime checks per criterion |
| `core/FolderRules.kt` | `674f1dad32ba2efb9bca79bc10cf75c632c52f8c` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `core/IndexRefreshPolicy.kt` | `579033f7f54f775bffdfa3577460c2fb4ed68917` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `core/MediaSafety.kt` | `a47c046b55a8f1b39f777865fe7ca5cd503543a2` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `core/MoveStopPresentation.kt` | `1f87a35109f2b1a60bd47c578cef347d2e052e2b` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `core/PhotoDecodeGeometry.kt` | `52a7731598e3e342004fc7eff8f152605497b8e9` | FULL-H | Remaining caller/runtime checks per criterion |
| `core/PhotoDifference.kt` | `d2f9534f65b44d37cf3e8761b679c13b21ce01cd` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `core/PhotoRegistration.kt` | `201f48fdf2b39afcc8c1a8deeb48b5c5c4b0adee` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `core/PhotoSimilarity.kt` | `dc4f490700d056d4b58da288600783dd50c07359` | FULL-I | Remaining caller/runtime checks per criterion |
| `core/RepairBurstBatch.kt` | `fcf35a078bbe045a3d83acd0138d496a9474b630` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `core/RepairExecutionPolicy.kt` | `767ee5f3491195636dd46b274c71c6515ab24004` | FULL-K | Complete text read at K; direct evidence and remaining runtime scope below |
| `core/RepairInventoryIdentity.kt` | `8e3957e8676dfb7c5da9bcd783ed578c838b2f02` | FULL-K | Complete text read at K; direct evidence and remaining runtime scope below |
| `core/RepairMutationPolicy.kt` | `5e7e7f7f677523cabb7a195f96be78569a7e6dfa` | FULL-K | Complete text read at K; direct evidence and remaining runtime scope below |
| `core/RepairRecoveryPolicy.kt` | `cab0b6cc00fe896881704291f4fa1d0839929454` | FULL-K | Complete text read at K; direct evidence and remaining runtime scope below |
| `core/RepairReindexEvidence.kt` | `e87cc8f97c4bf91f202a526b4800acae93ee7709` | FULL-J | Complete text read at J; semantic scope recorded below |
| `core/RepairRenameEvidence.kt` | `ec894a0d6a3624a5ee7f6041d9cbe3a951c6198b` | FULL-J | Complete text read at J; semantic scope recorded below |
| `core/RepairTimestampEvidence.kt` | `8531006b60a72e56a1948970d7daf8bde1eec0f6` | FULL-K | Complete text read at K; direct evidence and remaining runtime scope below |
| `core/SimilarityGrouping.kt` | `a8637d736754b3268099fcdfe8b93f8becc3d949` | FULL-I | Remaining caller/runtime checks per criterion |
| `core/SortScope.kt` | `a005b19ba24bef5267c49a7257ff2fc8d50e0ece` | FULL-H | Remaining caller/runtime checks per criterion |
| `core/SwipeGesturePolicy.kt` | `23d42c0c6c7c8264d5b56814fb36b3679dd68a1a` | FULL-H | Remaining caller/runtime checks per criterion |
| `core/TrashNotificationPresentation.kt` | `b6b467398159ca82a600c0753c25aafeb03ae708` | FULL-K | Complete text read at K; direct evidence and remaining runtime scope below |
| `core/VisualCopy.kt` | `216bff0f190a5bc409d95fdcb6bad65332bc6850` | FULL-K | Complete text read at K; direct evidence and remaining runtime scope below |
| `data/AnalysisLane.kt` | `517b62fbb43225aa7f982cc62e1c9ef0d4a74632` | FULL-H | Remaining caller/runtime checks per criterion |
| `data/AppDatabase.kt` | `e262a600ba57a2c83cb923e179ce598572441687` | FULL-W | Full source reviewed across preceding/current turn; runtime criterion gaps separate |
| `data/BurstGroups.kt` | `0cdb331d23c1e2c26eddafed12f7750d6bfd2625` | FULL-I | Remaining caller/runtime checks per criterion |
| `data/ComparisonAnalysis.kt` | `65ea6c43fedc73034dce53413d0d54d9ffe7569e` | FULL-V | Prior turn completed exact source reads; V records durable checkpoint, not independent dynamic verification |
| `data/DatabaseMigrations.kt` | `16fcc21d1ad2612c8acc211f7458ef0a5e0a60e4` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `data/DateRepairIndexRefresh.kt` | `7676df2f5fe1a25972147df69e40f8e979480e69` | FULL-J | Complete text read at J; semantic scope recorded below |
| `data/DateRepairReader.kt` | `2b42557195e5273bb6a8f0ddb5cbf5b25d260202` | FULL-J | Complete text read at J; semantic scope recorded below |
| `data/DecisionJournal.kt` | `90c6cdbb9990c4c4ae984e009ff812386c5cb8fb` | FULL-H | Remaining caller/runtime checks per criterion |
| `data/DuplicateDateEvidence.kt` | `9a7c195e7389319d3dcae528fabe68a3b994b15c` | FULL-I | Remaining caller/runtime checks per criterion |
| `data/DuplicateFolders.kt` | `0c4d20e3347fb09ea9fa616ab355ca44e870ebd0` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `data/Entities.kt` | `dbd717f95436cd21223f199acbdf4e3abb8d02d3` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `data/MediaBatchRuntime.kt` | `afacb82c8ce2db1783484c3e41c787cf64b50088` | FULL-H | Remaining caller/runtime checks per criterion |
| `data/MediaBatchService.kt` | `4c9cc005baba6449861901b16761cab7b8422338` | FULL-V | Prior turn completed exact source reads; V records durable checkpoint, not independent dynamic verification |
| `data/MediaCatalog.kt` | `91db64c77127bd1e741b5f6207f22f3ceeedf4ec` | FULL-V | Prior turn completed exact source reads; V records durable checkpoint, not independent dynamic verification |
| `data/MediaOperations.kt` | `8fc3f55f15349c59024121a1e00a5cfac37e2b57` | FULL-V | Prior turn completed exact source reads; V records durable checkpoint, not independent dynamic verification |
| `data/MediaStreamDigest.kt` | `ec3c6afa7763fe3b772f1f15b8e969ed208b37c2` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `data/OperationNotification.kt` | `b6e116b1404ba3a98feaa2662a53ef7d70c62139` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `data/OrganizerConfig.kt` | `8a3015369a9aa37328ad8102f0bebed65e008759` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `data/PhotoDifferenceReader.kt` | `e7c17003de2784b77b12f7420310d8611cd48302` | FULL-H | Remaining caller/runtime checks per criterion |
| `data/PreviewDecoders.kt` | `2132bc5d8481a129ad7712a27196b11b090347d7` | FULL-V | Prior turn completed exact source reads; V records durable checkpoint, not independent dynamic verification |
| `data/RepairAndroidPort.kt` | `b752e49460c68f41a6caf2646c9fa326e6fce53d` | FULL-W | Full source reviewed across preceding/current turn; runtime criterion gaps separate |
| `data/RepairBatchProgress.kt` | `29e1348662dc1a519b878695aed35131709ae4fb` | FULL-J | Complete text read at J; semantic scope recorded below |
| `data/RepairBurstOutcome.kt` | `5369ebf8328fa5c5cc32605c2ee99065ccce45d5` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `data/RepairConsentCoordinator.kt` | `8d0aee95eaf3a6e44861931b319fff0bd05c6b90` | FULL-W | Full source reviewed across preceding/current turn; runtime criterion gaps separate |
| `data/RepairConsentLifecycle.kt` | `a8cd84c0bcb9848d2dc7e14493bf1e53097d31d2` | FULL-K | Complete text read at K; direct evidence and remaining runtime scope below |
| `data/RepairDateBatchOutcome.kt` | `84ef3b16980cb68e3ad092d5b5cc2ed51bacbf49` | FULL-K | Complete text read at K; direct evidence and remaining runtime scope below |
| `data/RepairDescriptorTimestampWriter.kt` | `3aa16a6980540648d1993fe847600b09ae3fe4a5` | FULL-K | Complete text read at K; direct evidence and remaining runtime scope below |
| `data/RepairEvidenceReader.kt` | `bd27f292f83447f03621b60c8c97730b709642bc` | FULL-V | Prior turn completed exact source reads; V records durable checkpoint, not independent dynamic verification |
| `data/RepairInventoryReader.kt` | `7b3184a8b15a062e46a1a2fbcd69abd7a995ac60` | FULL-J | Complete text read at J; semantic scope recorded below |
| `data/RepairJournalEntry.kt` | `7e770ab58d77b07793603aaec5627761609a1adc` | FULL-J | Complete text read at J; semantic scope recorded below |
| `data/RepairOperationHistory.kt` | `b52910f2a6a9f284e1800cee17f96d56ffff3883` | FULL-K | Complete text read at K; direct evidence and remaining runtime scope below |
| `data/RepairReindexMetadata.kt` | `76ade7cb87dc5e73a56ec7b625a90755ba8265b2` | FULL-J | Complete text read at J; semantic scope recorded below |
| `data/RoomRecovery.kt` | `f22737275091d974badfb3b920a1a1dc9791d55a` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `data/SimilarityCache.kt` | `4718df6a6269e167927dfbf5dd46233021599746` | FULL-H | Remaining caller/runtime checks per criterion |
| `data/SimilarityScanner.kt` | `fb602b5a57acbd417fa92211f2e65a1533a3fbd1` | FULL-W | Full source reviewed across preceding/current turn; runtime criterion gaps separate |
| `data/StorageAccounting.kt` | `aba9eef602fe7e89f98535d83a43acbf3a2e0ce3` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `data/StorageUsage.kt` | `8ae211772b5894d0d63798043681c581e18d90ea` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `data/XmpDateHints.kt` | `a2f858cea61e7276560d07580e4e7b1a467dbdfc` | FULL-J | Complete text read at J; semantic scope recorded below |
| `ui/AlbumPreviewScreen.kt` | `2f6b0444edb0cfdd1d47827659951e340bd5e030` | FULL-V | Prior turn completed exact source reads; V records durable checkpoint, not independent dynamic verification |
| `ui/BurstUngroupDialog.kt` | `830f4dde005a33b273016888699d44cd700a02e1` | FULL-K | Complete text read at K; direct evidence and remaining runtime scope below |
| `ui/CalendarRangeDialog.kt` | `fab3b8e17f23ba59606bcd98ae4b162b43957ea2` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `ui/CompactControls.kt` | `3c1fde2af677da9b7297a52781b12b5aa1a1d393` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `ui/ComparisonActions.kt` | `4e8d24a039f77ea15c02e058be6146bbd71be6cc` | FULL-I | Remaining caller/runtime checks per criterion |
| `ui/ConfigTransferDialog.kt` | `3b2d983cc2aabb3d0a996dbf598421b3f6cedc1c` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `ui/DateRepairScreen.kt` | `169501856a57020fabda1e6f2d9bbefeadd867a6` | FULL-W | Full source reviewed across preceding/current turn; runtime criterion gaps separate |
| `ui/DateRepairSession.kt` | `621385229be8c2e732f9579beca4da1637c89f0f` | FULL-J | Complete text read at J; semantic scope recorded below |
| `ui/DuplicateFolderDecisionDialog.kt` | `5cee1382c4530f6e86b1bb244deaebc4f48f6ef5` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `ui/DuplicateKeepPlanDialog.kt` | `483dd9bf0f4511b35855e6c570fff8e88a53c70e` | FULL-W | Full source reviewed across preceding/current turn; runtime criterion gaps separate |
| `ui/FolderPicker.kt` | `0c7737fcfc8569d3e4c577e7028e0c79757ef2c8` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `ui/FolderTree.kt` | `169ceff7392b7b8551dab8964ca603bed75d3a77` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `ui/GalleryCompareScreen.kt` | `dc17150c336eceba11b110ce8b27cc1226713aaf` | FULL-W | Full source reviewed across preceding/current turn; runtime criterion gaps separate |
| `ui/GalleryPhotoPreview.kt` | `49f7d2b0c3e886add7f727884eabbc9baf83a2eb` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `ui/GalleryPresentation.kt` | `2773c0a32a69c09e9f6c97822c6489e4ff5fa5fb` | FULL-I | Remaining caller/runtime checks per criterion |
| `ui/OperationHistoryPresentation.kt` | `74575377562d9d404b061916e2fcddb8313d927b` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `ui/OrganizerMotion.kt` | `d38c982b4753523e7238dc25ea321c42cb7e6ff7` | FULL-V | Prior turn completed exact source reads; V records durable checkpoint, not independent dynamic verification |
| `ui/OrganizerTheme.kt` | `0f511a23159acc6443592f66ac2d85f8271cea33` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `ui/OrganizerViewModel.kt` | `25b50c571f3de3d9e4b2b78ba9af0e6cc743ef7c` | FULL-X | Complete current-source line review in X; evidence-specific runtime gaps remain separate |
| `ui/OriginalPhoto.kt` | `1cc04346c407851514b636d3cef47337bb03fbd2` | FULL-H | Remaining caller/runtime checks per criterion |
| `ui/PairOrderGeometry.kt` | `07403c62f07037260828e6ee3a4fdfbf5a314b21` | FULL-J | Complete text read at J; semantic scope recorded below |
| `ui/PairReorder.kt` | `0c7fe5a8f95c0bfe932d4528b429cb10ae457e1f` | FULL-J | Complete text read at J; semantic scope recorded below |
| `ui/PhotoGestures.kt` | `cd38b673988d7f3d90a1bd9024bfee211e1b2046` | FULL-N | Complete text read at N; gesture arbitration and normalized focal transform, runtime evidence pending |
| `ui/PhotoInfoSheet.kt` | `d7c3516d28c822496ff2acb7da842c1275ad8533` | FULL-V | Prior turn completed exact source reads; V records durable checkpoint, not independent dynamic verification |
| `ui/PhotoWidgets.kt` | `1810db371f5f8d8c714c0b9900eba8e9b3839e33` | FULL-X | Complete current-source line review in X; evidence-specific runtime gaps remain separate |
| `ui/PreviewPresentation.kt` | `d8968b32f3a5ddf4c4d9e4ee53adcda9170a4537` | FULL-H | Remaining caller/runtime checks per criterion |
| `ui/RepairActivityConsent.kt` | `0e8e18202fed5977cff56c9451c9f5a99a63a5de` | FULL-J | Complete text read at J; semantic scope recorded below |
| `ui/RepairVisitFence.kt` | `72e99f68197830e8f05636e0799f98feda824531` | FULL-J | Complete text read at J; semantic scope recorded below |
| `ui/ReviewAvailability.kt` | `4d686052723ab0f256e59f65046c8923710ff7b6` | FULL-I | Remaining caller/runtime checks per criterion |
| `ui/ReviewFilter.kt` | `c0eca89c350dd2831c72be1681ff9ec37c49718b` | FULL-J | Complete text read at J; semantic scope recorded below |
| `ui/ReviewRangeSelection.kt` | `12f32a3ec77947cdf879543becb27c1dff735904` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `ui/Screens.kt` | `77ab37ab0c803c8c657236ba1b2439e9a70981be` | FULL-X | Complete current-source line review in X; evidence-specific runtime gaps remain separate |
| `ui/SimilaritySheet.kt` | `395ed03923a962fd731d31adffb3c5573228b4b1` | FULL-X | Complete current-source line review in X; evidence-specific runtime gaps remain separate |
| `ui/SortAlbumJumpDialog.kt` | `6e9a2d0762e1f2c4d7fe812a63dc2916ac9862aa` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `ui/SortPresentation.kt` | `1229d128301abe0a5d76b2a6e21836e5f7edaf21` | FULL-U | Full exact current source text reviewed in U; associated runtime and criterion gaps remain separate |
| `ui/SourceAlbumSheet.kt` | `d8dbd6da26cc4444ad3fdc34809c75a09e128976` | FULL-M | Complete text read at M; semantic review and remaining evidence below |
| `ui/StorageUsageHeader.kt` | `df4a032063dcf1770817fc70498e0c341d525b92` | FULL-J | Complete text read at J; semantic scope recorded below |
| `ui/WorkflowPresentation.kt` | `c829de59ad46c221d1357117235af0c0e5228974` | FULL-I | Remaining caller/runtime checks per criterion |

Current first unfinished milestone A2: complete remaining independent owners and applicable criterion × route/state coverage, accessibility, compatibility, performance and dependency evidence. Current checkout still DNS blocked; gradle/adb/SDK unavailable; no new native run, no release. Keep all existing historical visual inventory and exact candidate gates, no new proposals or changes without concrete findings. 

A2 checkpoint H: 1/5 audit milestones, Phase 1/4. Exact-blob isolated Kotlin H-TEST-01 geometry 34616 calls PASS (22366 valid returned, 12250 valid rejections including invalid inputs); H-TEST-02 gesture/animation policy 64080 cases PASS. Direct image/cache/permission/decision/source-scope and gesture review; 103 exact production Kotlin owners inventoried (FULL-H=10, TARGETED-H=11, A2-REFERENCED=19, H1-ONLY=63; not complete independent audit). Threat model TM-01–10 mapped, SE-01 documentary PASS; SE-16/PF-09 optional non-adoption decisions justified PASS. Public protobuf/AndroidSVG/MediaPipe triage found no new substantiated dependency correction. Matrix PASS=4/PARTIAL=102/NE=12/NA=4/FAIL=0/NR=0/EX=0. All three groups source implemented, full candidate validation pending; no new app code/CI/version/APK/release changes. Existing 329 historical captures fully reviewed, not fresh verification. Remaining A2 exact-source owners, accessibility, compatibility, resolved graph, real resource and candidate gates. Checkout DNS, Gradle/SDK/emulator unavailable. No user action required.

## 2026-12-29 — A2 checkpoint I: comparison retrieval, local decisions and review truthfulness

**A2 OPEN — 1/5 milestones, Phase 1/4.** Additional complete text read in I: core/EmbeddingIndex.kt, core/SimilarityGrouping.kt, core/PhotoSimilarity.kt, data/DuplicateDateEvidence.kt, data/BurstGroups.kt, ui/ComparisonActions.kt, ui/GalleryPresentation.kt, ui/WorkflowPresentation.kt, ui/ReviewAvailability.kt. Targeted relevant SimilarityScanner (320–385), ComparisonAnalysis, GalleryCompareScreen, SimilaritySheet evidence propagation. The owner matrix above is updated with FULL-I = complete text read in I, not full caller or runtime certification. Latest owner-level counts TARGETED-H=11, A2-REFERENCED=18, FULL-I=9, FULL-H=10, H1-ONLY=55. Historical H counts describe that checkpoint only.

- `EmbeddingIndex.kt`: bounded deterministic 8×16-bit projection index with round-robin probes, candidate cap and reported limiting; `EmbeddingGrouping` complete-link evidence over group witnesses, cosine is proposal/verification input not byte identity, small scopes <=64 exhaustive over representative groups, large scopes approximate. `SimilarityGrouping.kt`: exact Hamming lookup plus constrained center alternative, complete-link predicate and disjoint groups, no unconditional transitive merging. `PhotoSimilarity.kt`: separate perceptual hash vs exact byte identity, textured/color/aspect and cosine thresholds; quality metrics are advisory, not destructive authority. `SimilarityScanner.kt:320–379`: explicitly marks large-scope approximation independent of candidate cap, limited candidates and pixel-confirmation budget as skipped, uses identity-specific witnesses for small-scope pixel evidence. `SimilaritySheet.kt:437–440` discloses indexed candidate retrieval can miss similar shots. ComparisonAnalysis:155–193 differentiates absent/failed/partial/complete execution evidence; completed approximate algorithm is not exhaustive proof of all matches. Preserve declared tradeoff; no all-pairs large-library rewrite. Need actual precision/recall/resource benchmarks and candidate native evidence; do not infer them from synthetic math.
- `DuplicateDateEvidence.kt`: bounded 32 actual calendar-day observations per exact-byte survivor, requires valid row incarnation and digest, not a preferred date or write grant. `BurstGroups.kt`: exact volume/folder/sequence grouping, ambiguous duplicate ordinal/URI withheld; folded members only from current filtered deck, inspected-only next remains in authoritative order.
- `ComparisonActions.kt`: explicit local decision dialog, expected pending/review snapshots, eligibility/status and exact identity check, busy second-input guard; no provider consent/write requested. `GalleryPresentation.kt`: exact queued-photo identity instead of URI-only preview, root Back ownership, group handoff needs two in a single eligible mode, truthful incomplete/failed/not-scanned labels. `WorkflowPresentation.kt`: local quick Undo versus cross-workflow explicit confirmation; bounded progress display doesn't alter journal; receipt routing separate from authority. `ReviewAvailability.kt`: locked/invalid/access denied/unchecked/changed/unobserved states distinct; missing not evidence of deletion; exact confirmation requires all selected rows READY. Need complete ViewModel/DAO transaction and actual selected/revoked/late input journey reconciliation. No new justified product or UI change.

### I-TEST-01 — actual isolated comparison-policy validation

Exact candidate `core/PhotoSimilarity.kt` git hash-object = `dc4f490700d056d4b58da288600783dd50c07359`, matched remote blob. Host kotlinc-jvm 1.9.0/JRE21, synthetic values only. Test generated with Kotlin Random(122): 2048 Long hashes including repeated 0 and -1; 2000 query hashes alternating known/random; each radius [0,1,2,6,16,32,63,64]; compare HammingIndex.within IDs and duplicate count to independently enumerated java.lang.Long.bitCount oracle. Also 2000 seeded 1024-component vectors uniform [-1,1], quantization size/range, cosine self/opposite checks with 1e-12 tolerance; zero cosine returns -1, zero/NaN/infinite input quantization rejected. Actual commands:
```sh
kotlinc PhotoSimilarity.kt SimilarityProbe.kt -include-runtime -d similarity.jar
java -jar similarity.jar
# SIMILARITY_POLICY_PASS exact_radius_queries=16000 quantized_vectors=2000 invalid_cases=4 seed=122
```
Exit 0. No Android ML inference, real gallery detection-quality or runtime performance claims. Isolated host evidence only; not extra Gradle method identities. PF-06, QA-02, IN-03 remain PARTIAL. No product, tests, workflows, permission, signing, version, APK or CI changes in I. Existing G-SEC-01/G-UX-01/G-UX-02 await mandatory candidate checks.

### Reproducibility supplement — actual H/I probe code

The three probes below are audit-only temporary host runners, not changes to production code or Gradle suites. Copy corresponding exact-blob production source into a temporary directory, save the indicated runner text, and execute the commands recorded above; hashes, environment and results are recorded. No real photos are required.

**GeometryProbe.kt**
```kotlin
import com.marios.swipephotocleaner.core.PhotoDecodeGeometry
import kotlin.random.Random

fun main() {
    val rng = Random(122)
    var calls=0; var accepted=0; var rejected=0
    fun probe(w:Int,h:Int,vw:Int,vh:Int,z:Float,x:Float,y:Float,detail:Boolean, expect:Boolean?=null) {
        calls++
        val r=PhotoDecodeGeometry.region(w,h,vw,vh,z,x,y,detail)
        if(expect != null) check((r!=null)==expect) { "Unexpected result: $w,$h,$vw,$vh,$z,$x,$y,$detail: $r" }
        if(r==null){rejected++;return}
        accepted++
        check(r.targetWidth in 1..minOf(w,16384) && r.targetHeight in 1..minOf(h,16384))
        check(r.targetWidth.toLong()*r.targetHeight<=64_000_000L)
        check(r.left in 0 until r.right && r.right<=r.targetWidth && r.top in 0 until r.bottom && r.bottom<=r.targetHeight)
        check(r.width.toLong()*r.height<=PhotoDecodeGeometry.MAX_OUTPUT_PIXELS)
        if(!detail) check(r.left==0 && r.top==0 && r.right==r.targetWidth && r.bottom==r.targetHeight)
    }
    val dims=listOf(1,2,7,128,1080,2400,4096,16384,100000,Int.MAX_VALUE)
    for(w in dims)for(h in dims)for(vw in listOf(1,1080,2400,8192))for(vh in listOf(1,1080,2400,8192))for(detail in listOf(false,true))for(z in listOf(1f,2.5f,5f))probe(w,h,vw,vh,z,0f,0f,detail,true)
    repeat(25000){
        val w=rng.nextInt(1,200000);val h=rng.nextInt(1,200000)
        val vw=rng.nextInt(1,8193);val vh=rng.nextInt(1,8193)
        probe(w,h,vw,vh,1f+rng.nextFloat()*4f,(rng.nextFloat()*4-2)*vw,(rng.nextFloat()*4-2)*vh,true)
    }
    for(z in listOf(Float.NaN,Float.POSITIVE_INFINITY,Float.NEGATIVE_INFINITY,0f,.99f,5.01f))probe(400,300,1080,2400,z,0f,0f,true,false)
    for(p in listOf(Float.NaN,Float.POSITIVE_INFINITY,Float.NEGATIVE_INFINITY)) {probe(400,300,1080,2400,2f,p,0f,true,false);probe(400,300,1080,2400,2f,0f,p,true,false)}
    probe(0,300,1080,2400,2f,0f,0f,false,false);probe(400,-1,1080,2400,2f,0f,0f,true,false)
    probe(400,300,0,2400,2f,0f,0f,true,false);probe(400,300,1080,-1,2f,0f,0f,true,false)
    println("GEOMETRY_PASS calls=$calls accepted=$accepted rejected=$rejected seed=122")
}
```

**SwipeProbe.kt**
```kotlin
package com.marios.swipephotocleaner.core

import kotlin.math.abs
import kotlin.random.Random

fun main() {
    var count=0
    val rng=Random(122)
    repeat(20000){
        val w=rng.nextInt(240,4097).toFloat(); val h=rng.nextInt(240,4097).toFloat()
        val x=(rng.nextFloat()*2-1)*w; val y=(rng.nextFloat()*2-1)*h
        for(lock in listOf(null,SwipeAxis.HORIZONTAL,SwipeAxis.VERTICAL)){
            val result=SwipeGesturePolicy.classify(x,y,w,h,lock)
            if(result!=SwipeRelease.CANCEL)check(lock!=null&&lock==SwipeGesturePolicy.axis(x,y,w,h))
            val reverse=SwipeGesturePolicy.classify(-x,-y,w,h,lock)
            check(reverse==when(result){SwipeRelease.LEFT->SwipeRelease.RIGHT;SwipeRelease.RIGHT->SwipeRelease.LEFT;SwipeRelease.NEXT->SwipeRelease.PREVIOUS;SwipeRelease.PREVIOUS->SwipeRelease.NEXT;SwipeRelease.CANCEL->SwipeRelease.CANCEL})
            if(lock==null)check(result==SwipeRelease.CANCEL)
            if(result==SwipeRelease.LEFT||result==SwipeRelease.RIGHT)check(abs(x)>w*.22f)
            if(result==SwipeRelease.NEXT||result==SwipeRelease.PREVIOUS)check(abs(y)>minOf(h*.12f,w*.18f))
            count++
        }
    }
    for (w in listOf(240f,360f,1080f,4096f)) for (h in listOf(240f,720f,2400f,4096f)) {
        check(SwipeGesturePolicy.classify(.22f*w,0f,w,h)==SwipeRelease.CANCEL)
        check(SwipeGesturePolicy.classify(.23f*w,0f,w,h)==SwipeRelease.RIGHT)
        check(SwipeGesturePolicy.classify(w,0f,w,h,SwipeAxis.VERTICAL)==SwipeRelease.CANCEL)
        check(SwipeGesturePolicy.classify(w,w,w,h)==SwipeRelease.CANCEL)
        count+=4
    }
    for (bad in listOf(Float.NaN,Float.NEGATIVE_INFINITY,Float.POSITIVE_INFINITY)) {
        check(SwipeGesturePolicy.classify(bad,0f,360f,720f)==SwipeRelease.CANCEL)
        check(SwipeGesturePolicy.classify(0f,bad,360f,720f)==SwipeRelease.CANCEL)
        check(SwipeGesturePolicy.classify(100f,0f,bad,720f)==SwipeRelease.CANCEL)
        check(SwipeGesturePolicy.classify(100f,0f,360f,bad)==SwipeRelease.CANCEL)
        count+=4
    }
    for(slope in listOf(.8f,1f,1.35f)) {
        var last=-1f
        for(i in 0..1000){val p=i/1000f;val v=swipeReleaseTravel(p,slope);check(v in 0f..1f && v>=last);last=v;count++}
        check(last==1f)
    }
    var lastTint=-1f;var lastBlur=2f;var lastOpacity=2f
    for(i in 0..1000){val p=i/1000f;val tint=swipeTintStrength(p);val blur=swipeNeighborBlurOpacity(p);val opacity=swipeCardOpacity(p)
        check(tint in 0f..1f&&blur in 0f..1f&&opacity in 0f..1f)
        check(tint>=lastTint&&blur<=lastBlur&&opacity<=lastOpacity+1e-6f)
        lastTint=tint;lastBlur=blur;lastOpacity=opacity;count++
    }
    println("SWIPE_POLICY_PASS cases=$count seed=122")
}
```

**SimilarityProbe.kt**
```kotlin
package com.marios.swipephotocleaner.core

import kotlin.math.abs
import kotlin.random.Random

fun main() {
    val rng=Random(122)
    val values=List(2048){ if(it%7==0) 0L else if(it%11==0) -1L else rng.nextLong() }
    val index=HammingIndex<Int>()
    values.forEachIndexed { id,v -> index.add(v,id) }
    var queries=0
    repeat(2000){
        val v=if(it%2==0)values[rng.nextInt(values.size)] else rng.nextLong()
        for (r in listOf(0,1,2,6,16,32,63,64)) {
            val result=index.within(v,r)
            val expected=values.indices.filter{java.lang.Long.bitCount(v xor values[it])<=r}
            check(result.size==result.toSet().size && result.toSet()==expected.toSet())
            queries++
        }
    }
    val zero=ByteArray(1024)
    check(PhotoSimilarity.cosine(zero,zero)==-1.0)
    check(PhotoSimilarity.quantize(FloatArray(1024))==null)
    check(PhotoSimilarity.quantize(floatArrayOf(Float.NaN))==null)
    check(PhotoSimilarity.quantize(floatArrayOf(Float.POSITIVE_INFINITY))==null)
    var vectors=0
    repeat(2000){
        val x=FloatArray(1024){rng.nextFloat()*2-1}
        val q=requireNotNull(PhotoSimilarity.quantize(x))
        val reverse=q.map{(-it).toByte()}.toByteArray()
        check(q.size==1024 && q.all{it.toInt() in -127..127})
        check(abs(PhotoSimilarity.cosine(q,q)-1.0)<1e-12)
        check(abs(PhotoSimilarity.cosine(q,reverse)+1.0)<1e-12)
        vectors++
    }
    println("SIMILARITY_POLICY_PASS exact_radius_queries=$queries quantized_vectors=$vectors invalid_cases=4 seed=122")
}
```

A2 checkpoint I: 1/5 audit milestones, Phase 1/4. 9 additional complete source reads covering comparison/index/grouping, burst membership, date hints, local decisions, Review and presentation. I-TEST-01 isolated exact-blob PhotoSimilarity: 16000 Hamming-radius queries matched brute force, 2000 quantized vectors and 4 invalid cases PASS. H tests retained; complete actual probe source preserved in audit record. Owner matrix TARGETED-H=11, A2-REFERENCED=18, FULL-I=9, FULL-H=10, H1-ONLY=55; 103 exact owners, not full semantic coverage. Matrix PASS=4/PARTIAL=102/NE=12/NA=4/FAIL=0/NR=0/EX=0. No new justified source correction, no app code/CI/version/APK/release changes. All 3 implemented groups remain open for validation. Next A2 remaining direct semantic owners, accessibility/compatibility, resolved dependency graph and representative performance, then exact pre-CI gates. Checkout DNS blocked; Gradle/SDK/emulator unavailable. No user action required.


## 2026-12-29 — A2 checkpoint J / repair, selection, theme and isolated policy checks

**A2 OPEN — 1/5 milestones, Phase 1/4.** TARGETED-H=11, A2-REFERENCED=18, FULL-I=9, FULL-H=10, H1-ONLY=35, FULL-J=16, TARGETED-J=4. FULL-J means complete owner text independently read in J, not full cross-caller/Android certification. TARGETED-J denotes source output truncated or selected ranges only; no complete-owner claim. Older H/I inventory totals remain historical.

### D8 — direct source evidence

- `core/RepairReindexEvidence.kt`, `core/RepairRenameEvidence.kt`: versioned, length-prefixed UTF-16 fields distinguish null/empty/order/delimiters; sorted bounded directory, peer, metadata sets; returned generation must equal recorded generation; rename receipt canonical positive sorted IDs, disallows source ID. Receipt/digest is readback evidence, not consent. Quiet witness bounded by 20 pauses and five seconds, rejects absent observation and regressing clock. No claim OS quiescence from a digest alone.
- `data/RepairInventoryReader.kt`: exact path, volume, incarnation, directory names and indexed rows checked separately; bounded 4096 names/rows and <=64 protected peers, reads peer evidence and source before/after, rejects mismatches. Underlying parent.list() allocates before size check; actual large-directory cost remains PF-05/06 evidence gap, not proven excessive. `RepairReindexMetadata.kt`: 15 exact columns, owner/publication check, matching file and rename-only name/title exception; <=128 tracked file reads; manager grant cannot restore revoked photo read. `RepairJournalEntry.kt`: monotonic row timestamps, valid plan, exact returned evidence/generation only on intended transitions; unknown/legacy/corrupt states cannot be promoted; PREPARED can be closed read-only; no journal is authorization. Targeted `RepairEvidenceReader.kt` and `RepairAndroidPort.kt` slices show require-original/direct hashes, stable stat/path/row and post-return observations, bounded reindex witness, write-ahead and one-attempt provider operations, recovery readbacks; full remaining source/caller review remains open.
- `data/XmpDateHints.kt`: 64 KiB input, namespace-aware date-only claims, docdecl disabled, rejects DOCDECL and ENTITY_REF, <=2048 events/depth32, <=8 unique hints, bounded leaf strings, malformed original claim rejects instead of authorizing. `DateRepairReader.kt`: explicit scan scope before I/O, cancellation-aware loop, history queries chunked 400, protected-row queries chunked 200, original date evidence distinguished from filename/nonoriginal/mtime, stale/unavailable distinct, provider MIME only for potential correction, retriever/descriptor closed. Legacy `DateRepairIndexRefresh.kt` disabled strategy returns NOT_ELIGIBLE before provider work; don't conflate with active journaled provider repair. No new media mutation, location collection, permission, or metadata persistence.
- `ui/DateRepairSession.kt`: exact scan identity and scope/access revisions, explicit approval consumed before native consent, no reusing old review, detached read-only draft only restores exact matching fresh rows, attempted outcomes removed, uncertain execution not reported as unattempted, oversized batch requires explicit selection reduction, stale callback fences. `RepairActivityConsent.kt`: unique unsaved activity result key, main thread, waits for STARTED, cancellation/destruction retires launcher; original/scoped authority remains separate. `RepairVisitFence.kt` and `data/RepairBatchProgress.kt` tested below.
- `ui/ReviewFilter.kt`: metadata-only query and exact target/destination filter independent of media permission, archived unresolved excluded by default, unknown-size explicit and dates bounded; direct groups share same queue, not parallel authority. `PairOrderGeometry.kt`/ `PairReorder.kt`: stable pair IDs, reject stale layout, optimistic reorder reconciles Room emissions, external membership invalidation, handle/long-press distinction, cancellation drops draft, one save and stale callback fence. Targeted `ReviewRangeSelection.kt` and `SortPresentation.kt` slices show range based on initial selection and eligibility, actual classification/count precedence; no complete-owner promotion. `StorageUsageHeader.kt`: independent disk/media observations, denied/limited/failed/unknown distinctions, compact layout conditioned on access, width and font scale; separate textual legends and screenshot subset label, no speculation about category share. Native focus/geometry/lifecycle remains open.

### J-TEST-01 — actual isolated Kotlin policy validation

Exact current production blobs verified via git hash-object:
- ui/PairOrderGeometry.kt `07403c62f07037260828e6ee3a4fdfbf5a314b21`
- data/RepairBatchProgress.kt `29e1348662dc1a519b878695aed35131709ae4fb`
- ui/RepairVisitFence.kt `72e99f68197830e8f05636e0799f98feda824531`

Host kotlinc-jvm 1.9.0/JRE21. Command `kotlinc RepairVisitFence.kt RepairBatchProgress.kt PairOrderGeometry.kt Check.kt -include-runtime -d check.jar && java -jar check.jar`, exit 0. Output `J_POLICY_PASS pair=73840 progress=5300 visit=10000 seed=122`. Pair order sizes 1..40, 3 list offsets, all stable IDs and destinations, reversed slot iteration, stale/empty/non-finite layout refusals and invalid target; independent remove/insert reference. Progress: DATE/BURST, totals 1..50, all verified counts and stop states, current/stale attempt ID. Visit: 200 × 50 deterministic randomized access/route transitions; track independently expected epoch, verify all previously captured tokens and cross-instance rejection. These are grouped cases with multiple assertions, not 89140 new Gradle test methods. No actual Android permission, provider or gesture input executed. Test-only temporary source preserved below.

```kotlin
package com.marios.swipephotocleaner.ui
import com.marios.swipephotocleaner.data.*
import kotlin.random.Random

fun main() {
    var pairCases=0; var progressCases=0; var visitCases=0
    val random=Random(122)
    for (n in 1..40) {
        val order=(1L..n.toLong()).toList().shuffled(random)
        for (start in listOf(0,3,11)) {
            val slots=order.mapIndexed { i,id -> PairSlot(id,start+i,50f+i*100f) }
            for (id in order) for (to in order.indices) {
                val expected=order.filter{it!=id}.toMutableList().apply{add(to,id)}
                check(movedPair(order,id,to)==expected)
                check(retargetPairs(order,id,start,slots[to].center,slots.reversed())==PairRetarget(true,expected))
                check(pairLayoutOffset(start+order.indexOf(id),order,id)==start)
                pairCases++
            }
            for (id in order) {
                check(retargetPairs(order,id,start,Float.NaN,slots)==PairRetarget(false,order))
                check(retargetPairs(order,id,start,0f,slots.mapIndexed { i,s -> if(i==0)s.copy(id=-1)else s })==PairRetarget(false,order))
                check(retargetPairs(order,id,start,0f,emptyList())==PairRetarget(false,order))
                pairCases+=3
            }
        }
        check(movedPair(order,-1,0)==order && movedPair(order,order.first(),n)==order)
        pairCases++
    }
    for (kind in RepairBatchKind.entries) for (total in 1..50) for (v in 0..total) for (stopped in listOf(false,true)) {
        val p=RepairBatchProgress("active",kind,total,v,stopped)
        check(p.canStop==(!stopped && v<total))
        check(p.requestStop("stale")==p && p.recordVerified("stale")==p)
        check(p.requestStop("active")==p.copy(stopRequested=stopped || v<total))
        val next=p.recordVerified("active")
        check(next==p.copy(verified=minOf(v+1,total)))
        check(next.recordVerified("stale")==next)
        progressCases++
    }
    val routes=listOf("home","settings","dateRepair","sort","compare","review")
    repeat(200) { trial ->
        var access=trial%2==0
        var epoch=0
        var route="home"
        val f=RepairVisitFence(access)
        val old=mutableListOf<Pair<Int,Any>>()
        repeat(50) {
            if(random.nextBoolean()) {
                val next=random.nextBoolean()
                if(next!=access)epoch++
                f.observeReadAccess(next);access=next
            } else {
                val next=routes.random(random)
                if(next!=route && route in listOf("dateRepair","sort","compare"))epoch++
                f.onRouteChange(route,next);route=next
            }
            val token=f.capture()
            check((token!=null)==access)
            if(token!=null){check(f.matches(token));old.add(epoch to token)}
            check(!f.matches(null))
            check(old.all{(e,t)->f.matches(t)==(access&&epoch==e)})
            check(!RepairVisitFence(access).matches(token))
            visitCases++
        }
    }
    println("J_POLICY_PASS pair=$pairCases progress=$progressCases visit=$visitCases seed=122")
}
```

### J-COLOR-01 — declared palette contrast

Exact OrganizerTheme.kt blob `0f511a23159acc6443592f66ac2d85f8271cea33`. JS extracted explicit opaque sRGB hex colors plus Color.White from both lightColorScheme/darkColorScheme definitions and computed WCAG relative luminance (c <= .04045 ? c/12.92 : ((c+.055)/1.055)^2.4; weights .2126/.7152/.0722; ratio (Lmax+.05)/(Lmin+.05)). 13 conventional role pairings/theme: primary/secondary/tertiary and matching on-colors, respective container/on-colors, background/onBackground, surface/onSurface, surfaceVariant/onSurfaceVariant, error/onError and errorContainer/onErrorContainer, inverseSurface/inverseOnSurface and inversePrimary. Also 35 combinations/theme of onSurface/onSurfaceVariant/primary/error/tertiary against surface/background and five surfaceContainer levels. Some pairings overlap across the two sets; 96 evaluated comparisons, not 96 distinct actual UI states. Light conventional minimum onSurfaceVariant/surfaceVariant 5.661, expanded minimum tertiary/surfaceContainerHighest 5.141. Dark conventional minimum inversePrimary/inverseSurface 6.241, expanded minimum onSurfaceVariant/surfaceContainerHighest 6.947. All 96 >=4.5. AC-02 and VI-02 remain PARTIAL because actual text alpha, disabled states, photos/scrims, custom roles, system bar transitions (V237-01), focus and all real composited combinations have not been independently measured. No visual change proposed.

A2 checkpoint J: 1/5 audit milestones, Phase 1/4. Sixteen additional complete owner texts and four targeted source slices reviewed; owner inventory TARGETED-H=11, A2-REFERENCED=18, FULL-I=9, FULL-H=10, H1-ONLY=35, FULL-J=16, TARGETED-J=4, 103 exact blob identities. J-TEST-01 isolated exact-blob Kotlin checks: 73840 pair reorder policy cases, 5300 progress/stop cases, 10000 visit-fence transitions (89140 total) PASS. J-COLOR-01 calculated 96 declared opaque theme role/surface contrast pairs, all >=4.5:1, minimum 5.141:1 light and 6.241:1 dark across combined pair sets; actual composited UI/accessibility not verified. Source review of read-only date scan, XMP bounds, journal/receipt evidence, native consent lifecycle, date selection, Review filters and pair gestures found no additional substantiated correction in inspected scope. All three groups remain open for validation. 122-ID matrix unchanged PASS=4/PARTIAL=102/NE=12/NA=4/FAIL=0/NR=0/EX=0. No new app code, tests, CI, version, APK or release changes. Checkout/Gradle/SDK/emulator unavailable. Next A2 remaining independent owners, actual accessibility/compatibility, resolved dependency graph and representative performance, then exact pre-CI gates. No user action required.


## 2026-12-29 — A2 checkpoint K / candidate delta, repair evidence, hosted validation

**A2 OPEN — 1/5 milestones.** The owner explicitly directs autonomous execution using available tools and GitHub, without waiting for a local emulator or asking them for setup. Interpret this as authorization to use the established integrated hosted validation after feasible source/delta preflight, not to waive independent source/criterion, native, visual, performance, security, accessibility, post-CI or release gates. All known approved corrections are committed. Execute the nine existing required lanes together, not a series of per-fix CI runs. A2 and A3 remain open until all actionable findings and evidence are reconciled; A4 evidence collection may begin in parallel. No final APK/release dispatch.

### D9 — exact candidate preflight before added diagnostic

- `7072547ee61ed62bb1366759865cc9798781d7b0` vs exact audited baseline `893c098f9d0771592348ddc733e92386c19660f9`: complete recursive trees, no truncation; 327 vs 324 blobs, 21 differing paths (5 production Kotlin, 4 test Kotlin, 3 workflow, 9 documentation/mockups), 306 identical baseline blobs; no removal. Compare API 24 ahead, 0 behind. H1 documented a complete 129-file source/resource/configuration read and route/adversarial matrix against the baseline. Reuse unchanged exact evidence plus new standard-specific review, not a new whole-app PASS.
- Read all patches in the twelve changed code/test/workflow paths. Action pins preserve previously executed full SHAs; no original workflow command, input, permission, signing step, trigger or gate changed by G-SEC-01. G-UX-01 changes only primary-label expression and identical secondary suppression; current FolderPicker uses the same keys, search, stateDescription, click handlers, counts and distinct aliases. Native test adds exact merged path count to original state checks, no weakened safety assertions. Current OrganizerMotion targeted excerpt confirms foundation accessible click remains the click owner; actual merged node behavior must be observed in native test, not assumed.
- G-UX-02 changes only result partition/wording, the already-consumed request's denied/cancelled reason, fallback reason and item labels. Pending request identity fence, short-circuit before grant/provider checks, actual selected rows, durable journal, consent authority and write path unchanged. UNCHANGED is only returned by executeRepairPlan after exact pre-intent original readback and PREPARED→UNCHANGED transition, so "no rename performed" is supported. Existing replay/stale REFUSED checks retained; denial tests updated to new distinct reason, old successful message unchanged. Existing date and burst tests remain method-identical.
- Compared complete current/baseline changed test texts using @Test method declarations: MediaStoreDeviceTest 55/55 unchanged; DateRepairTest 1/1 unchanged; RepairForeignCapabilityProbe and RepairBurstOutcomeChecks helper files have zero @Test declarations in both versions. All other test blobs and inventory/fixture scripts unchanged. Prior actual 218 JVM / 42+31+1 connected inventory expected by unchanged workflow and scripts; fresh compiled identity gates mandatory. Repair helper case count 1265 validated in G, not extra Gradle method identities. No new Android tests executed in K.
- Re-read existing preflight guide and source contracts, workflow, repair reusable workflow, release gate, build version (code27/name0.1.26), historical all nine successful jobs and 329 historical captures. Native fixture and host scripts unchanged; existing integrated lane retains compile/lint/manifest/JUnit/signature and host checks. Historical primary job duration 26.5 min, 100-minute job cap; new read-only evidence step bounded eight minutes and executes after tests. No current local checkout (actual git ls-remote DNS error), Gradle/adb/SDK unavailable; cannot execute full local preflight or claim host-only script PASS. Real full pinned compile and native evidence delegated to existing hosted workflow. No active/queued runs, no open PRs; ci-emulator initially exact baseline, main fast-forwardable. Recheck immediately before advance.
- Current remaining full independent audit gaps are explicitly retained in owner and criterion matrices. Do not equate exact unchanged identity, prior source audit, or current candidate delta review with closure of all new criteria.

### D10 — further complete source text review

Owner inventory: TARGETED-H=11, A2-REFERENCED=17, FULL-I=9, FULL-H=10, H1-ONLY=23, FULL-K=12, FULL-J=16, TARGETED-J=4, TARGETED-K=1; total 103. FULL-K counts twelve actual complete texts read, not full runtime or cross-owner certification.
- RepairInventoryIdentity/RepairRecoveryPolicy/RepairMutationPolicy/RepairTimestampEvidence: canonical URI/volume/positive ID, distinct device/inode, exact parent/incarnation/bytes, name/path/time and collision rules; no proof from mere file name or stage; valid plan distinguishes provider-only date, rename and legacy timestamp. Temporary timestamp only bounded planning/probe; no production enablement. Returned observation rejects scanner-outstanding and wrong incarnation. Timestamp transition matches previous/observed exact inventory and stages.
- RepairExecutionPolicy: ordered authorization and exact reviewed state before intent, prepared-no-write close only if exact original; rename/reindex single intent/return/verification, no fallback/retry/rollback; physical mutation possible failure remains unresolved. Legacy timestamp strategy restores only with its original exact guards. G-UX-02 presentation matches these terminal meanings.
- RepairConsentLifecycle: cancellation while waiting or executing lock runs exact-request cleanup under NonCancellable, rethrows; body/provider work not noncancellable. RepairDateBatchOutcome: disjoint five counts, per-item fresh receipt and final reproof, stop only at safe boundary, active interrupted item unresolved; no auto replay. RepairOperationHistory: presentation-only per-attempt rows not write authority. RepairDescriptorTimestampWriter: disabled UI prototype, exact held RW descriptor/grant/hashes/stat before modification, no truncation/path fallback; no expansion authorized.
- TrashNotificationPresentation: counts clamped consistently, progress represents checked not trashed; interrupted/partial distinct from success. VisualCopy: bounded dimensions, symmetric area sampling, exact aspect and local-color checks before comparison, resize fallback limited; no mutation authority. Actual classification accuracy is not established by code alone. BurstUngroupDialog: exact reviewed set, frozen selected frames, fresh callback guards, cancellation cleanup, explicit consent action; result rows distinguish unmatched/uncertain/not attempted; dialog text only. No new justified product or UI correction.
- Current A2 matrix remains PASS=4/PARTIAL=102/NE=12/NA=4/FAIL=0/NR=0/EX=0. Prior reports still represent historical checkpoints. Additional source evidence informs RE-01/02/03/04, SE-03/05/10/11, IN-03/04/06/12 and QA-02; no promotion without required evidence.

### K-CI-01 — read-only resolved dependency evidence

Append one connected-lane step after all existing emulator and report steps, only on ci-emulator and when JVM summary succeeded. Capture actual Gradle debugRuntimeClasspath, releaseRuntimeClasspath, and app buildEnvironment reports to runner temp + Actions log, bounded 120s each, overall 8min. No new dependencies, permissions, packages, secret access, publication, upload or product changes. Preserve existing mandatory steps exactly. Exit nonzero on unresolved FAILED marker, command failure or timeout; report marker means report captured, not complete SBOM or vulnerability clearance. Local shell syntax via bash -n, mock gradle resolved graph → three PASS markers; synthetic unresolved text and nonzero command exit both rejected with no PASS marker. Actual output DEPENDENCY_EVIDENCE_SHELL_PASS syntax=1 resolved_mock=3 unresolved_mock_rejected=1 command_failure_mock_rejected=1. These were mocked shell contract tests, not actual Gradle resolution. Actual CI reports must be read back and analyzed against applicable advisories. This is diagnostic evidence, not a fourth product correction group. Full YAML/runner/Gradle evaluation remains in CI. Existing release gate untouched.

A2 checkpoint K: 1/5 milestones. Phase 1/4 candidate source preflight and integrated hosted validation preparation. Owner explicitly directs autonomous execution with available tools and GitHub, no user setup or local-emulator wait. Exact baseline-to-candidate tree and full product/test/workflow delta reviewed; 12 additional complete Kotlin owner texts and one targeted excerpt recorded. G-SEC-01/G-UX-01/G-UX-02 known changes source implemented, all validation open. New read-only dependency evidence step appended to existing connected lane, shell syntax and three report/failure mock scenarios verified; real Gradle resolution NOT_RUN. No app, media, test, signing, version, or release changes. A2 and release gates remain OPEN/PENDING. Ready for deliberate single consolidated hosted run for the three implemented groups and evidence gathering, subject to ref/active-run readback. Prior full source/CI baseline supports unchanged paths; new independent coverage is not complete. Local checkout DNS, Gradle/SDK/emulator unavailable; execute actual Android gates on GitHub Actions, no user action. Continue remaining source, accessibility, compatibility, security and performance coverage before final sign-off.


## 2026-12-29 — checkpoint L / actual integrated hosted run #300

Phase 2/4 — hosted integrated Android validation and actual visual evidence collection, active. 1/5 audit milestones complete. #300 run 52553946008 exact candidate bce42b3c5b4a67e873c7a4c70910a37bd52b1450, in_progress, 9 of 9 required jobs in progress at readback. A2 independent criterion/owner assessment remains OPEN; all known approved product corrections committed, A3/A4/A5 not closed. New K-CI-01 read-only dependency report included. User requires autonomous tools/GitHub execution, no user setup; local emulator absence is no longer a reason to postpone hosted testing. No new test PASS or release gate changes. Do not redispatch while active; continue available source/evidence work. Fetch actual jobs/results/logs by run ID; diagnose any failure before changes or retry. G-SEC-01, G-UX-01 and G-UX-02 remain validation pending. Signed v0.1.26 unchanged.

Pre-dispatch live readback: main exact candidate; previous ci-emulator `893c098f9d0771592348ddc733e92386c19660f9` ancestor, 25 commits ahead and zero behind, no in-progress or queued runs; ci-release `d98f6fa5a3955c31cdc43a7d232aa39bb642f3e0` unchanged; audit directives PENDING. One nonforce expected-SHA branch update succeeded. Verified via Actions API [#300](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008), push on ci-emulator, candidate exact SHA, status in_progress (not success). Jobs at readback:

| Job | Status | Conclusion |
|---|---|---|
| [Kotlin/Android validation (motion)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603264529) | in_progress | pending |
| [Kotlin/Android validation (viewport / large-text)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603264755) | in_progress | pending |
| [repair-acceptance / characterize (burst-batch)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265001) | in_progress | pending |
| [Kotlin/Android validation (connected-extra)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265022) | in_progress | pending |
| [Kotlin/Android validation (recovery)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265030) | in_progress | pending |
| [Kotlin/Android validation (viewport / standard)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265092) | in_progress | pending |
| [Kotlin/Android validation (connected)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265277) | in_progress | pending |
| [repair-acceptance / characterize (reindex-recovery-restart)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265695) | in_progress | pending |
| [repair-acceptance / characterize (date-batch)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265773) | in_progress | pending |
| [repair-acceptance / targeted-jvm](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603266891) | completed | skipped |

Actual integrated build, Gradle tests, native/runtime/visual, and resolved dependency output are pending until their logs are available. The intentionally skipped targeted-jvm job is not required in the integrated trigger. Preserve exact candidate; this checkpoint is documentation-only, no extra CI dispatch. Remaining 122-ID assessment and post-CI deep review mandatory; do not close criteria on launch alone. No media or release action for the user.


## 2026-12-29 — checkpoint M / independent owner review during #300

Phase 2/4, 1/5 milestones. A2 checkpoint M: 16 additional complete Kotlin owner texts and one targeted owner review; TARGETED-H=11, A2-REFERENCED=17, FULL-I=9, FULL-H=10, FULL-M=16, FULL-K=12, FULL-J=16, H1-ONLY=6, TARGETED-J=4, TARGETED-M=1, TARGETED-K=1. CI #300 exact bce42b3: 1/9 required jobs successful, 0 failed, 8 in progress at readback. No new justified product correction in reviewed scope; all three correction groups remain validation pending. Matrix unchanged PASS=4/PARTIAL=102/NE=12/NA=4. No new product code/test/CI dispatch/release. Continue remaining independent owner and workflow coverage, actual runtime/visual/advisory/performance evidence. No user action.

- StorageAccounting/StorageUsage: disjoint screenshot/image/video classification, inclusive photo summary, saturating byte totals, reconciled primary-volume disk segments only when indexed bytes fit, unknown-size counters, cancellation-aware off-main aggregation; debug disk logs aggregate only. FolderTree: ancestors accumulated once per accessible photo, bounded visual indentation, stable newest/direct cover choice; no new filesystem authority.
- DuplicateFolders: exact atoms reject overlap/incomplete membership; plans retain one copy per canonical set, ranked folders resolve once per set; two-folder projection checks other usable copies; hash candidates open actual original descriptors, bounded buffer, cache key ties provider generation and descriptor inode/stat including ns, full hash before decision, late changes invalidate whole atom. Pair projection may intentionally keep neither only under separate acknowledged UI and later Android confirmation; not a claim every decision preserves a copy. Pair enumeration can grow quadratically across folders for a single atom; representative workload evidence still required rather than speculative rewrite.
- DuplicateFolderDecisionDialog: explicit four choices, acknowledgment when keeping neither, current pending/review identity and outside-copy protection, local decision save distinct from media trash. DuplicateKeepPlanDialog targeted first and later slices: per-copy/priority controls, keep-at-least-one, exact pending/review snapshots, explicit impact and separate review confirmation. No complete source claim for latter because earlier output was truncated.
- PhotoDifference/PhotoRegistration: bounded raster dimensions, conservative global translation/rotation/crop, rejection of ambiguity and insufficient texture/support; output masks in original coordinates, no local warp/inpainting or write authority. Heatmap verified alignment distinct from strict visual copy. Cancellation checks throughout major loops; representative accuracy, resource/timing on diverse real-world synthetic fixtures still pending, not guaranteed by static bounds.
- RepairBurstBatch: immutable reviewed same-directory Samsung sequence, bounded selected/tracked peers, distinct physical identities, collision-safe exact target, only contiguous verified prefix may extend expected state. No inferred permission or replay.
- CalendarRangeDialog/CompactControls/SortAlbumJumpDialog/SourceAlbumSheet: bounded date choices, explicit apply/cancel, native menu/selection semantics, cursor-only browse with latest membership/ready checks, local SAF folder matches exact eligible volume/path without persistent grants, distinct unavailable/empty/error states. Calendar 42dp nominal cells remain actual hit geometry question, not proven defect or PASS; large-text, keyboard, screen reader and adaptive coverage remain open. No new UX proposal.
- Entities: stable Room identities, queue evidence, local review/progress and journal receipts separate from authorization; no schema change. OperationHistoryPresentation: matches journal by item identity, unknown or incomplete results not promoted; verified needs corresponding terminal journal. ConfigTransferDialog: one-shot picker, main-owned draft, bounded input/strict UTF8, explicit review and additive import callback fence; appearance persistence distinguished, partial export warning, 50-entry preview disclosure. OperationNotification: per-attempt immutable explicit private receiver, one-shot cancel token, delayed/throttled progress, channel user controls and private visibility; cancellation retires state, does not imply durable process survival. No additional substantiated correction. Runtime privacy, latency, notification semantics and failure evidence remain pending.

#300 job readback (current exact candidate, not final):

| Job | Status | Conclusion |
|---|---|---|
| [Kotlin/Android validation (motion)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603264529) | in_progress | pending |
| [Kotlin/Android validation (viewport / large-text)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603264755) | in_progress | pending |
| [repair-acceptance / characterize (burst-batch)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265001) | in_progress | pending |
| [Kotlin/Android validation (connected-extra)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265022) | in_progress | pending |
| [Kotlin/Android validation (recovery)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265030) | in_progress | pending |
| [Kotlin/Android validation (viewport / standard)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265092) | in_progress | pending |
| [Kotlin/Android validation (connected)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265277) | in_progress | pending |
| [repair-acceptance / characterize (reindex-recovery-restart)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265695) | completed | success |
| [repair-acceptance / characterize (date-batch)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265773) | in_progress | pending |

No new tests run outside the hosted run this checkpoint; actual CI completion not inferred. No duplicate CI or signed release. Remaining H1-only files and prior targeted/A2-referenced owner scopes explicitly open.


## 2026-12-29 — checkpoint N / actual candidate JVM and Burst/reindex runtime evidence

Phase 2/4 — hosted Android and visual validation, 1/5 audit milestones. Checkpoint N: #300 candidate bce42b3 exact-source compile/lint/merged release manifest/compiled AndroidJUnit4 signatures and JVM 218/218 PASS, zero failures/errors/skips/missing/unexpected/duplicates. Burst-batch and reindex-recovery-restart required jobs PASS, actual native logs and all 9 new Burst captures independently reviewed; G-UX-02 approved denial wording confirmed in rendered dialog/snackbar, native denial/selected-only/stop/replay and bytes/dates/peers safeguards PASS in Burst lane. G-UX-02 partial integrated validation only; overall closure still pending. Required jobs at readback 3/9 successful, 0 failed, 6 in progress. 64 complete Kotlin owner texts, 34 partial/referenced, 5 prior-only out of 103 (includes 17 reviewed at M and PhotoGestures at N). Standards matrix unchanged PASS=4/PARTIAL=102/NE=12/NA=4. No new code/test/CI dispatch/release; main docs-only, signed v0.1.26 unchanged. Next: review remaining owner scopes, actual remaining CI results, visual/accessibility/performance and dependency/advisory evidence, then deep audit. No user action.

**Actual run:** [#300](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008), immutable candidate bce42b3c5b4a67e873c7a4c70910a37bd52b1450. Primary job [162603265277](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265277) Jobs API confirms these completed successful steps:
- Compile app, unit and instrumented Kotlin and lint (no APK)
- Verify final merged release manifest (no APK)
- Check compiled AndroidJUnit4 test method signatures
- Run JVM unit tests (no APK)
- JVM evidence tests=218 failures=0 errors=0 skipped=0
- JVM test inventory expected=218 actual=218 missing=0 unexpected=0 duplicates=0 integrity=PASS

**Reindex recovery [162603265695](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265695):** actual logs: D24_RECOVERY_HOST_CASES passed=92 positive=4 negative=88; two successful one-test instrumentation invocations; FOREIGN_RECOVERY_DENIAL unchanged=true no_journal=true; FOREIGN_RECOVERY_STOP stage=REINDEX_RETURNED writes=1 terminal_refused=true; D24_RECOVERY_RESTART same_boot=true app_stopped=true; FOREIGN_RECOVERY_REOPEN exact_returned=true selected_grant=absent peer_grant=absent; FOREIGN_RECOVERY_REFUSALS intent_legacy_busy_corrupt=true unchanged=true; FOREIGN_RECOVERY_CLOSED terminal=VERIFIED exact_generation=true grant_unchanged=true replay_refused=true explicit_recheck=true stale_guard_refused=true prepared_no_write=true; FOREIGN_RECOVERY_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true reboot_resume=false external_samsung=NOT_RUN. Supported actual provider scope only, not physical OEM/reboot proof.

**Burst [162603265001](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265001):** D24_BATCH_KILL_HOST_CASES passed=194 positive=3 negative=191; actual instrumentation OK (1 test), exit -1 success code. subset=1/1 and all=2/2 verified, real selected-only grants and replay refusal; native denial unchanged/no journal; review-change and user-stop each 1 verified +1 not_run, exact and replay refused. FOREIGN_BURST_STOP_UI actual_click=true stale_token_refused=true no_write=true no_journal=true exact=true; FOREIGN_BURST_MAIN_UI cancelled_review=true denial_unchanged=true explicit_reselection=true selected_verified=1 peers_unchanged=2 journal_verified=1 external_samsung=NOT_RUN recovery_gate=true compare_available=true post_rename_no_group=true relaunch_separate_cards=3. FOREIGN_BURST_BATCH_PROBE subset=true all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true. All nine actual WebP captures decoded and inspected (D24_BURST_SELECTED, REVIEW, RECOVERY_BLOCKED, CONSENT, DENIED, RUNNING, STOP_REQUESTED, VERIFIED, RESCANNED). DENIED dialog and snackbar now correctly say "Burst ungroup permission denied or cancelled. 0 verified · 1 not attempted." per-item "Not attempted" remains. No clipping in observed dialog; success wording unchanged, progress/stop/confirmation visual structure retained. This meets the observed native denial UI and safety acceptance portion of G-UX-02; do not close integrated group, all adaptive/accessibility or all 122 criteria yet. #299 329 historical captures are separate from #300 new 9/329 expected inventory; current run not complete.

**G-SEC-01:** pinned actions ran successfully in two completed jobs and primary compile/JVM so far; runner log explicitly warns Node20-targeting actions forced to Node24, consistent with prior source review. No execution failure attributable to this in completed lanes; maintain separate compatibility/advisory review, no speculative upgrades. Actual dependency reports still pending. Release action not executed.

**D11:** PhotoGestures complete text exact blob cd38b673988d7f3d90a1bd9024bfee211e1b2046 read. Single arbitration with consumed/cancelled events, long press retires tap/swipe, two-finger interruption prevents swipe decision, transform-only remainder, preview fit drag delegated, finally cancels active uncommitted swipe. Focal pan bounded to fitted bitmap, scale 1..5, shared normalized transform across A/B sources. No new justified correction, actual motion lane required. Five remaining H1-only files and earlier targeted/referenced scopes not independently closed. No new source or test changes in N.

Latest required jobs at readback:

| Job | Status | Conclusion |
|---|---|---|
| [Kotlin/Android validation (motion)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603264529) | in_progress | pending |
| [Kotlin/Android validation (viewport / large-text)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603264755) | in_progress | pending |
| [repair-acceptance / characterize (burst-batch)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265001) | completed | success |
| [Kotlin/Android validation (connected-extra)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265022) | in_progress | pending |
| [Kotlin/Android validation (recovery)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265030) | in_progress | pending |
| [Kotlin/Android validation (viewport / standard)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265092) | in_progress | pending |
| [Kotlin/Android validation (connected)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265277) | in_progress | pending |
| [repair-acceptance / characterize (reindex-recovery-restart)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265695) | completed | success |
| [repair-acceptance / characterize (date-batch)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265773) | completed | success |

All current audit/release directives remain PENDING until exact integrated and independent evidence reconciled. No user intervention or new CI dispatch.


## 2026-12-29 — checkpoint O / exact candidate Date and recovery evidence

Phase 2/4, 1/5 audit milestones. Checkpoint O: exact candidate #300 Date batch and general Recovery jobs PASS, actual logs and all 16 additional screenshots independently reviewed (25 new captures total including Burst). All nine recovery stages PASS; selected-only, live grant revocation, actual restart, three-photo queue, foreign shared path phases and storage layouts verified on synthetic fixtures. Date selected-only 2/2 verified; denial unchanged/no journal; review-change/user-stop 1 verified +1 not_run; original bytes/dates/peers preserved, relaunch/rescan and unrelated Review Undo verified. Compile/lint/manifest/signatures and JVM 218/218 remain PASS. Required jobs at readback 4/9 successful, 0 failed, 5 in progress. No new product issue established in these reviewed screens/paths, no new product code or CI dispatch. All integrated validation and whole-app review gates remain pending. Owner coverage 64 complete, 34 partial/referenced, 5 prior-only; 122-ID matrix unchanged. No user action.

**Date batch [162603265773](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265773)** actual log OK (1 test); FOREIGN_DATE_BATCH_DENIAL scenario=all unchanged=true no_journal=true replay_refused=true; all selected=2 verified=2 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true; review-change and user-stop selected=2 verified=1 not_run=1 exact=true; FOREIGN_DATE_STOP_UI actual_click=true stale_token_refused=true no_write=true no_journal=true exact=true; FOREIGN_DATE_MAIN_UI recreate_review=true denial_unchanged=true explicit_rescan=true selected_verified=2 peers_unchanged=2 journal_verified=2 recovery_gate=true unrelated_review_undo=true post_repair_rescan=true cross_route_retained=true relaunch_actual_dates=true; FOREIGN_DATE_BATCH_PROBE all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true external_samsung=NOT_RUN. All nine rendered WebP frames inspected: D24_DATE_RECOVERY_BLOCKED, SELECTED, REVIEW, CONSENT, DENIED, RUNNING, STOP_REQUESTED, VERIFIED, RESCANNED. Explicit selected scope and dates, exact consent, denial reason/no retained approval, provisional progress and safe-stop semantics, final evidence/re-scan all visually coherent; no new justified visual change. Actual device support is bounded to tested provider; external Samsung Gallery NOT_RUN.

**Recovery [162603265030](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265030)** actual nine stages boot=PASS prepare=PASS force_stop=PASS three_photo=PASS pre_provider=PASS selected=PASS revoke=PASS live_revoke=PASS screenshots=PASS. M06_THREE_PHOTO_RESTART_PASS synthetic three-photo queue, two moves, EXIF and original bytes; M06_REAL_SELECTED_PHOTOS_PASS one of two separate-UID synthetic JPEGs, A11 limited move rejected; SPC_OWNED_PATH_OFF_ON_REVOKED_PASS three independent real-Android phases; M06_LIVE_CONSENT_REVOKE_PASS real OS modal open, no approval, durable Room and original JPEG; M06_STORAGE_LAYOUT_PASS LIMITED and FULL stacked 7 labels with measured bounds. Seven new captures independently inspected (M06_DENIED, M06_LIMITED, M06_FULL, M07_EDITOR, M07_SETTINGS, M07_REVIEW_EMPTY, M07_SORT_EMPTY). Access denial, photo/video separate access, limited scope labels, pending/settings access, disabled invalid Save, explicit storage and empty states preserved. Settings capture is compressed; cannot infer quantitative contrast or accessibility from it. Total candidate captures independently inspected in #300: 25. Historical #299 329 separate; do not claim new complete visual gate.

Readback of required jobs:

| Job | Status | Conclusion |
|---|---|---|
| [Kotlin/Android validation (motion)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603264529) | in_progress | pending |
| [Kotlin/Android validation (viewport / large-text)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603264755) | in_progress | pending |
| [repair-acceptance / characterize (burst-batch)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265001) | completed | success |
| [Kotlin/Android validation (connected-extra)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265022) | in_progress | pending |
| [Kotlin/Android validation (recovery)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265030) | completed | success |
| [Kotlin/Android validation (viewport / standard)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265092) | in_progress | pending |
| [Kotlin/Android validation (connected)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265277) | in_progress | pending |
| [repair-acceptance / characterize (reindex-recovery-restart)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265695) | completed | success |
| [repair-acceptance / characterize (date-batch)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265773) | completed | success |

No new source, signing, release or workflow changes in O. All directives remain PENDING until exact candidate integrated tests, visual, 122-standard assessment and final re-audit reconcile. No user action; no duplicate dispatch.


## 2026-12-29 — checkpoint P / #300 final result and G-UX-01 regression test observation

Phase 2/4, 1/5 milestones. #300 completed FAILURE: 8/9 required jobs PASS, one connected-extra assertion failure (31 tests, 1 failure, exact inventory PASS); 218/218 JVM and 73/74 regular native tests passed. P-F01 / G-UX-01 validation defect: the added assertion counted text on the tagged row only; actual failure log shows distinct TextView labels and Included state, while native Compose exports unmerged descendants (existing NativeActionEvidence contract). Product defect is not established by this result. Corrected only the test to inspect one fresh exact tagged row subtree, count actual visible path occurrences, require its expected state and two consecutive coherent samples; original media/rule/state and interaction assertions preserved. No production code change; corrected test NOT_RUN. All release/audit gates remain PENDING. G-UX-02 actual native denial and repair checks PASS; G-SEC-01 all prior pinned-action executions reached their job stages; integrated closure pending. Actual dependency reports debug/release/build captured without FAILED marker; advisory analysis pending. No new dispatch in this checkpoint; reconcile remaining evidence before consolidated exact-source rerun. No user action.

### P-F01 — G-UX-01 validation failure, not yet closed

[Actual #300 connected-extra log](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265022): FAILED MediaStoreDeviceTest.settingsTreeCanIncludeAndReexcludeOneSubtreeWithoutMutatingMedia: IllegalStateException at MediaStoreDeviceTest.kt:3612, Missing state Included or unique canonical path for Pictures/M06Tree379524360425/. Diagnostic foreground is the app, labels show the parent path once followed by its count and Included, and distinct child paths. The original newly added observer read only observed.text on the tagged action parent. Existing NativeActionEvidence.kt explicitly documents unmerged native tree and checks associated visible descendants. The trace is consistent with split text; does not establish a duplicate visual label or prove product acceptance. New test counts visible text occurrences only within the refreshed exact row subtree, requires unique row, enabled/clickable/visible, same-row state and exact one path in two successive samples. Missing child makes sample invalid rather than ignoring unknown text. Does not count other rows or accept a global label. No test method identity changed; no retry or state mutation in observation; original rule/bytes/metadata and interaction checks unchanged. Corrected native test must actually execute and pass; failure retained as blocking evidence. Scope QA-02/QA-07, UX G-UX-01. No new product change or approval needed for correcting evidence collection.

### Final #300 evidence

Eight required jobs successful: primary 42/42, motion 1/1, standard and large-text viewport, general recovery, Date, Burst, reindex-recovery-restart. Connected-extra 30/31 passed, one actual failure; exact 31 inventory, no skips/errors/missing/unexpected/duplicates. 218/218 JVM PASS. Primary actual A05 fixture markers: 49 rows, scan ms 55,24,18; thumbnail12 ms 310,105; max bytes 1228800; preview 171ms/1396736 bytes; PSS before/after 108492/108257 KiB; JPEG 2592798 bytes, SHA256 20ms, verified move 303ms. Baseline #299 scan 62,17,19; thumbnail 302,176; preview 116; PSS 108062/108296; SHA256 28; move 290. Single-run synthetic times vary and do not establish significant regression or large-gallery performance. Compare actual screenshots in successful lanes; failed extra lane screenshots NOT_RUN, so current full visual gate incomplete. Primary log includes SPC_DEPENDENCY_REPORT_BEGIN/PASS for debug (833 lines), release (757 lines) and build (25 lines), no unresolved FAILED marker. Actual resolved protobuf-javalite 4.26.1 -> 4.27.5, MediaPipe tasks-vision/core 1.1.0, AndroidSVG 1.4, Room 2.8.5, coroutines 1.11.0. Build report is app buildEnvironment only, not a complete plugin SBOM. Full advisory and provenance clearance not inferred. Candidate source bce42b3; P changes test/docs only, not product. All previous PASS results remain evidence on prior exact candidate, not on the new test revision until mandatory gates reconcile.


## 2026-12-29 — checkpoint Q / A2-SEC-02 — confirmed affected transitive Guava version

Phase 2/4, 1/5 milestones. Checkpoint Q / new supply-chain finding A2-SEC-02 (G-SEC-02): actual #300 resolved release/debug graph contains MediaPipe transitive Guava 27.0.1-android, in published affected ranges for CVE-2020-8908 and CVE-2023-2976; upstream also released 2026 deserialization and collection hash-flood fixes. Version exposure confirmed; application exploitability not established. Narrow existing Gradle constraint style selects minimum 33.8.0-android; no MediaPipe, Kotlin, SDK, database, permissions or app logic changes. Actual candidate resolution and regression tests NOT_RUN. Extend existing dependency report to root plus app buildEnvironment (prior app report alone had no dependencies). No extra CI jobs. P-F01 scoped test-only correction committed; #300 8/9 remains failed. Four groups source implemented, all integrated validation open. New G-SEC-02 included in next single consolidated rerun. All current audit/release gates PENDING, signed v0.1.26 unchanged. No user action.

**Evidence:** [#300 primary actual Gradle report](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265277), debug and release runtime: com.google.mediapipe:tasks-vision:1.1.0 -> com.google.guava:guava:27.0.1-android, 139 coordinate entries parsed from the release graph (includes BOMs/constraints/variants; not an artifact SBOM), protobuf resolves 4.27.5 as intended. No FAILED marker. app buildEnvironment reported no dependencies, so root graph not captured. Upstream [CVE-2020-8908](https://github.com/advisories/GHSA-5mg8-w23w-74h3) and [CVE-2023-2976](https://github.com/advisories/GHSA-7g45-4rm6-3mm3) include this version in affected ranges; vulnerable temporary-file operations and platform/app-private directory conditions matter. [CVE-2026-102554](https://github.com/google/guava/security/advisories/GHSA-xxph-c9ww-hj94) concerns untrusted native Java deserialization, upstream reports potentially affected earlier versions but did not test each older release, fixed in 33.7.2. [Official 33.8.0 release](https://github.com/google/guava/releases/tag/v33.8.0) additionally records CVE-2026-118042 hash-flood defense and exact Android artifact, and a known ForwardingMap.StandardValues API caveat. Repository code-search queries ObjectInputStream, com.google.common, FileBackedOutputStream, HashBiMap, LinkedHashMultimap returned no hits; not exhaustive binary/call-graph proof (batched full-source scan exceeded connector call limit). No claim of an exploitable app path or actual incident. Severity Medium dependency exposure / exploitability unproven, high confidence in resolved version and affected ranges. Use existing protobuf constraint pattern, Android flavor, no forced graph or general updates. Choice made autonomously under safe security-correction scope; rationale is concrete version exposure plus newer fixes, balanced against real transitive ABI/runtime regression risk. Full exact-source candidate build/JVM/native and media-analysis, original-digest, provider and visual regression must pass before closure; confirm actual resolved debug/release variant and related failureaccess/annotations, compare dependency reports, no regression or unsupported manifest change. Root buildEnvironment added to same report command, no new job, no new permissions/credentials. Current 122-ID SE-13 criterion remains PARTIAL. Complete advisory coverage including native artifacts and build tools remains open. Do not equate this narrow constraint with all-dependency clearance.


## 2026-12-29 — checkpoint R / second integrated candidate preflight

Phase 2/4, 1/5 milestones. Checkpoint R / consolidated rerun preflight: actual #300 8/9 required jobs successful, one folder test observer failure. P scoped correction and Q minimum patched Guava constraint committed; no new known deterministic failure requiring an additional product edit. Compared exact #300 candidate to current source: only scoped test observer, app Gradle constraint, one read-only dependency command and docs; all 55 test method identities of affected file unchanged. Isolated copied observer policy compiled and executed with node doubles via kotlinc: 12 cases PASS (split/merged, duplicates, wrong state, missing label/child, duplicate tag, disabled/nonclickable/invisible, null root). Not full-file or Android execution. Root plus app reports use explicit Gradle task paths. Local git ls-remote still DNS blocked; Gradle/SDK/emulator unavailable, full preflight NOT_RUN. Global advisory API rejected by connector; current public advisory review is bounded, not all-package clearance. No active/queued runs or open PRs at preflight, ci-emulator exact #300 candidate, ci-release immutable. One integrated rerun is necessary for the new source/test and dependency compatibility, not a blind retry of failed old SHA. Keep all required lanes, signatures, test/visual inventories and release gates; no new user action. Remaining source/criterion, advisory and post-CI evidence review continues; no final PASS or release authorization.

Actual host command: copied the exact new countPath/inspect/acceptance expression into a temporary Kotlin test with an AccessibilityNodeInfo double and independent expected outcomes, `kotlinc Check.kt -include-runtime -d check.jar`, `java -jar check.jar`, exit 0, `FOLDER_OBSERVER_POLICY_PASS cases=12`. This is a copied policy check, not exact full blob compilation and not Android execution. Observations must be validated on actual Compose tree. Existing source method inventory and fixtures unchanged. Guava change uses existing dependency-constraint pattern, Android variant and published upstream fixed version; actual selected variant and all tests need native hosted verification. Global reviewed-advisory endpoint `/advisories?ecosystem=maven&affects=...` rejected as unsupported by connector; no comprehensive scanner claim. Source compare prior candidate bce42b3 to Q f6f7273 showed ahead=6, behind=0, 6 changed paths, only 3 non-doc paths. Current R adds explicit root task path and reusable docs. No new app Kotlin or media code change. Historical #300 results retained, not new candidate PASS.


## 2026-12-29 — checkpoint S / actual consolidated second candidate CI

Phase 2/4 — hosted Android validation, 1/5 audit milestones. Checkpoint S: consolidated exact candidate #301 run 52564929632, SHA 174d25e37b93a02c53c1584468f05edd9828b7bb, status in_progress, conclusion pending. #300 remains 8/9 FAIL with 218/218 JVM and 73/74 regular native tests. Corrected exact-row subtree observer (P) and Guava minimum patched runtime constraint (Q) both included; root/app build reports included. No second parallel dispatch, all four groups remain open for full validation. Next actual #301 job/log readback, verify dependency versions and native exclusion-tree proof, reconcile remaining owner/criterion, advisory, visual/performance and final re-audit evidence. No signed APK/release; ci-release unchanged. No user action.

Pre-dispatch live readback: main candidate exact SHA; ci-emulator previously bce42b3c5b4a67e873c7a4c70910a37bd52b1450; fast-forward seven commits, zero behind; no active/queued runs; release branch d98f6fa5a3955c31cdc43a7d232aa39bb642f3e0 unchanged; all audit gates PENDING. One nonforce expected-SHA branch advance succeeded. [CI #301](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52564929632) confirmed by actual API, push on ci-emulator, exact candidate SHA and status in_progress. No new test outcome inferred from launch. This docs-only checkpoint does not advance CI again. Preserve #300 failure and actual partial positive evidence. No new source or release change.


## 2026-12-29 — checkpoint T / exact #301 integrated and visual reconciliation

Phase 3/4 — independent post-CI evidence reconciliation, 1/5 audit milestones complete. Checkpoint T: exact candidate #301 (52564929632, 174d25e) completed SUCCESS, all 9 required jobs PASS, 218/218 JVM and 74/74 regular native tests with zero failures/errors/skips/missing/unexpected/duplicate methods; separate optional targeted JVM job skipped by design. Actual 329/329 captures independently viewed (281 candidate, 48 code26 comparators), including both approved UX corrections, motion, recovery, Date/Burst and matched viewports. Both app graphs resolve Guava 33.8.0-android and protobuf-javalite 4.27.5. G-SEC-01/02 and G-UX-01/02 passed scoped integrated validation, not blanket audit/release closure. New T-PF-01 performance signal: median catalog scan 19→131ms and verified move 290→951ms across distinct hosted runners, no causal regression established; controlled comparison and risk disposition required. Existing V237-01 low transient system bar contrast remains. A2 64 full/34 partial/5 prior-only Kotlin owners; matrix 4 PASS/102 PARTIAL/12 NE/4 NA unchanged, not 122 criteria closed. Full applicable dependency advisory and accessibility/compatibility assessment, remaining owner/criterion reconciliation, performance investigation and A5 final independent sign-off open. No product/test/workflow/version/APK/release changes or CI dispatch. No user action.

### T1 — current integrated evidence
[Run #301](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52564929632), exact source `174d25e37b93a02c53c1584468f05edd9828b7bb`. Compile app/unit/instrumented Kotlin, lint, merged release manifest, method inventory, JVM 218/218, regular native 42+31+1/74, zero failures/errors/skips or missing/unexpected/duplicate identities. All nine required jobs success; optional targeted-JVM repair job skipped by trigger, not a missing required test. Actual native provider/consent/recovery markers confirmed in the logs.

| Job | Actual required result | Individually inspected WebP captures |
|---|---|---:|
| [Primary](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52564929632/job/162641552149) | PASS, JVM 218/218, native 42/42 | 107 |
| [Extra](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52564929632/job/162641551899) | PASS, native 31/31 | 83 |
| [Motion](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52564929632/job/162641551919) | PASS, native 1/1, launch and both directions | 18 |
| [Recovery](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52564929632/job/162641551783) | PASS, all nine stages | 7 |
| [Date batch](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52564929632/job/162641552570) | PASS, actual selected-only index repair | 9 |
| [Burst batch](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52564929632/job/162641556186) | PASS, actual selected-only rename | 9 |
| [Reindex restart](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52564929632/job/162641552382) | PASS, durable recovery and stale/replay refusal | 0 |
| [Standard viewport](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52564929632/job/162641552192) | PASS, 24 matched cases | 48 |
| [Large-text viewport](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52564929632/job/162641551274) | PASS, 24 matched cases | 48 |
| Total | 9/9 required | 329 |

The current candidate frames were individually decoded/viewed, not inferred from filenames, including the 48 baseline comparator frames within viewport lanes. Standard and large-text (1.3x) matched cases retain original image aspect, visible corner fiducials, controls and endpoint layout; the long names truncate under constrained width, as in baseline. Photos and All modes, portrait/landscape/square media, light/dark, pair and keep/trash included. This is not a comprehensive tablet/200%-text/older Android or actual screen reader certification.

G-UX-01: current native extra job passed the exact-row subtree count/state regression; actual exclusion tree shows each canonical path once where it is also the primary label, preserving hierarchy, counts, mixed/explicit state and visible long path wrapping. Distinct leaf/path display retained in ordinary folder selection. P-F01 prior failed observer is retained historically, not deleted or waived. G-UX-02: actual Burst denial dialog and snackbar report “Burst ungroup permission denied or cancelled. 0 verified · 1 not attempted.” Per-frame Not attempted and success text consistent, actual native subset/deny/stop/replay and bytes/dates/peers safeguards PASS. Independent 1265 outcome checks and integrated results support scoped acceptance. No claim about every possible alias/locale/assistive input state.

Actual Date selected verification=2, peers unchanged=2, journal verified=2; denial unchanged, explicit rescan, relaunch actual dates, cross-route retained and unrelated Review Undo; actual Burst selected verified=1, peers unchanged=2, journal verified=1; explicit reselection and relaunch separate cards=3. Reindex recovery terminal VERIFIED, exact generation, grant unchanged, replay refused, explicit recheck, stale guard refused, prepared-no-write. Native recovery verified three-photo restart, actual selected access and live revoke. No external Samsung Gallery claim. These are positive scoped acceptance results; final audit directives deliberately remain PENDING until post-CI sign-off and outstanding performance/security/owner/criterion evidence is reconciled.

V237-01 remains: transient launch/system-bar contrast in early Home/opening motion, not a new layout regression. A few synthetic fixture/OS-transition frames show bright moving media behind system icons or briefly blended empty-state text, not sufficient to establish new app-route defect or justify unapproved visual change. No quantitative contrast or accessibility guarantee from compressed screenshots. Existing full historical V237-01 evidence retained. All current recorded screen families were viewed: Home/storage/permissions/settings, setup/pair/selection/folder/exclusion, sort/filter/browse/undo/swipe, image/preview/Compare, scan/quality/duplicates, Review/Move/Trash/consent/notification/error/partial/stop, actual Date/Burst/recovery, motion and viewports. No additional substantive visual correction established in captured states.

### T2 — resolved dependency evidence
Primary actual SPC_DEPENDENCY_REPORT_BEGIN/PASS for debug, release, root/app build (832/756/362 log lines), zero FAILED. Both app graphs resolve com.google.guava:guava:27.0.1-android -> 33.8.0-android, failureaccess 1.0.3; protobuf-javalite 4.26.1 -> 4.27.5. G-SEC-02 scoped dependency selection and tested runtime compatibility PASS. G-SEC-01 pinned first-level action refs executed across the current integrated jobs successfully; signed release workflow not executed. Build graph separate from APK graph: AGP 9.5.0, Kotlin 2.4.21 plugin, KSP 2.3.14 and Guava 33.4.0-jre among transitive build inputs. Do not equate older build-tool dependency with app runtime or force upgrades without applicable advisory, trust-boundary and compatibility assessment. Full graph advisory review remains open (global advisory endpoint unavailable through connector); no all-package vulnerability clearance. No signing action.

### T-PF-01 — performance measurement signal, OPEN investigation (not confirmed product defect)
Actual A05_PROVIDER_PASS lines (same synthetic 49-row fixture and 2,592,798-byte original):

| Measurement | #299 baseline | #300 | #301 |
|---|---:|---:|---:|
| Catalog scan ms (three calls) | 62,17,19 | 55,24,18 | 183,53,131 |
| Median scan ms | 19 | 24 | 131 |
| 12 thumbnails ms (two passes) | 302,176 | 310,105 | 337,109 |
| Preview ms | 116 | 171 | 189 |
| SHA-256 ms | 28 | 20 | 21 |
| Verified move ms | 290 | 303 | 951 |
| PSS before/after KiB | 108062/108296 | 108492/108257 | 108775/108811 |

Sources [#299](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541079602), [#300](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265277), [#301](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52564929632/job/162641552149). Actual thumbnail bytes 1,228,800; preview bytes 1,396,736, byte fixture unchanged. Source MediaPerformanceDeviceTest.kt exact blob d621c04b9c343554ef7b7c97036bbe6bdada28cc: three timed loadPhotos calls, two direct resolver thumbnail loops, direct provider preview, single digest, single executeAfterConsent move including Room/provider verification and exact bytes/queue assertions. Times reported, not enforced by timing assertion. Median scan ~6.89x and verified move ~3.28x baseline; different hosted runners, only one move per run, no controlled causal A/B or large-library benchmark. PSS sample delta +36 KiB, not proof of no leak. Motion calibration and both-direction native PASS do not establish all performance. PF-02/PF-06 remain PARTIAL. Investigation acceptance: compare repeated baseline and candidate runs with same fixture, emulator configuration, runner conditions and explicit cold/warm ordering, preserve exact correctness and cleanup; isolate provider/Room/CPU variance and affected dependency if reproducible. Determine practical impact before any optimization. No unsupported attribution to Guava or user-approved changes, no arbitrary threshold or broad rewrite. Decide bounded next validation from existing CI harness after source/advisory reconciliation; no immediate redundant CI dispatch.

### Current gate disposition
Phase 3/4 active for independent post-CI reconciliation; Phase 2 actual required integrated jobs and complete visual inventory passed within tested scope. A1 alone complete; A2 remains open and A3/A4/A5 not closed until remaining evidence/risks addressed. Existing PENDING audit/release directives and historical blocking finding count retained conservatively pending final reconciliation, not evidence that the scoped tests failed. No product/test/workflow/source version change in T. No signed APK, release or workflow dispatch. Next: finish independent owner/criterion reconciliation (64 complete, 34 partial/referenced, 5 prior-only), applicable security/advisory review, T-PF-01, accessibility/compatibility and final A5. No user intervention or local setup.


## 2026-12-29 — checkpoint U / further independent post-CI assessment

Phase 3/4 — independent post-CI deep audit, 1/5 audit milestones complete. Checkpoint U: 18 additional exact current Kotlin owner texts fully reviewed; 82 full/16 partial/5 prior-only of 103. QA-07 criterion PASS (actual #301 integrated and fail-closed gate evidence), SE-17 PARTIAL (documented actual triage, reporting policy unverified); 122 criteria: 5 PASS/102 PARTIAL/11 NE/4 NA, no blanket sign-off. T-PF-01 historical A05 fixture comparison expanded: six earlier runs with exact same test blob and actual PASS marker show scan median 4–29ms, verified move 75–303ms; #301 131/951ms remains outlier. Same emulator binary; build and full native stage slower also; no causal regression proven. U-SEC-03 build-tool advisory exposure recorded: AGP graph Guava 33.4.0-jre, Commons Lang 3.16.0, jose4j 0.9.5, JDOM 2.0.6 match affected ranges; not in resolved app release graph at those versions, no exploitability or automatic classpath upgrade claimed. Remaining source owners, applicable advisory/secret/privacy/compatibility/accessibility assessment, causal performance evidence, A2/A3/A4/A5 closure and final sign-off remain open. No product/test/workflow/version/APK/release changes or CI dispatch. No user action.

### U1 — actual criterion closure, not release sign-off

QA-07 (recommendation: reproducible proportional CI/static quality gates preventing release with known critical failures): #301 exact integrated candidate compile/lint/merged manifest/JVM and nine required job readback already established in T; primary job 162641552149 actual step "Test compact CI evidence summaries (no APK)" SUCCESS includes tools/test-audit-gate.py. Current exact gate source independently read: requires unique PASS/VERIFIED directives and zero blocking findings, audited ancestor SHA and no app/fixture/build/workflow/tools delta; deliberate current-main release ref/event only. Six host gate test cases cover exact pass/document-only delta, required ref, duplicate/pending directives, whole-app gate, both physical acceptance gates, missing/changed source. Current report remains PENDING. Criterion PASS is justified without signing a new APK. SE-17 moves NE→PARTIAL because actual documented vulnerability triage/mitigations and evidence workflow exist; no verified reporting channel/complete policy. No other criterion promoted.

### U2 — T-PF-01 historical evidence and limits

Actual exact A05 marker and same test blob `d621c04b9c343554ef7b7c97036bbe6bdada28cc`, same 49/49 rows, 2,592,798-byte original and 1,228,800/1,396,736 thumbnail/preview bytes. Prior runs can have different product source or failing unrelated jobs: these are observations of that fixture, not whole-run PASS or controlled comparison.

| Run / primary log | scan ms | median | thumbnails ms | preview ms | hash ms | verified move ms |
|---|---|---:|---|---:|---:|---:|
| [#293](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/50749083869/job/156601601378) | 16,4,4 | 4 | 76,20 | 38 | 10 | 87 |
| [#294](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/50767248161/job/156693655975) | 35,29,15 | 29 | 196,46 | 83 | 15 | 168 |
| [#296](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/50850442138/job/156945730663) | 36,18,27 | 27 | 300,75 | 147 | 13 | 233 |
| [#298](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/50998122449/job/157444441433) | 24,6,9 | 9 | 120,38 | 51 | 9 | 75 |
| [#299](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/51026996233/job/157541079602) | 62,17,19 | 19 | 302,176 | 116 | 28 | 290 |
| [#300](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52553946008/job/162603265277) | 55,24,18 | 24 | 310,105 | 171 | 20 | 303 |
| [#301](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/52564929632/job/162641552149) | 183,53,131 | 131 | 337,109 | 189 | 21 | 951 |

#295/#297 primary logs lacked A05 PASS marker and are excluded, not imputed. Earlier fixture-identical #293–300 measurement range is broad even before the Guava change: scan median 4–29ms, move 75–303ms. #301 is still a large outlier, approximately 4.5x previous highest scan median and 3.14x previous highest move. #298/#299/#300/#301 primary log all report Android emulator executable 37.3.10.0 build 16970787. End of compile/lint stage reported 3m57s/4m7s/4m49s/5m29s respectively in these logs; final native build/test stage 11m57s/12m7s/13m48s/15m31s. General slower runner workload is a plausible contributor, not causal proof. SHA-256 faster than baseline and second thumbnail pass faster; no uniform slowdown inference. Exact Git compare #299 `893c098f` to #301 `174d25e` confirms unchanged MediaCatalog, MediaOperations, AppDatabase, core fixture source, schema and SDK; changed production Kotlin owners are FolderPicker, RepairBurstOutcome, RepairConsentCoordinator, BurstUngroupDialog and OrganizerViewModel (scoped UI/receipt changes), plus app Gradle Guava constraint and validation/test/docs. No direct scan/move algorithm change. Resolved dependency effect, warm-up, provider I/O and host variability remain confounded.

Disposition: T-PF-01 remains investigation, not a confirmed product defect and not accepted as no regression. Use existing unchanged fixture for a bounded controlled baseline-versus-candidate comparison with the same runner/emulator configuration, separately built exact revisions, same fixture bytes, clean synthetic data and balanced repeated order, preserve all original identity/digest/queue and cleanup assertions. Record per-call times, median/spread and provider/host conditions; no blanket absolute emulator SLA, no repeat whole integrated nine jobs purely for this one signal. A dedicated native measurement is justified only after remaining independent work and preflight, under the existing indispensable-runtime exception; no new run or new test harness is claimed here.

### U3 — build-only dependency exposure, SE-13/SE-14, investigation U-SEC-03

Actual #301 primary SPC_DEPENDENCY_REPORT_BEGIN/PASS release and build graphs re-examined. Runtime Guava 33.8.0-android remains selected via MediaPipe; protobuf-javalite 4.27.5. Build classpath under AGP 9.5.0 contains distinct dependencies (not application runtime coordinates below). Public advisories verified 2026-12-29:

| Resolved build-only component | Published advisory / affected range | First fixed version in consulted advisory | Required exposure review |
|---|---|---|---|
| Guava 33.4.0-jre | [GHSA-xxph-c9ww-hj94 / CVE-2026-102554](https://github.com/google/guava/security/advisories/GHSA-xxph-c9ww-hj94), affected 4.0 through 33.7.1-jre | 33.7.2-android or later according to advisory; preserve JRE variant for build if a mitigation is needed | Native deserialization of attacker-influenced serialized input |
| commons-lang3 3.16.0 | [GHSA-j288-q9x7-2f5v / CVE-2025-48924](https://github.com/advisories/GHSA-j288-q9x7-2f5v), 3.0 to before 3.18.0 | 3.18.0 | ClassUtils processing extreme untrusted input |
| jose4j 0.9.5 | [GHSA-3677-xxcr-wjqv / CVE-2024-29371](https://github.com/advisories/GHSA-3677-xxcr-wjqv), before 0.9.6 | 0.9.6 | Decompression of untrusted JWE |
| jdom2 2.0.6 | [GHSA-2363-cqg2-863c / CVE-2021-33813](https://github.com/advisories/GHSA-2363-cqg2-863c), before 2.0.6.1 | 2.0.6.1 | SAXBuilder untrusted XML / entity policy |

Build protobuf-java 3.25.5 and app protobuf-javalite 4.27.5 are patched for [GHSA-735f-pc8j-v9w8 / CVE-2024-7254](https://github.com/protocolbuffers/protobuf/security/advisories/GHSA-735f-pc8j-v9w8), not proof of no other advisory. Version exposure is confirmed from current build graph; exploitability, actual affected call paths and impact on the build/signing trust boundary are NOT established. No ordinary PR or main-push CI, build inputs use trusted committed source and repository's deliberately dispatched workflow. Build processes nevertheless consume external dependency artifacts and must not be assumed safe by scope alone. No forced AGP/global classpath overrides, no broad upgrades without upstream compatibility and input/reachability assessment. Record U-SEC-03 as open risk review, not four newly confirmed APK vulnerabilities, and do not claim a complete dependency advisory clearance. Global advisory API remained unavailable in previous checkpoint; bounded primary-source search is not full scan.

### U4 — exact current production source review

18 additional full Kotlin owner texts read and reviewed; owner matrix updated FULL-U with verified blob identity. Prior report's "partial" counts refer to direct independent semantic review, not missing code. Reviewed:
- BurstNames/CaptureMetadata/DateRepair/IndexRefreshPolicy: strict recognized naming, calendar and timezone provenance, unknown/ambiguous evidence and explicit scope, no fabricated exact capture instant; release-capability constant and actual native policy remain separately scoped to existing accepted provider coordinator.
- ConsentBatch/MediaSafety/MediaStreamDigest: exact bounded digest/token and complete URI/state checks, fail-closed missing/stale identity and generation metadata, cancellable 64KiB stream; no substitution for post-mutation proof.
- FolderRules/OrganizerConfig: path normalization, most-specific exclusion, case-normalized key, collision UTF-8 bounded naming, cursor recovery; strict bounded schema/type/key/depth/path and backup round-trip, no media URIs or queue.
- DatabaseMigrations/RoomRecovery: sequential 1→20 non-destructive schema changes, historical unknown metadata retained, retry/backoff cancellation and unknown distinct from empty. Schema/Room actual migration tests retain separate evidence.
- RepairBurstOutcome/MoveStopPresentation: disjoint terminal receipt partitions, cooperative stop semantics, final group proof downgrades provisional success, no journal replay.
- OrganizerTheme/FolderPicker: fixed semantic palette and neutral photo stage; actual picker approved dedup branch, alias/path distinction, 48dp minimum row, state descriptions, explicit local browser and dialog insets; actual TalkBack not established.
- GalleryPhotoPreview/SortPresentation/ReviewRangeSelection: exact captured/current identity and bounded pager/zoom, stale selection refusal, truthful scope counts/waiting, range rebasing/eligible intersection, scroll vs hold ownership and cancellation. Prior native tests and approved visual results corroborate covered behavior.

No new justified product correction in these full-read owners. RepairConsentCoordinator also re-examined selected source slices, output was truncated and not counted as complete; remaining full review stays open. 82/103 full, 16 partial/referenced, 5 prior-only, 21 not complete. Source-owner status does not mean every dynamic state or standard passes. Current matrix 122 unique rows, 5 PASS/102 PARTIAL/11 NE/4 NA. Keep A1 alone complete; phase 3, A2 first unfinished. Existing audit directives PENDING, signed release unchanged. No additional CI dispatch, no product or test changes, no user intervention.


## 2026-12-29 — checkpoint V / reconcile preceding complete reads

Phase 3/4, 1/5 audit milestones. Checkpoint V: record nine completed owner reads from preceding session, 91/103 complete, 7 targeted/referenced and 5 prior-only. Exact #301 remains 9/9 required CI PASS, 218 JVM /74 regular native, 329 capture inventory. No new product change or runtime claim. T-PF-01 and U-SEC-03 remain open, 122 criterion counts unchanged. Continue 12 remaining owners and material evidence; no user setup/action.

Recorded preceding turn's completed full source review: `data/MediaCatalog.kt`, `data/ComparisonAnalysis.kt`, `data/MediaBatchService.kt`, `data/PreviewDecoders.kt`, `data/RepairEvidenceReader.kt`, `ui/OrganizerMotion.kt`, `ui/AlbumPreviewScreen.kt`, `data/MediaOperations.kt`, `ui/PhotoInfoSheet.kt`. Catalog, comparison and batch lifecycle preserve exact identity, bounded work, access and provider verification; decode/evidence readers separate read-only media from authority; MediaOperations independently checked full 522 lines, durable before-update journal, exact re-read/hash/name collision, matched success and conservative recovery; AlbumPreview and PhotoInfoSheet preserve exact route identity, local-only correction and explicit read-only external chooser grant, release player on inactive lifecycle; OrganizerMotion passive touch/state-layer, accessible foundation click, bounded native splash handoff and reduced motion. DuplicateKeepPlanDialog preceding excerpt ends before full file, not promoted. This checkpoint records review already performed, not a new independent test. No new code/CI/release. Remaining material uncertainty persists.


## 2026-12-29 — checkpoint W / remaining media and transaction owners

Phase 3/4, 1/5 audit milestones. Checkpoint W: seven more full owner reviews recorded (three previous, four current), 98/103 full, 3 targeted/referenced, 2 prior-only. RepairConsentCoordinator, RepairAndroidPort, AppDatabase, SimilarityScanner, DuplicateKeepPlanDialog, DateRepairScreen and GalleryCompareScreen reconciled with exact current source. No new justified product correction. #301 remains exact tested candidate, 9/9 required CI PASS. T-PF-01 and U-SEC-03 remain open; 122 criteria unchanged. Next remaining MainActivity, OrganizerViewModel, PhotoWidgets, Screens and SimilaritySheet; then criterion/compatibility/accessibility and bounded performance evidence. No new code/test/CI/release or user action.

- RepairConsentCoordinator: immutable exact reviews and batch membership, recheck timezone, conflict, peers and provider inventory before requesting and consuming one selected-only grant, pending object identity rejects stale result, exact reservation through terminal proof, no write fallback or replay; cancellation retires only its request. Burst result labels correspond to distinct receipts; current native evidence remains as T.
- RepairAndroidPort: original, exact prepared and durable intent row before each possible external action; one attempt per stage, same reviewed URI, original metadata and protected-peer proof, exact returned snapshot and repeated settled observation before terminal transition. Recovery only read-only re-observation of singleton PREPARED/RETURNED journal with permission/incarnation/freshness checks. Unknown or possible outstanding scanner stays unresolved, no rollback/retry. Legacy mtime/scan adapters retain explicit injected writer and bounded callback fence.
- AppDatabase (complete 1107 lines): transaction-level pair reorder, exact rule and additive config updates; atomic queue/decision/cursor and group replacement/undo, predecessor and physical receipt boundary, protected repair rows/anchors, unknown history distinct from not attempted, one unresolved journal and exact compare-and-set transitions. Physical completion and receipt commit together. 500-variable bounded removals; full decision snapshot on relevant invalidation. Room schema20 and explicit migrations 1→20, no destructive fallback. Existing native/Room evidence remains applicable; source review not proof of all concurrency timings or large queue performance. Schema export is disabled, so QA-05 reproducible migration artifact gap remains distinct from actual existing migration tests.
- SimilarityScanner: generation-keyed bounded decode/cache, fresh exact hash only for possible same-size original matches; exact atoms indivisible, missing member withholds whole atom; pairwise verification for visual grouping, capped raster LRU, bounded semantic comparison and explicitly approximate large search, cancelled/partial stages truthful, released bitmaps/embedder and final whole-group freshness. No mutation authority. Actual quality on representative broad library and resource profiling still open.
- DuplicateKeepPlanDialog: original frozen decision snapshots, eligible current preview, per-copy or ranked folder plan, no empty keep plan, exact selection/receipt and explicit local Save; separate Review and Android Trash confirmation. No new issue established.
- GalleryCompareScreen: explicit start/rescan, exact access/scope/revision keys, passive catalog invalidates rather than starts, foreground and repair fences, distinct partial/failed/not run/empty and truthful stage progress. Burst selection limited to scanned eligible frames; review of full accessible group does not grant writes. DateRepairScreen: scope and unscanned-addition labels, exact current selected corrections, no approval if access/scope/zone changed, explicit bounded selection reduction, preparation cancellation, safe-stop and outcome labels, preserved draft without authorization, independent metadata evidence and read-only preview. Text labels accompany color; actual assistive-service coverage remains open. Custom green proposal colors require contrast assessment beyond opaque theme-pair tests.

Five remaining complete owner reviews: MainActivity.kt, ui/OrganizerViewModel.kt, ui/PhotoWidgets.kt, ui/Screens.kt, ui/SimilaritySheet.kt. Do not equate complete file text review with exhaustive independent acceptance. No new build/test/CI dispatch or release. No user action.


## 2026-12-29 — checkpoint X / complete independent Kotlin owner review

Phase 3/4, 1/5 audit milestones. Checkpoint X: all 103/103 current Kotlin owner files have complete independent source reviews recorded, including all 2997 lines of Screens, 1679 of MainActivity, 1725 of OrganizerViewModel, 1313 of PhotoWidgets and 684 of SimilaritySheet. No additional substantiated product correction. #301 exact candidate remains 9/9 required CI PASS; T-PF-01 and U-SEC-03 remain open. Source coverage complete, not equivalence to 122 criterion acceptance; criterion and resources/compatibility/accessibility/security evidence reconciliation and bounded performance comparison next. No product/test/CI/release change or user action.

- SimilaritySheet (684 lines): retained generation-bound scan/cancellation, distinct incomplete, failed, empty and not-run states, stale-result and unavailable-scope handling, frozen group/no silent widening, exact result masks, current-row checks, photo-only A/B and video-safe duplicate decisions, lazy bounded presentation. Existing native evidence remains as T.
- MainActivity (1679 lines): bounded native splash handoff and cleanup; lifecycle permission revisions and separate photo/video/original/action grants; exact restored consent arrays and fingerprints, no automatic approval replay; debounced provider observation, Room unknown versus empty readiness; frozen route/group, explicit capped Review confirmation, exact row revalidation, explicit recovery, preview and live status. V237-01 remains a known transient system-bar observation, not an authorized redesign.
- OrganizerViewModel (1725 lines): generation/permission/batch/provider snapshot validity and cancellation; per-media-kind failures; atomic local decision/cursor/undo with shared locks, exact original duplicate proof and outside survivor; additive config failure states; actual consent selection/fingerprints, launch only from approved callback; Activity/route/timezone/scope fences and selected repair receipt, NonCancellable restricted to cleanup/history; no replay. Existing runtime proof remains separate from static review.
- PhotoWidgets (1313 lines): revision-keyed IO decoding and cancellation, bounded fallback semaphore, adjacent preload max three, no stale decoded frame, accepted outgoing owner and single gesture/motion arbitration, measured viewport, A/B normalized pan/zoom and keyboard/timed assistive alternatives; accessible swipe/zoom/info. Resource and service-level profiling remain distinct evidence obligations.
- Screens (2997 lines): Home adaptive layout, distinct destination actions and accessible reorder; Pair validation, draft, explicit config-only removal; Settings special-access disclosure, exclusions and backup/history; Sort scope/cursor/load gates, frozen group and local optimistic rollback, verified Undo and no provider mutation on swipe, explicit filters and revisit, current-only preview/info; Review running receipt-only display, distinct availability/unknown/locked/archived states, exact selection and destination group, stale-row rechecks, explicit local correction/undo/remove/archive versus physical execution, counts based on verified receipt, accessible selection and bounded error dialogs. Review checks again in MainActivity/ViewModel/DAO/provider before physical execution. No new justified correction; no new tests claimed.

All 103 file inventory rows now FULL with unchanged exact candidate blob IDs. Scope of this closure is source reading and assessment only. Remaining criteria require independent evidence reconciliation, especially performance signal and build-advisory exposure, accessibility/compatibility/resource gaps, and release gates. No production modification; no user action.
