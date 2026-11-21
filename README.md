# SwipePhotoCleaner

Android photo organizer using Kotlin, Jetpack Compose, Room and MediaStore. See [PLAN.md](PLAN.md) for approved product behavior and [STATUS.md](STATUS.md) for current implementation state.

## Development

- Android project module: \`app\`.
- Package/application ID: \`com.marios.swipephotocleaner\`.
- Minimum OS: Android 11 (API 30); compile/target SDK 35.
- JDK 17, Gradle 8.11.1, Android SDK 35 and an Android-capable development environment are required.
- Open the project in Android Studio, or run \`gradle :app:assembleDebug :app:testDebugUnitTest\` with Gradle 8.11.1 installed.
- Do not use personal photos for tests; use synthetic disposable media. No destructive media operation is allowed without explicit user/system confirmation.
- Workflows, when present, must be manual-only per AGENTS.md.
