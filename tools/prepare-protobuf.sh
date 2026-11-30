#!/usr/bin/env bash
# Provision only the pinned protobuf runtime. Retry the observed transient Maven Central
# artifact GET failure, never the compile/test invocation or a different failure.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
artifact="protobuf-javalite-4.27.5.jar"
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
delays=(30 90)
for attempt in 1 2 3; do
  echo "Preparing pinned protobuf runtime (attempt $attempt/3)"
  set +e
  timeout --signal=TERM --kill-after=30s 6m gradle :app:prepareValidationProtobuf --no-daemon --console=plain --stacktrace 2>&1 | tee "$log"
  statuses=("${PIPESTATUS[@]}")
  set -e
  if (( statuses[1] != 0 )); then
    echo "::error::Could not record protobuf runtime provisioning output"
    exit "${statuses[1]}"
  fi
  if (( statuses[0] == 0 )); then
    if [[ ! -s "app/build/validation-dependencies/$artifact" ]]; then
      echo "::error::Pinned protobuf runtime missing or empty after successful Gradle task"
      exit 1
    fi
    exit 0
  fi
  # A timeout, authentication/checksum failure or other Gradle failure is not
  # a retryable HTTP result. Restrict matching to the exact pinned GET URL.
  if (( statuses[0] != 1 )) ||
    ! grep -Fq "Execution failed for task ':app:prepareValidationProtobuf'" "$log" ||
    ! grep -Fq "Could not resolve all files for configuration ':app:validationProtobufArtifact'" "$log" ||
    ! grep -E "Could not GET 'https://repo\.maven\.apache\.org/maven2/com/google/protobuf/protobuf-javalite/4\.27\.5/protobuf-javalite-4\.27\.5\.(jar|pom|module)'\." "$log" | grep -E 'Received status code (429|500|502|503|504) from server:' >/dev/null ||
    grep -Eq 'Received status code (401|403|404) from server:|[Cc]hecksum (verification|mismatch|failed)' "$log"; then
    echo "::error::Pinned protobuf runtime provisioning failed without an eligible transient artifact GET error"
    exit "${statuses[0]}"
  fi
  if (( attempt == 3 )); then
    echo "::error::Pinned protobuf runtime provisioning exhausted 3 attempts; upstream Maven Central still unavailable"
    exit "${statuses[0]}"
  fi
  delay="${delays[attempt-1]}"
  echo "::warning::Transient Maven Central response for pinned protobuf runtime; retrying provisioning only in ${delay}s"
  sleep "$delay"
done
