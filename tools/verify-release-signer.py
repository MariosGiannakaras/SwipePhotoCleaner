#!/usr/bin/env python3
"""Fail-closed parser for successful apksigner verify --verbose --print-certs."""
import os
import re
import sys

DIGEST = r"[0-9a-fA-F]{64}"
LEGACY = re.compile(rf"Signer #1 certificate SHA-256 digest: ({DIGEST})")
SCHEME = re.compile(rf"(V[1-4](?:\.[0-9]+)?) Signer: certificate SHA-256 digest: ({DIGEST})")


def verify_signer(verification: str, pinned: str) -> str:
    """Return the output format only, never the certificate or configured pin."""
    expected = pinned.lower().replace(":", "")
    if not re.fullmatch(r"[0-9a-f]{64}", expected):
        raise ValueError("Invalid pinned certificate fingerprint")

    lines = verification.splitlines()
    if lines.count("Verifies") != 1:
        raise ValueError("Missing or ambiguous APK verification result")
    counts = [line for line in lines if line.startswith("Number of signers:")]
    if counts != ["Number of signers: 1"]:
        raise ValueError("APK must have exactly one reported signer")

    records = [line for line in lines if "certificate SHA-256 digest" in line]
    if not records:
        raise ValueError("APK signer certificate digest missing")
    labels = set()
    for line in records:
        legacy = LEGACY.fullmatch(line)
        scheme = SCHEME.fullmatch(line)
        if legacy:
            label, digest = "legacy", legacy.group(1)
        elif scheme:
            label, digest = scheme.groups()
        else:
            raise ValueError("Unrecognized or malformed signer certificate record")
        if label in labels:
            raise ValueError("Duplicate signer certificate record")
        if digest.lower() != expected:
            raise ValueError("APK signer differs from pinned release certificate")
        labels.add(label)
    if "legacy" in labels and len(labels) != 1:
        raise ValueError("Ambiguous mixed signer output formats")
    return "legacy" if "legacy" in labels else "scheme"


def main() -> int:
    try:
        output_format = verify_signer(sys.stdin.read(), os.environ.get("SPC_RELEASE_CERT_SHA256", ""))
    except ValueError as exc:
        print(f"::error::{exc}", file=sys.stderr)
        return 1
    print(f"RELEASE_SIGNER_PIN_PASS format={output_format} signers=1")
    return 0


if __name__ == "__main__":
    sys.exit(main())
