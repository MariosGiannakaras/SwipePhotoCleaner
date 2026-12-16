#!/usr/bin/env bash
# Retry only the observed pinned Compose plugin POM rate limit during
# idempotent runtime provisioning. Never retry APK assembly or native tests.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
if (( $# > 1 )) || { (( $# == 1 )) && [[ "$1" != -PspcD24HiddenOwner=true ]]; }; then
    echo "Unexpected D24 provisioning arguments" >&2
    exit 2
fi
url='https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/compose-compiler-gradle-plugin/2.4.21/compose-compiler-gradle-plugin-2.4.21.pom'
plugin="Plugin [id: 'org.jetbrains.kotlin.plugin.compose', version: '2.4.21', artifact: 'org.jetbrains.kotlin:compose-compiler-gradle-plugin:2.4.21', apply: false] was not found"
rate_limit_get="Failed to get resource: GET. [HTTP 429: $url)]"
rate_limit_head="Failed to get resource: HEAD. [HTTP 429: $url)]"
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
delays=(30 90)
for attempt in 1 2 3; do
    echo "Preparing exact D24 Android test runtime (attempt $attempt/3)"
    set +e
    timeout --signal=TERM --kill-after=30s 6m gradle -I tools/d24-android-test-runtime.init.gradle :app:prepareD24AndroidTestRuntime "$@" --refresh-dependencies --no-configuration-cache --no-daemon --max-workers=2 --console=plain --info --stacktrace 2>&1 | tee "$log"
    statuses=("${PIPESTATUS[@]}")
    set -e
    if (( statuses[1] != 0 )); then
        exit "${statuses[1]}"
    fi
    if (( statuses[0] == 0 )); then
        exit 0
    fi
    if (( statuses[0] != 1 )) ||
        ! grep -Fq -e "$rate_limit_get" -e "$rate_limit_head" "$log" ||
        ! grep -Fq "org.gradle.api.plugins.UnknownPluginException: $plugin" "$log" ||
        grep -E 'Failed to get resource: .*\[HTTP [45][0-9][0-9]:|Received status code [45][0-9][0-9] from server:' "$log" | grep -Fv -e "$rate_limit_get" -e "$rate_limit_head" >/dev/null ||
        grep -Eiq 'checksum (verification|mismatch|failed)|dependency verification failed|Execution failed for task' "$log"; then
        echo "::error::D24 provisioning failed without an eligible isolated Compose POM rate limit"
        exit "${statuses[0]}"
    fi
    if (( attempt == 3 )); then
        echo "::error::D24 runtime provisioning exhausted 3 attempts; Maven Central still rate limiting"
        exit "${statuses[0]}"
    fi
    delay="${delays[attempt-1]}"
    echo "::warning::Transient pinned Compose POM HTTP 429; retrying provisioning only in ${delay}s"
    sleep "$delay"
done
