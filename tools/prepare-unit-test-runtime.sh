#!/usr/bin/env bash
# Resolve the exact unit runtime before lint. Retry only the observed pinned
# Maven Central native-runtime JAR GET 429, never compilation or tests.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
if (( $# != 0 )); then
    echo "Unexpected unit-runtime provisioning arguments" >&2
    exit 2
fi
artifact='nativeruntime-dist-compat-1.0.20.jar'
url="https://repo.maven.apache.org/maven2/org/robolectric/nativeruntime-dist-compat/1.0.20/$artifact"
task="Execution failed for task ':app:prepareD24UnitTestRuntime'"
configuration="Could not resolve all files for configuration ':app:debugUnitTestRuntimeClasspath'"
download="Could not download $artifact (org.robolectric:nativeruntime-dist-compat:1.0.20)"
rate_limit="Could not GET '$url'. Received status code 429 from server: Too Many Requests"
rate_limit_info="Failed to get resource: GET. [HTTP 429: $url)]"
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
delays=(30 90)
for attempt in 1 2 3; do
    echo "Preparing exact unit-test runtime (attempt $attempt/3)"
    set +e
    timeout --signal=TERM --kill-after=30s 6m gradle -I tools/d24-android-test-runtime.init.gradle :app:prepareD24UnitTestRuntime --no-configuration-cache --no-daemon --max-workers=2 --console=plain --info --stacktrace 2>&1 | tee "$log"
    statuses=("${PIPESTATUS[@]}")
    set -e
    if (( statuses[1] != 0 )); then exit "${statuses[1]}"; fi
    if (( statuses[0] == 0 )); then
        grep -Eq '^D24_UNIT_TEST_RUNTIME_READY artifacts=[1-9][0-9]*$' "$log" || {
            echo '::error::Missing exact unit runtime readiness evidence'
            exit 1
        }
        exit 0
    fi
    if (( statuses[0] != 1 )) ||
        ! grep -Fq "$task" "$log" ||
        ! grep -Fq "$configuration" "$log" ||
        ! grep -Fq "$download" "$log" ||
        ! grep -Fq "$rate_limit" "$log" ||
        grep -E 'Failed to get resource: .*\[HTTP [45][0-9][0-9]:|Received status code [45][0-9][0-9] from server:' "$log" | grep -Fv -e "$rate_limit" -e "$rate_limit_info" >/dev/null ||
        grep -E 'Execution failed for task|Could not (download|find|resolve) ' "$log" | grep -Fv -e "$task" -e "$configuration" -e "$download" >/dev/null ||
        grep -Eiq 'checksum (verification|mismatch|failed)|dependency verification failed|AmbiguousArtifactsFailure|ArtifactSelectionException|cannot choose between the following variants' "$log"; then
        echo '::error::Unit runtime provisioning failed without an eligible isolated pinned JAR GET 429'
        exit "${statuses[0]}"
    fi
    if (( attempt == 3 )); then
        echo '::error::Unit runtime provisioning exhausted 3 attempts; Maven Central still rate limiting'
        exit "${statuses[0]}"
    fi
    delay="${delays[attempt-1]}"
    echo "::warning::Transient pinned Robolectric runtime JAR HTTP 429; retrying provisioning only in ${delay}s"
    sleep "$delay"
done
