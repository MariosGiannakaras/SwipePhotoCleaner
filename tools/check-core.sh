#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
build_dir="$(mktemp -d)"
trap 'rm -rf "$build_dir"' EXIT

kotlinc \
  "$root/app/src/main/java/com/marios/swipephotocleaner/core/FolderRules.kt" \
  "$root/tools/CoreSmoke.kt" \
  -include-runtime -d "$build_dir/core-smoke.jar"

java -jar "$build_dir/core-smoke.jar"

kotlinc \
  "$root/app/src/main/java/com/marios/swipephotocleaner/core/ConsentBatch.kt" \
  "$root/tools/ConsentBatchSmoke.kt" \
  -include-runtime -d "$build_dir/consent-smoke.jar"

java -jar "$build_dir/consent-smoke.jar"

kotlinc \
  "$root/app/src/main/java/com/marios/swipephotocleaner/core/MediaSafety.kt" \
  "$root/tools/MediaSafetySmoke.kt" \
  -include-runtime -d "$build_dir/media-safety-smoke.jar"

java -jar "$build_dir/media-safety-smoke.jar"

kotlinc \
  "$root/app/src/main/java/com/marios/swipephotocleaner/core/SwipeGesturePolicy.kt" \
  "$root/tools/SwipeGestureSmoke.kt" \
  -include-runtime -d "$build_dir/swipe-gestures-smoke.jar"

java -jar "$build_dir/swipe-gestures-smoke.jar"
