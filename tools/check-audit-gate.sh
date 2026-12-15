#!/usr/bin/env bash
# Guard against packaging an APK without a completed audit on the same source.
set -euo pipefail

fail() { printf 'AUDIT GATE BLOCKED: %s\n' "$*" >&2; exit 1; }
report="AUDIT.md"
[[ -f "$report" ]] || fail "AUDIT.md is missing. Complete Phase 3 deep audit first."

require_exact() {
  local key="${1%%:*}"
  local -a directives
  mapfile -t directives < <(grep -E "^${key}:" "$report" || true)
  [[ "${#directives[@]}" == 1 && "${directives[0]}" == "$1" ]] ||
    fail "Missing, conflicting or duplicate required audit evidence: $key"
}
require_exact "AUDIT_STATUS: PASS"
require_exact "WHOLE_APP_REAUDIT: VERIFIED"
require_exact "OPEN_BLOCKING_FINDINGS: 0"
require_exact "RUNTIME_EVIDENCE: VERIFIED"
require_exact "VISUAL_EVIDENCE: VERIFIED"
require_exact "REGRESSION_EVIDENCE: VERIFIED"
# Both physical capabilities must be accepted together; a supported-scope
# audit alone cannot authorize an intermediate release.
require_exact "DATE_REPAIR_ACCEPTANCE: VERIFIED"
require_exact "BURST_UNGROUP_ACCEPTANCE: VERIFIED"

refs="$(sed -nE 's/^AUDITED_SOURCE_COMMIT: ([0-9a-f]{40})$/\1/p' "$report")"
[[ "$refs" =~ ^[0-9a-f]{40}$ ]] || fail "Specify one full 40-character AUDITED_SOURCE_COMMIT."
require_exact "AUDITED_SOURCE_COMMIT: $refs"
git cat-file -e "${refs}^{commit}" 2>/dev/null || fail "Audited source commit not found."
git merge-base --is-ancestor "$refs" HEAD || fail "Audited source commit is not an ancestor of HEAD."

# Only documentation/manifest-of-evidence edits may follow audit; changes to
# source, dependencies, build pipeline or validation scripts require re-audit.
if ! git diff --quiet "$refs" HEAD -- \
  app/ \
  m06fixture/ \
  build.gradle.kts \
  settings.gradle.kts \
  gradle.properties \
  .github/workflows/ \
  tools/; then
  fail "App/build/test inputs have changed since audit; re-audit and update AUDITED_SOURCE_COMMIT."
fi

# On the runner, only a deliberate release advance or manual dispatch
# of the current main checkout is eligible. A stale release branch can
# never authorize a different commit, even if its own audit once passed.
if [[ "${1:-}" == "--release-ref" ]]; then
  case "${GITHUB_EVENT_NAME:-}:${GITHUB_REF:-}" in
    workflow_dispatch:refs/heads/main|push:refs/heads/ci-release) ;;
    *) fail "Release requires deliberate ci-release push or manual main dispatch." ;;
  esac
  head="$(git rev-parse HEAD)"
  main="$(git rev-parse --verify refs/remotes/origin/main)" || fail "Current remote main is missing."
  [[ "$head" == "${GITHUB_SHA:-}" && "$head" == "$main" ]] ||
    fail "Release checkout must match event SHA and fetched current main."
elif [[ "$#" -ne 0 ]]; then
  fail "Unexpected gate arguments."
fi

printf 'AUDIT GATE PASSED for audited source %s\n' "$refs"
