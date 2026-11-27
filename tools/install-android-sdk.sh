#!/usr/bin/env bash
# Install the same stable minor SDK selected by both Gradle Android modules.
set -euo pipefail
sdk_root="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
sdkmanager_bin="$(find "$sdk_root/cmdline-tools" -maxdepth 3 -type f -name sdkmanager | sort -V | tail -n 1)"
if [[ -z "$sdkmanager_bin" ]]; then
  echo "::error::GitHub runner has no Android cmdline-tools sdkmanager"
  exit 1
fi
echo "Using $sdkmanager_bin"
# The runner already ships Android command-line tools. Do not request
# the retired 'tools' SDK package (setup-android@v3 did so).
set +o pipefail
yes | "$sdkmanager_bin" --sdk_root="$sdk_root" --licenses >/dev/null
license_result=${PIPESTATUS[1]}
set -o pipefail
[[ "$license_result" -eq 0 ]] || exit "$license_result"
# API 37 uses current SDK repository metadata. Upgrade the CLI
# before installing the platform if the pinned tools are absent.
if [[ ! -x "$sdk_root/cmdline-tools/22.0/bin/sdkmanager" ]]; then
  "$sdkmanager_bin" --sdk_root="$sdk_root" --install "cmdline-tools;22.0" --channel=0
fi
sdkmanager_bin="$sdk_root/cmdline-tools/22.0/bin/sdkmanager"
"$sdkmanager_bin" --sdk_root="$sdk_root" --install "platforms;android-37.2" "build-tools;37.0.0" --channel=0
# sdkmanager may report a missing package without a nonzero exit status.
# Fail at provisioning, rather than allowing Gradle to try a different SDK.
for artifact in "$sdk_root/platforms/android-37.2/android.jar" "$sdk_root/build-tools/37.0.0/aapt2"; do
  if [[ ! -s "$artifact" ]]; then
    echo "::error::Required Android SDK artifact missing or empty: $artifact"
    exit 1
  fi
done
if [[ ! -x "$sdk_root/build-tools/37.0.0/aapt2" ]]; then
  echo "::error::Android build-tools aapt2 is not executable"
  exit 1
fi
