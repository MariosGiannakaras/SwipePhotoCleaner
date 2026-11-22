# Disposable Android M06 third-party media owner

This is a **CI-only test fixture**, not an application feature or deliverable.
The emulator installs this package under a UID different from SwipePhotoCleaner
to publish synthetic 24x24 JPEG images through Android MediaStore. Instrumented
tests then verify Android's *real* non-owner write/trash consent.

Only the `ci-emulator` workflow builds/installs the fixture debug APK; it is
never uploaded, distributed, signed for release, or installed on user devices.
The exported provider accepts only `create` and owner-checked `cleanup`
operations. No personal media are read or modified. Cleanup is test-owned.
