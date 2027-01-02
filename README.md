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
- **Review and batch actions** — group by destination or Trash, preview queued media, select items, change their destination or remove them from the queue.
- **Media preview** — browse pending items as an album; pinch or double-tap to zoom photos, and play videos on demand.
- **Folder exclusions** — exclude folders and their descendants from the sorting gallery while keeping them selectable as destinations.
- **Unified Compare** — separate scoped scans for exact photo/video duplicates, visual duplicates, similar shots and burst shots, or Run all with shared prerequisites. Distinguishes unscanned, incomplete and completed results, with cancellable stage progress and compact local decision Actions. Exact duplicates support file/folder views and folder priority; visual similarity and A/B image comparison are photo-only. Compare photos with synchronized zoom, hold-to-view B and reference cycling. No automatic deletion.
- **Storage overview** — primary device capacity and accessible photo/video counts and sizes, including limited-access indications and an estimated screenshot subset within Photos.
- **Refined sorting and recovery** — persistent source/time/media-type (Photos, Videos, All) filters, photo information with an inspected-photo-only Trash queue shortcut in Sort, zoom, group review, range selection, batch progress/results and conservative interruption recovery.
- **Date Repair** — a correction-only list with expandable date evidence, selected review and verified indexed-date corrections for eligible JPEG photos without changing original bytes. Shared metadata distinguishes indexed and import dates.
- **Burst Ungroup** — rename explicitly selected eligible burst frames while preserving original bytes, dates and unaffected peers; verify separate cards in the app.
- **Analysis, history and navigation** — retained scoped analysis with cancellation, read-only durable Move/Trash/Date Repair/Burst operation history, safe Stop after current item for supported operations, Go to start and Browse album in the active sorting scope. Ordinary Swipe does not own similarity search.
- **Appearance and folder pairs** — System, Light or Dark theme; folder aliases and pair removal without discarding already queued destinations.

### How to use

| Gesture / action | Result |
| --- | --- |
| Swipe left | Queue for the left destination (Trash in Keep / Trash). |
| Swipe right | Queue for the right destination (Keep in Keep / Trash). |
| Swipe up / down | Browse next / previous media; no classification. |
| Undo | Reverse an eligible local sorting decision. |
| Review → Move / Move to trash | Apply selected decisions after confirmation and any required Android consent. |

## Current release

[v0.1.26 (versionCode 27)](https://github.com/MariosGiannakaras/SwipePhotoCleaner/releases/tag/v0.1.26) is the published signed release. Integrated validation (218 JVM, 74 regular Android tests), 329 visual captures, independent audit, actual selected Date Repair/Burst acceptance and signed in-place upgrade from v0.1.25 passed. The organizer retains schema 20, including repair history and recovery authority. See STATUS.md and AUDIT.md for evidence and limitations.

## Download and install

The latest published signed release is available in [GitHub Releases](https://github.com/MariosGiannakaras/SwipePhotoCleaner/releases/latest). Download the release APK and, if desired, verify it against the accompanying `SHA256SUMS.txt`. Open the APK on an Android 11 or newer device and allow installation from that source if Android prompts. Grant relevant photo or video access to the app; limited access means only accessible media can be sorted.

For updates, install the newer signed APK over the existing app. Do not uninstall first if you want to preserve the app's local state. The repository and its published release assets are public.

## Media safety and privacy

- Media decisions are stored locally using Room. A swipe does not physically move or trash a file.
- Selected media are moved through Android MediaStore, with user/system confirmation as required; no copy-and-delete fallback is used.
- Trash uses Android's system-managed trash and retention, not permanent deletion.
- Name collisions preserve existing files; interrupted or failed operations remain subject to reconciliation.
- The app works offline with locally indexed, accessible photos and videos and does not request Internet permission. Optional Android All files access (`MANAGE_EXTERNAL_STORAGE`) can be explicitly granted in Settings for supported foreign app-owned shared-media moves. It does not replace scoped photo/video access, authorize unrelated file enumeration, bypass selected-only access restrictions, or remove Review, Android consent and media-identity verification. Without the optional grant, ordinary scoped access remains available. Provider support for every move is not guaranteed.
- App settings, decisions and operation records are stored on the device. Automatic app-data cloud backup and device transfer are disabled by the Android backup configuration. Clearing app storage or uninstalling can remove local queues, settings and recovery records; finish or reconcile pending operations first. This does not undo media changes already applied through Android.
- Configuration export is optional and user-initiated. It writes folder paths, setup names, aliases, exclusions and appearance to the selected document location, not photo/video files, pending decisions or operation history. A chosen document provider may store or synchronize the exported file under its own policies. When you explicitly open media in another app, Android grants that viewer read access to the selected item; that app's handling of the media is outside SwipePhotoCleaner's control.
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
