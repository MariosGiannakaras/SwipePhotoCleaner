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

## Signed release update (candidate 0.1.2 / versionCode 3)

Only after the current audited-source gate is green, run the manual **Build APK** workflow on `main`. Never replace this with a debug key. The package ID stays `com.marios.swipephotocleaner`.

One-time signing setup (already completed for distributed v0.1.1) on the repository owner's Windows computer (JDK/keytool and GitHub CLI required): sign in with `gh auth login`, then run the committed `tools/setup-release-signing.ps1`. It creates or reuses the password-protected PKCS12 key in `$HOME/SwipePhotoCleaner-signing/release.p12`, provisions three private Actions secrets without printing them, and refuses to overwrite an existing signing configuration. Preserve a private backup of the keystore and password; **do not send either in chat or commit them**. The three secret names are `SPC_RELEASE_KEYSTORE_B64`, `SPC_RELEASE_KEYSTORE_PASSWORD`, `SPC_RELEASE_CERT_SHA256`. No passwords or private key bytes are committed. If setup is partial, inspect before any retry; never regenerate a signing identity just because a build failed.

The candidate workflow verifies the pinned signing certificate, non-debuggable application ID/version, SHA-256, actual Android 17 install and launch, and an upgrade from the **actual distributed v0.1.1 APK** downloaded from its immutable private release and checked against its verified SHA-256. The prior APK is never re-signed or rebuilt; the upgrade must preserve a real Room pair, queued synthetic photo and provider path/name/size/modified/hash. Only the verified v0.1.2 APK and checksum may be published after all audit gates pass; the test APK remains ephemeral. v0.1.1 remains unchanged. For every later update, test from the actual prior distributed APK and increment versionCode.
