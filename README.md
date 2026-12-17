<div align="center">

<img src="docs/assets/app-icon.svg" width="124" alt="SwipePhotoCleaner logo" />

# SwipePhotoCleaner

**Sort your photos with a swipe. Review before you move.**

A local Android photo and video organizer for decluttering your gallery and sorting media into your own folders.

**Android 11+** · **Kotlin** · **Jetpack Compose** · **Room** · **MediaStore**

[Download latest release](https://github.com/MariosGiannakaras/SwipePhotoCleaner/releases/latest) · [All releases](https://github.com/MariosGiannakaras/SwipePhotoCleaner/releases) · [Development status](STATUS.md)

</div>

## Overview

SwipePhotoCleaner separates deciding what to do with media from actually changing the file. Choose two destination folders or use Keep / Trash, swipe through your accessible gallery, and review the pending decisions before applying them. Decisions persist across sessions so you can continue later.

## Features in the released app

- **Folder sorting** — choose two destinations and assign photos and videos by swiping left or right.
- **Keep / Trash** — swipe right to keep media or left to queue it for Android's system trash.
- **Browse without sorting** — swipe up or down to view adjacent media without making a decision.
- **Undo and resume** — reverse the last eligible decision and resume your saved sorting position.
- **Review and batch actions** — preview queued media, select items, change their destination or remove them from the queue.
- **Media preview** — browse pending items as an album; pinch or double-tap to zoom photos, and play videos on demand.
- **Folder exclusions** — exclude folders and their descendants from the sorting gallery while keeping them selectable as destinations.
- **Similarity search and comparison** — find exact files, visual duplicates and similar shots locally; compare photos with synchronized zoom and hold-to-view B, cycle references in larger groups, or open the independent read-only Compare A/B from Home. No automatic deletion; comparison and similarity are photo-only.
- **Storage overview** — primary device capacity and accessible photo/video counts and sizes, including limited-access indications.
- **Refined sorting and recovery** — persistent source/time/media-type (Photos, Videos, All) filters, photo information, zoom, group review, range selection, batch progress/results and conservative interruption recovery.
- **Date Repair** — inspect date evidence, preview selected corrections, and apply verified indexed-date corrections for eligible JPEG photos without changing original bytes.
- **Burst Ungroup** — rename explicitly selected eligible burst frames while preserving original bytes, dates and unaffected peers; verify separate cards in the app.
- **Independent analysis and navigation** — retained scan tasks with individual cancellation, safe Stop after current item for supported operations, Go to start and Browse album in the active sorting scope.
- **Appearance and folder pairs** — System, Light or Dark theme; folder aliases and pair removal without discarding already queued destinations.

### How to use

| Gesture / action | Result |
| --- | --- |
| Swipe left | Queue for the left destination (Trash in Keep / Trash). |
| Swipe right | Queue for the right destination (Keep in Keep / Trash). |
| Swipe up / down | Browse next / previous media; no classification. |
| Undo | Reverse an eligible local sorting decision. |
| Review → Move / Move to trash | Apply selected decisions after confirmation and any required Android consent. |

## Next development candidate (unreleased)

The v0.1.24/code25 source includes the unified Compare hub (Exact duplicates, Visual duplicates, Similar shots and Burst shots) with one shared scoped scan; ordinary Swipe no longer owns Find similar. Date Repair uses one correction-only list with expandable evidence and selected review, while shared metadata distinguishes indexed and import dates. Home photo totals include screenshots, Review supports direct destination/Trash grouping, and Settings combines move/trash and repair operation history. The additive organizer schema 19 → 20 migration preserves the existing recovery authority and does not invent historical batch receipts.

These are candidate source changes, not a published APK or a claim of completed Android, accuracy, visual or upgrade validation. The released behavior above still describes signed v0.1.23 until the current candidate passes all gates.

## Download and install

The latest published signed release is available in [GitHub Releases](https://github.com/MariosGiannakaras/SwipePhotoCleaner/releases/latest). Download the release APK and, if desired, verify it against the accompanying `SHA256SUMS.txt`. Open the APK on an Android 11 or newer device and allow installation from that source if Android prompts. Grant relevant photo or video access to the app; limited access means only accessible media can be sorted.

For updates, install the newer signed APK over the existing app. Do not uninstall first if you want to preserve the app's local state. The repository and its published release assets are public.

## Media safety and privacy

- Media decisions are stored locally using Room. A swipe does not physically move or trash a file.
- Selected media are moved through Android MediaStore, with user/system confirmation as required; no copy-and-delete fallback is used.
- Trash uses Android's system-managed trash and retention, not permanent deletion.
- Name collisions preserve existing files; interrupted or failed operations remain subject to reconciliation.
- The app works with locally indexed, accessible photos and videos. It does not request Internet permission or broad all-files access.
- Physical Date Repair and Burst Ungroup in the current released implementation require Android 16+ with the provider's actual normal contributor-metadata permission, eligible primary-volume JPEG rows, original-file access, exact review, Android write consent and durable verification. The metadata permission grants no media read/write access. Unsupported or uncertain rows remain non-mutating; manual date proposals are simulated.

## Development

| Component | Requirement |
| --- | --- |
| Minimum Android version | Android 11 (API 30) |
| Compile / target SDK | Android 17 (compile API 37.2 / target API 37) |
| Java | JDK 17 |
| Gradle | 9.6.0 |
| Android Gradle plugin | 9.5.0 (built-in Kotlin) |
| SDK build tools | 37.0.0 |
| App module | `app` |
| Application ID | `com.marios.swipephotocleaner` |

Open the repository in Android Studio with the required SDK and Gradle installed. For source validation:

```sh
gradle :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug
```

Use only synthetic disposable media for tests. Follow [AGENTS.md](AGENTS.md) for selective CI and release gates; routine pushes do not run CI. APK packaging and distribution are subject to the approved release workflow.

### Project documentation

| File | Purpose |
| --- | --- |
| [PLAN.md](PLAN.md) | Approved features, interactions and acceptance criteria |
| [STATUS.md](STATUS.md) | Current milestone progress, verification and handoff |
| [AUDIT.md](AUDIT.md) | Audit evidence and release gate |
| [AGENTS.md](AGENTS.md) | Engineering, validation and delivery instructions |

The [latest published signed release](https://github.com/MariosGiannakaras/SwipePhotoCleaner/releases/latest) is the authoritative download and version. See [STATUS.md](STATUS.md) and [AUDIT.md](AUDIT.md) for exact release-specific integrated Android emulator, visual, independent whole-app, actual Date Repair and selected-only Burst Ungroup app/provider acceptance, signed upgrade evidence and supported-scope limitations.

## Signed releases (maintainer)

Only after the current audited-source gate is green, deliberately fast-forward `ci-release` to the exact audited `main` (manual **Build APK** dispatch on `main` remains a fallback). Never replace the existing signing key with a debug key.

One-time signing setup (already completed for distributed v0.1.1) on the repository owner's Windows computer (JDK/keytool and GitHub CLI required): sign in with `gh auth login`, then run the committed `tools/setup-release-signing.ps1`. It creates or reuses the password-protected PKCS12 key in `$HOME/SwipePhotoCleaner-signing/release.p12`, provisions three private Actions secrets without printing them, and refuses to overwrite an existing signing configuration. Preserve a private backup of the keystore and password; **do not send either in chat or commit them**. The three secret names are `SPC_RELEASE_KEYSTORE_B64`, `SPC_RELEASE_KEYSTORE_PASSWORD`, `SPC_RELEASE_CERT_SHA256`. No passwords or private key bytes are committed. If setup is partial, inspect before any retry; never regenerate a signing identity just because a build failed.

The release workflow verifies the pinned signing certificate, non-debuggable application ID/version, SHA-256, Android install and launch, and an upgrade from the actual prior distributed APK downloaded from its published release and checked against its verified SHA-256. Never re-sign or rebuild that baseline. Verify persisted Room state and synthetic media integrity. Increment `versionCode` for each update and keep the application ID unchanged. Publish only the verified signed release APK and checksum; test APKs remain ephemeral.
