<div align="center">

<img src="docs/assets/app-icon.svg" width="124" alt="SwipePhotoCleaner logo" />

# SwipePhotoCleaner

**Sort your photos with a swipe. Review before you move.**

A local Android photo organizer for decluttering your gallery and sorting images into your own folders.

**Android 11+** · **Kotlin** · **Jetpack Compose** · **Room** · **MediaStore**

[Download latest release](https://github.com/MariosGiannakaras/SwipePhotoCleaner/releases/latest) · [All releases](https://github.com/MariosGiannakaras/SwipePhotoCleaner/releases) · [Development status](STATUS.md)

</div>

## Overview

SwipePhotoCleaner separates deciding what to do with a photo from actually changing the file. Choose two destination folders or use Keep / Trash, swipe through your accessible gallery, and review the pending decisions before applying them. Decisions persist across sessions so you can continue later.

## Features in the released app

- **Folder sorting** — choose two destinations and assign images by swiping left or right.
- **Keep / Trash** — swipe right to keep a photo or left to queue it for Android's system trash.
- **Browse without sorting** — swipe up or down to view adjacent photos without making a decision.
- **Undo and resume** — reverse the last eligible decision and resume your saved sorting position.
- **Review and batch actions** — preview queued images, select items, change their destination or remove them from the queue.
- **Photo preview** — browse pending images as an album, with pinch and double-tap zoom.
- **Folder exclusions** — exclude folders and their descendants from the sorting gallery while keeping them selectable as destinations.
- **Similarity search and comparison** — find exact files, visual duplicates and similar shots in the current eligible gallery, locally; compare the current photo with another using A/B and cycle references in larger groups. No automatic deletion.
- **Storage overview** — primary device capacity and accessible photo/video counts and sizes, including limited-access indications. Video sorting is not supported.
- **Refined sorting and recovery** — persistent source/time filters, photo information, zoom, group review, range selection, batch progress/results and conservative interruption recovery.

### How to use

| Gesture / action | Result |
| --- | --- |
| Swipe left | Queue for the left destination (Trash in Keep / Trash). |
| Swipe right | Queue for the right destination (Keep in Keep / Trash). |
| Swipe up / down | Browse next / previous photo; no classification. |
| Undo | Reverse an eligible local sorting decision. |
| Review → Move / Move to trash | Apply selected decisions after confirmation and any required Android consent. |

## Download and install

The latest published signed release is available in [GitHub Releases](https://github.com/MariosGiannakaras/SwipePhotoCleaner/releases/latest). Download the release APK and, if desired, verify it against the accompanying `SHA256SUMS.txt`. Open the APK on an Android 11 or newer device and allow installation from that source if Android prompts. Grant photo access to the app; limited access means only accessible images can be sorted.

For updates, install the newer signed APK over the existing app. Do not uninstall first if you want to preserve the app's local state. The repository and its published release assets are public.

## Photo safety and privacy

- Photo decisions are stored locally using Room. A swipe does not physically move or trash a file.
- Selected images are moved through Android MediaStore, with user/system confirmation as required; no copy-and-delete fallback is used.
- Trash uses Android's system-managed trash and retention, not permanent deletion.
- Name collisions preserve existing files; interrupted or failed operations remain subject to reconciliation.
- The app works with locally indexed, accessible images. It does not request Internet permission or broad all-files access. Video sorting is not part of the released scope.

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

The current verified signed release is [v0.1.3](https://github.com/MariosGiannakaras/SwipePhotoCleaner/releases/tag/v0.1.3) (versionCode 4). It passed the integrated Android 17 emulator tests, visual review, independent audit and actual in-place signed v0.1.2 upgrade. See STATUS.md for evidence and remaining device-specific limitations.

## Signed releases (maintainer)

Only after the current audited-source gate is green, manually run **Build APK** on `main`. Never replace the existing signing key with a debug key.

One-time signing setup (already completed for distributed v0.1.1) on the repository owner's Windows computer (JDK/keytool and GitHub CLI required): sign in with `gh auth login`, then run the committed `tools/setup-release-signing.ps1`. It creates or reuses the password-protected PKCS12 key in `$HOME/SwipePhotoCleaner-signing/release.p12`, provisions three private Actions secrets without printing them, and refuses to overwrite an existing signing configuration. Preserve a private backup of the keystore and password; **do not send either in chat or commit them**. The three secret names are `SPC_RELEASE_KEYSTORE_B64`, `SPC_RELEASE_KEYSTORE_PASSWORD`, `SPC_RELEASE_CERT_SHA256`. No passwords or private key bytes are committed. If setup is partial, inspect before any retry; never regenerate a signing identity just because a build failed.

The release workflow verifies the pinned signing certificate, non-debuggable application ID/version, SHA-256, Android install and launch, and an upgrade from the actual prior distributed APK downloaded from its published release and checked against its verified SHA-256. Never re-sign or rebuild that baseline. Verify persisted Room state and synthetic media integrity. Increment `versionCode` for each update and keep the application ID unchanged. Publish only the verified signed release APK and checksum; test APKs remain ephemeral.
