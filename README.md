# SwipePhotoCleaner

Android photo organizer using Kotlin, Jetpack Compose, Room and MediaStore. See [PLAN.md](PLAN.md) for approved product behavior and [STATUS.md](STATUS.md) for current implementation state.

## Development

- Android project module: `app`.
- Package/application ID: `com.marios.swipephotocleaner`.
- Minimum OS: Android 11 (API 30); compile/target SDK 35.
- JDK 17, Gradle 8.11.1, Android SDK 35 and an Android-capable development environment are required.
- Open the project in Android Studio, or run `gradle :app:assembleDebug :app:testDebugUnitTest` with Gradle 8.11.1 installed.
- Do not use personal photos for tests; use synthetic disposable media. No destructive media operation is allowed without explicit user/system confirmation.
- Routine `main` pushes do not run CI. Selective source/emulator validation and manual release dispatch follow AGENTS.md.

## First signed release (0.1.1 / versionCode 2)

Only after the current audited-source gate is green, run the manual **Build APK** workflow on `main`. Never replace this with a debug key. The package ID stays `com.marios.swipephotocleaner`.

One-time signing setup on the repository owner's Windows computer (JDK/keytool and GitHub CLI required): sign in with `gh auth login`, then run the committed `tools/setup-release-signing.ps1`. It creates or reuses the password-protected PKCS12 key in `$HOME/SwipePhotoCleaner-signing/release.p12`, provisions three private Actions secrets without printing them, and refuses to overwrite an existing signing configuration. Preserve a private backup of the keystore and password; **do not send either in chat or commit them**. The three secret names are `SPC_RELEASE_KEYSTORE_B64`, `SPC_RELEASE_KEYSTORE_PASSWORD`, `SPC_RELEASE_CERT_SHA256`. No passwords or private key bytes are committed. If setup is partial, inspect before any retry; never regenerate a signing identity just because a build failed.

The workflow verifies the pinned signing certificate, non-debuggable application ID/version, SHA-256, actual Android 17 install and launch, and a synthetic signed version-1 to version-2 upgrade preserving a real Room pair and queued synthetic photo. Version 1 was not distributed. Only the verified version-2 APK and checksum are published to the private GitHub release `v0.1.1`; the test APK and synthetic baseline remain ephemeral. For any later update, test upgrade from the actual prior distributed APK and increment versionCode; do not reuse the synthetic-first-release baseline or overwrite the existing release tag.
