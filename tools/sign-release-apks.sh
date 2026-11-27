#!/usr/bin/env bash
# CI-only. Signing inputs are supplied through repo Actions secrets, never logs.
set -euo pipefail
: "${SPC_RELEASE_KEYSTORE_B64:?Missing release keystore secret}"
: "${SPC_RELEASE_KEYSTORE_PASSWORD:?Missing release keystore password secret}"
: "${SPC_RELEASE_CERT_SHA256:?Missing pinned release certificate fingerprint}"
: "${RUNNER_TEMP:?Missing disposable runner temp}"
: "${ANDROID_HOME:?Missing Android SDK}"
umask 077
temp="$(mktemp -d "$RUNNER_TEMP/spc-sign.XXXXXXXX")"
trap 'rm -rf -- "$temp"' EXIT
printf '%s' "$SPC_RELEASE_KEYSTORE_B64" | base64 --decode > "$temp/release.p12"
unset SPC_RELEASE_KEYSTORE_B64
expected="$(printf '%s' "$SPC_RELEASE_CERT_SHA256" | tr '[:upper:]' '[:lower:]' | tr -d ':')"
[[ "$expected" =~ ^[0-9a-f]{64}$ ]] || { echo "::error::Invalid pinned certificate fingerprint"; exit 1; }
tools="$ANDROID_HOME/build-tools/37.0.0"
out="$RUNNER_TEMP/spc-release"
mkdir -p "$out"

sign() {
  local source="$1" output="$2"
  [[ -s "$source" ]] || { echo "::error::Missing required APK: $(basename "$source")"; exit 1; }
  "$tools/zipalign" -P 16 -f 4 "$source" "$temp/aligned.apk"
  "$tools/apksigner" sign --ks "$temp/release.p12" --ks-type PKCS12 \
    --ks-key-alias swipephotocleaner --ks-pass env:SPC_RELEASE_KEYSTORE_PASSWORD \
    --key-pass env:SPC_RELEASE_KEYSTORE_PASSWORD --out "$output" "$temp/aligned.apk"
  verify_signed "$output"
}

verify_signed() {
  local apk="$1" verification cert
  "$tools/zipalign" -c -P 16 4 "$apk"
  verification="$("$tools/apksigner" verify --verbose --print-certs "$apk")"
  printf '%s\n' "$verification"
  cert="$(printf '%s\n' "$verification" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' | tr '[:upper:]' '[:lower:]')"
  [[ "$cert" == "$expected" ]] || { echo "::error::APK signer differs from pinned release certificate"; exit 1; }
  [[ "$(printf '%s\n' "$verification" | grep -Ec '^Signer #[0-9]+ certificate SHA-256 digest:')" -eq 1 ]]
}

assert_release() {
  local apk="$1" code="$2" name="$3" badging
  badging="$("$tools/aapt" dump badging "$apk")"
  grep -Fq "package: name='com.marios.swipephotocleaner' versionCode='$code' versionName='$name'" <<< "$badging"
  ! grep -q '^application-debuggable' <<< "$badging" || { echo "::error::Release is debuggable"; exit 1; }
  ! grep -q "android.permission.INTERNET\|android.permission.MANAGE_EXTERNAL_STORAGE" <<< "$badging"
}

# Never rebuild or re-sign the baseline: it must be the actual distributed APK.
(
  cd "$out"
  printf '%s\n' '2a71fd12792390fca98a21cadfe056382a14ef19ec5b1a4046bd635353253204  SwipePhotoCleaner-0.1.2.apk' | sha256sum -c -
)
verify_signed "$out/SwipePhotoCleaner-0.1.2.apk"
assert_release "$out/SwipePhotoCleaner-0.1.2.apk" 3 0.1.2
sign app/build/outputs/apk/release/app-release-unsigned.apk "$out/SwipePhotoCleaner-0.1.3.apk"
sign app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk "$out/instrumentation.apk"
assert_release "$out/SwipePhotoCleaner-0.1.3.apk" 4 0.1.3
(
  cd "$out"
  sha256sum SwipePhotoCleaner-0.1.3.apk > SHA256SUMS.txt
)
echo "RELEASE_SIGNATURE_AND_MANIFEST_PASS version=0.1.3 code=4"
