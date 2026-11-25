# Phase 3 independent engineering audit

AUDIT_STATUS: IN_PROGRESS

Baseline source: `805703ac382bd2a1f06acda2c9b27342532105c5` (not a sign-off SHA).
Evidence: [CI #45560930127](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/45560930127), job 139024197379: compilation/lint, 52 JVM and 42 Android tests, no failures/errors/skips; standalone restart, selected photo access and live consent revocation passed. The baseline's exact removed-empty, partial result/retry, native move/trash cancel, permission denied/limited, retarget dialog and retained trash selection images were directly inspected. Previous Phase 2 evidence is indexed in STATUS.md. No final APK, audit PASS, or claim of whole-app coverage.

## Initial independent source inspection

Reviewed manifest, build configuration, ConsentBatch, FolderRules, MediaSafety, MediaCatalog, Entities, DatabaseMigrations, AppDatabase, MediaOperations, and relevant MainActivity, OrganizerViewModel and Screens paths at the baseline. Findings are static unless a runtime run is explicitly cited.

| ID | Severity / state | Finding and causal reproduction | Resolution / evidence needed |
| --- | --- | --- | --- |
| A-01 | Medium — resolved for Android 35 | SortDeckScreen.choose, OrganizerViewModel.decide and changeDestinations use FolderRules.isWithin to reject a destination that is an ancestor of the current physical folder. With per-destination source visibility enabled, a nested photo is intentionally visible; moving from Pictures/A/Nested/ to Pictures/A/ is not a no-op, yet the swipe or retarget is rejected. Global exclusion semantics are distinct. | Use sameDirectory in those three guards, keep descendant exclusion intact. New synthetic instrumentation queues to parent, rejects actual current folder, retargets away/back, verifies no source change before execution and same-volume move/hash afterward. Exact source `af07c95` [CI #45580852901](https://github.com/MariosGiannakaras/SwipePhotoCleaner/actions/runs/45580852901) passed compile/lint, 52 JVM/43 Android tests, zero failures/errors/skips. |
| A-02 | High — fix staged, runtime pending | MainActivity creates native trash request for durable queued URIs without checking current original path/name/size/modified timestamp. MediaOperations checks move metadata before write, but for trash the OS has already performed the operation when RESULT_OK arrives; post-consent queue validation and IS_TRASHED checks cannot prevent a stale-source trash. Example: queue photo -> external rename or modification -> Review -> system trash consent. Native dialog is a safety layer but not equivalent to app-side stale-source rejection. | Implemented fresh whole-batch metadata check under queue/operation locks before creating the native request; stale, unavailable or incomplete metadata rejects the entire batch with actionable feedback. Legacy incomplete rows must be removed/requeued. Added pure metadata tests, real provider rename/missing-source and explicit subset cancellation test, routed foreign-owner cancellation through preflight. Compilation/runtime pending. Native dialog retains a non-atomic external mutation window; partial-access/restart and UI integration still require audit. |
| A-03 | Candidate — investigate | moveOne checks before metadata and hash then queries destination names/EXIF, journals and updates; external provider change between checks/update could cause a stale or renamed source to be moved. Post-update path/name/size/hash checks detect some problems only after modification. | Analyze conditional provider updates and platform limitations; assess feasible guard/recheck, concurrent collision and process interruption tests before assigning disposition. |
| A-04 | Candidate — investigate | MediaCatalog spans external volumes; SortKey/SortProgress identify items by capture timestamp plus numeric ID, not volume/URI. Distinct volume rows could collide if IDs are volume-local. | Verify platform uniqueness assumptions and multi-volume behavior; test cursor stability if duplicate IDs are possible. |
| A-05 | Candidate — investigate | Full gallery and complete pending lists are loaded/filtered repeatedly. | Measure large synthetic catalog, cancellation, thumbnail memory and responsiveness; determine severity with evidence. |

## Causal matrix (initial, not complete)

| Chain | Evidence now | Remaining audit verification |
| --- | --- | --- |
| Swipe -> durable pending+cursor -> relaunch -> subset move -> remaining pending | Baseline CI 42 Android tests and standalone restart marker; source Room transaction and move journal reviewed | Cross-mode adversarial second pass, modified media and retry; inspect relevant test code/log assertions |
| Two pairs -> Keep mark -> separate folder/trash decisions -> duplicate attempt | Prior M06 evidence and transaction source; URI unique pending primary key | Review pair edits, Undo/reassignment, restart and combined permission loss |
| Queue -> consent cancel -> selection retained | Baseline native cancel PNGs, selected Trash return PNG and green CI | Audit A-02 preflight, approval/cancel with stale and partial-access rows |
| Consent -> move -> journal -> interruption -> reconciliation | Source hashes, journal and reconciliation reviewed; existing pre/post boundary runtime evidence in STATUS | A-03 timing, destination collision/metadata verification, exact syscall interruption limitation |
| Source visibility -> nested folder assignment -> retarget -> move | Exact af07c95 emulator suite PASS (43 Android) | Retain regression on current source |
| Access full -> selected -> denied/revoked -> return | Baseline standalone selected-photo and live-dialog revoke markers; denied/limited screenshots | Review lifecycle, thumbnails, grant restoration and queue safety across route changes |
| Review empty/partial/long names -> preview/return -> retry | Visual baseline and earlier Phase 2 evidence | Independent all-six-screen/UX/accessibility review remains open |
| Migration/update -> retained queue/progress -> safe retry | Source migration 1->2 adds nullable size; no destructive fallback seen | Review migration tests, install/upgrade after audit; signing not yet authorized |

## Remaining audit scope

- Read all remaining production UI and relevant test implementations; exercise Home, Sort, Review, editor, Settings, Preview and navigation/accessibility transitions; inspect motion/contrast and compact/large text states.
- Inspect Room locks/transactions/lifecycle, permission/MediaStore ownership, idempotency, external changes, metadata and collision behavior, privacy, resource use, large galleries, Android minimum/current API and Samsung limitations.
- Manifest currently requests image/read-selected permissions only, no INTERNET or all-files permission, allowBackup=false; launcher activity exported. This is source inspection, not a complete privacy or merged-manifest audit.
- SDK min 30, target/compile 35. Actual API35 runtime only; API36+ native 2000-URI limit/behavior, Samsung One UI/Gallery/Motion Photo, diverse photo contrast, exact mid-provider kill, and performance remain unverified. Resolve essential gaps or conservatively block release.
- No M09/M10 completion; findings remain open, no audited SHA or audit PASS. Final APK prohibited.
