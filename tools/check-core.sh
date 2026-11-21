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
